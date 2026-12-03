package com.example.rag.service.processing;

import com.example.rag.persistence.entity.DocumentEntity;
import com.example.rag.persistence.entity.DocumentVersionEntity;
import com.example.rag.persistence.entity.EmbeddingProfileEntity;
import com.example.rag.persistence.entity.FileObjectEntity;
import com.example.rag.persistence.entity.ProcessingTaskEntity;
import com.example.rag.persistence.mapper.DocumentMapper;
import com.example.rag.persistence.mapper.DocumentVersionMapper;
import com.example.rag.persistence.mapper.FileObjectMapper;
import com.example.rag.config.ProcessingProperties;
import com.example.rag.service.LocalFileStorage;
import com.example.rag.service.chunking.ChunkDraft;
import com.example.rag.service.chunking.ChunkPlanningService;
import com.example.rag.service.parsing.DocumentParsingService;
import com.example.rag.service.parsing.ParsedDocument;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.HexFormat;
import java.util.UUID;

/**
 * 解析 → 切片 → 向量化 → 索引 的完整流水线（阶段名沿用 ADR-009）。
 *
 * <p>一个任务只处理一个 DocumentVersion。全链路可重入：版本已 COMPLETED 直接跳过；chunk 用确定性
 * 主键 INSERT IGNORE；已 INDEXED 的切片不再重复 embed；只有最后一步才把版本置为 COMPLETED，
 * 因此 {@code document.active_version_id} 永远指向一个可检索的版本（ADR-016）。</p>
 */
@Service
public class DocumentProcessingService implements ProcessingTaskHandler {

    public static final String STATUS_UPLOADED = "UPLOADED";
    public static final String STATUS_PROCESSING = "PROCESSING";
    public static final String STATUS_COMPLETED = "COMPLETED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_CANCELLED = "CANCELLED";
    public static final String STATUS_DELETED = "DELETED";

    public static final String STAGE_PARSING = "PARSING";
    public static final String STAGE_CHUNKING = "CHUNKING";
    public static final String STAGE_EMBEDDING = "EMBEDDING";
    public static final String STAGE_INDEXING = "INDEXING";

    private static final Logger log = LoggerFactory.getLogger(DocumentProcessingService.class);

    private final ProcessingTaskService tasks;
    private final DocumentVersionMapper versions;
    private final DocumentMapper documents;
    private final FileObjectMapper files;
    private final LocalFileStorage storage;
    private final DocumentParsingService parsing;
    private final ChunkPlanningService chunking;
    private final ChunkIndexService indexing;
    private final EmbeddingProfileService profiles;
    private final ObjectMapper objectMapper;
    private final ProcessingProperties processingProperties;

    public DocumentProcessingService(ProcessingTaskService tasks, DocumentVersionMapper versions,
                                    DocumentMapper documents, FileObjectMapper files, LocalFileStorage storage,
                                    DocumentParsingService parsing, ChunkPlanningService chunking,
                                    ChunkIndexService indexing, EmbeddingProfileService profiles,
                                    ObjectMapper objectMapper, ProcessingProperties processingProperties) {
        this.tasks = tasks;
        this.versions = versions;
        this.documents = documents;
        this.files = files;
        this.storage = storage;
        this.parsing = parsing;
        this.chunking = chunking;
        this.indexing = indexing;
        this.profiles = profiles;
        this.objectMapper = objectMapper;
        this.processingProperties = processingProperties;
    }

    @Override
    public List<String> taskTypes() { return List.of(ProcessingTaskService.TASK_PROCESS_VERSION); }

    @Override
    public void handle(ProcessingTaskEntity task) {
        DocumentVersionEntity version = versions.selectById(task.getResourceId());
        if (version == null) {
            log.warn("任务 {} 引用的版本 {} 不存在，按空操作成功结束", task.getId(), task.getResourceId());
            return;
        }
        if (STATUS_COMPLETED.equals(version.getStatus())) {
            log.info("版本 {} 已是 COMPLETED，幂等跳过", version.getId());
            return;
        }
        if (STATUS_CANCELLED.equals(version.getStatus()) || STATUS_DELETED.equals(version.getStatus())) {
            log.info("版本 {} 状态为 {}，不再处理", version.getId(), version.getStatus());
            return;
        }
        DocumentEntity document = documents.selectById(version.getDocumentId());
        if (document == null || document.getDeletedAt() != null || "DELETED".equals(document.getStatus())) {
            updateVersionForLease(task, version.getId(), STATUS_CANCELLED, "DOCUMENT_DELETED",
                    "Document was deleted before this version was processed", null);
            log.info("文档已删除，版本 {} 置为 CANCELLED", version.getId());
            return;
        }

        updateVersionForLease(task, version.getId(), STATUS_PROCESSING, null, null, null);
        try {
            tasks.heartbeat(task, STAGE_PARSING);
            tasks.reportProgress(task, 5);
            tasks.checkCancellation(task);
            EmbeddingProfileEntity profile = profiles.requireForKnowledgeBase(document.getKnowledgeBaseId());
            FileObjectEntity file = requireFile(version);
            byte[] bytes = readBytes(file);
            ParsedDocument parsed = parsing.parse(version.getMediaType(), bytes);
            tasks.checkCancellation(task);
            tasks.reportProgress(task, 15);

            tasks.heartbeat(task, STAGE_CHUNKING);
            List<ChunkDraft> drafts = chunking.plan(version.getId(), parsed.text());
            tasks.checkCancellation(task);
            tasks.reportProgress(task, 25);
            tasks.heartbeat(task, STAGE_CHUNKING);
            List<ChunkIndexService.Indexable> indexables = ChunkIndexService.fromDrafts(drafts);
            indexing.persistChunks(version.getId(), drafts);
            tasks.heartbeat(task, STAGE_CHUNKING);
            indexing.markPending(profile.getId(), indexables, task.getId(), task.getLeaseOwner(), () -> tasks.heartbeat(task, STAGE_CHUNKING));
            tasks.checkCancellation(task);
            tasks.reportProgress(task, 30);

            tasks.heartbeat(task, STAGE_EMBEDDING);
            int indexed = indexing.index(profile, version, document, indexables,
                    () -> tasks.heartbeat(task, STAGE_EMBEDDING),
                    percent -> tasks.reportProgress(task, 30 + percent * 65 / 100), task.getId(), task.getLeaseOwner());
            tasks.checkCancellation(task);

            tasks.heartbeat(task, STAGE_INDEXING);
            tasks.reportProgress(task, 95);
            updateVersionForLease(task, version.getId(), STATUS_COMPLETED, null, null,
                    processingConfig(version, parsed, drafts.size(), indexed, profile));
            log.info("版本 {} 处理完成：mediaType={} textChars={} chunks={} indexedNow={}",
                    version.getId(), version.getMediaType(), parsed.text().length(), drafts.size(), indexed);
        } catch (ProcessingTaskService.TaskCancelledException cancelled) {
            versions.markCancelledForLease(version.getId(), task.getId(), task.getLeaseOwner(), LocalDateTime.now());
            throw cancelled;
        } catch (ProcessingTaskService.LeaseLostException lost) {
            log.warn("版本 {} 处理中丢失租约，停止写状态：{}", version.getId(), lost.getMessage());
            throw lost;
        } catch (ProcessingException e) {
            updateVersionForLease(task, version.getId(), STATUS_FAILED, e.getErrorCode(), e.getMessage(), null);
            throw e;
        } catch (RuntimeException e) {
            updateVersionForLease(task, version.getId(), STATUS_FAILED, e.getClass().getSimpleName(), e.getMessage(), null);
            throw new ProcessingException("PROCESSING_FAILED",
                    "Unexpected failure while processing version " + version.getId() + ": " + e.getClass().getSimpleName(), e);
        }
    }

    private FileObjectEntity requireFile(DocumentVersionEntity version) {
        FileObjectEntity file = files.selectById(version.getSourceFileId());
        if (file == null) {
            throw ProcessingException.nonRetryable("FILE_NOT_FOUND",
                    "Source file object " + version.getSourceFileId() + " is missing");
        }
        if ("DELETED".equals(file.getStorageStatus()) || "DELETE_REQUESTED".equals(file.getStorageStatus())) {
            throw ProcessingException.nonRetryable("FILE_DELETED",
                    "Source file object is being or already deleted: " + file.getStorageStatus());
        }
        if (!"AVAILABLE".equals(file.getStorageStatus())) {
            throw new ProcessingException("FILE_UNAVAILABLE",
                    "Source file object storage status is " + file.getStorageStatus());
        }
        return file;
    }

    private byte[] readBytes(FileObjectEntity file) {
        Path path;
        try {
            path = storage.resolve(file.getStorageKey());
            if (!Files.exists(path)) {
                throw ProcessingException.nonRetryable("FILE_MISSING", "Stored file is not present on disk");
            }
            return Files.readAllBytes(path);
        } catch (IOException e) {
            throw new ProcessingException("FILE_READ_FAILED", "Unable to read stored file: " + e.getClass().getSimpleName(), e);
        }
    }

    /** 处理参数快照写进 document_version.processing_config，便于日后复现同一批切片。 */
    private String processingConfig(DocumentVersionEntity version, ParsedDocument parsed, int chunkCount, int indexedNow,
                                    EmbeddingProfileEntity profile) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("snapshotVersion", 1);
        config.put("extractor", parsed.extractor());
        config.put("parsedUnits", parsed.unitCount());
        config.put("parserParameters", Map.of(
                "maxTextCharacters", processingProperties.getParsing().getMaxTextCharacters(),
                "textCharset", "UTF-8", "stripUtf8Bom", true, "pdfSortByPosition", true,
                "normalizationVersion", "NEWLINE_CONTROL_SPACE_BLANKS_V1"));
        config.put("chunkStrategy", ChunkPlanningService.STRATEGY);
        config.put("chunkParameters", chunking.configurationSnapshot());
        config.put("chunkCount", chunkCount);
        config.put("indexedThisRun", indexedNow);
        config.put("sourceMediaType", version.getMediaType());
        config.put("sourceVersionNo", version.getVersionNo());
        config.put("sourceByteSize", version.getByteSize());
        config.put("sourceSha256", version.getSourceSha256() == null ? null : HexFormat.of().formatHex(version.getSourceSha256()));
        config.put("embeddingProfileId", String.valueOf(profile.getId()));
        config.put("embeddingProvider", profile.getProvider());
        config.put("embeddingModel", profile.getModelName());
        config.put("embeddingModelRevision", profile.getModelRevision());
        config.put("embeddingDimensions", profile.getDimensions());
        config.put("embeddingDistanceMetric", profile.getDistanceMetric());
        config.put("embeddingCollection", profile.getCollectionName());
        config.put("embeddingBatchSize", ChunkIndexService.EMBEDDING_BATCH_SIZE);
        config.put("processedAt", LocalDateTime.now().toString());
        try {
            return objectMapper.writeValueAsString(config);
        } catch (IOException e) {
            log.warn("processing_config 序列化失败，仅影响快照记录：{}", e.getMessage());
            return null;
        }
    }

    private void updateVersionForLease(ProcessingTaskEntity task, UUID versionId, String status, String errorCode,
                                       String errorMessage, String processingConfig) {
        int updated = versions.updateForLease(versionId, task.getId(), task.getLeaseOwner(), LocalDateTime.now(),
                status, errorCode, abbreviate(errorMessage, 1000), processingConfig);
        if (updated != 1) throw new ProcessingTaskService.LeaseLostException("Lease lost before updating version " + versionId);
    }

    private String abbreviate(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }
}
