package com.example.rag.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.example.rag.dto.ChunkDeleteResponse;
import com.example.rag.dto.ChunkPageResponse;
import com.example.rag.dto.ChunkResponse;
import com.example.rag.persistence.entity.ChunkEntity;
import com.example.rag.persistence.entity.DocumentEntity;
import com.example.rag.persistence.entity.DocumentVersionEntity;
import com.example.rag.persistence.entity.EmbeddingProfileEntity;
import com.example.rag.persistence.mapper.ChunkMapper;
import com.example.rag.persistence.mapper.DocumentMapper;
import com.example.rag.persistence.mapper.DocumentVersionMapper;
import com.example.rag.service.processing.ChunkIndexService;
import com.example.rag.service.processing.EmbeddingProfileService;
import com.example.rag.service.processing.ProcessingTaskService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 切片目录与切片删除（补齐 chunk.list / chunk.delete 两个前端预留接口）。
 *
 * <p>版本选择沿用检索口径：优先活动版本，没有活动版本时回退最新版本，方便处理失败后仍能查看产物；
 * 每条切片附带它在当前 embedding profile 下的索引状态，前端不再靠相似度检索反推切片列表。</p>
 */
@Service
public class ChunkService {

    private static final Logger log = LoggerFactory.getLogger(ChunkService.class);
    private static final TypeReference<Map<String, Object>> METADATA_TYPE = new TypeReference<>() { };

    private final ChunkMapper chunks;
    private final DocumentMapper documents;
    private final DocumentVersionMapper versions;
    private final ChunkIndexService indexing;
    private final EmbeddingProfileService profiles;
    private final ProcessingTaskService tasks;
    private final ObjectMapper objectMapper;

    public ChunkService(ChunkMapper chunks, DocumentMapper documents, DocumentVersionMapper versions,
                        ChunkIndexService indexing, EmbeddingProfileService profiles, ProcessingTaskService tasks,
                        ObjectMapper objectMapper) {
        this.chunks = chunks;
        this.documents = documents;
        this.versions = versions;
        this.indexing = indexing;
        this.profiles = profiles;
        this.tasks = tasks;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public ChunkPageResponse list(UUID knowledgeBaseId, UUID documentId, UUID versionId, long page, long size) {
        DocumentEntity document = requireDocument(knowledgeBaseId, documentId);
        DocumentVersionEntity version = resolveVersion(document, versionId);
        if (version == null) {
            return new ChunkPageResponse(List.of(), 0, page, size, documentId, null, null, null, null,
                    "NO_VERSION", "This document has no uploaded version yet");
        }
        EmbeddingProfileEntity profile = profiles.peekActive(knowledgeBaseId);
        Page<ChunkEntity> result = chunks.selectPage(new Page<>(page, size),
                new LambdaQueryWrapper<ChunkEntity>()
                        .eq(ChunkEntity::getDocumentVersionId, version.getId())
                        .orderByAsc(ChunkEntity::getChunkIndex));
        List<UUID> ids = new ArrayList<>(result.getRecords().size());
        for (ChunkEntity row : result.getRecords()) ids.add(row.getId());
        Map<UUID, String> statuses = profile == null || ids.isEmpty()
                ? Map.of() : indexing.statusByChunk(profile.getId(), ids);
        List<ChunkResponse> items = new ArrayList<>(result.getRecords().size());
        for (ChunkEntity row : result.getRecords()) {
            items.add(new ChunkResponse(row.getId(), version.getDocumentId(), row.getDocumentVersionId(),
                    row.getChunkIndex(), row.getContent(), row.getTokenCount(), hex(row.getContentSha256()),
                    metadata(row.getMetadata()), statuses.getOrDefault(row.getId(), "NONE"), row.getCreatedAt()));
        }
        return new ChunkPageResponse(items, result.getTotal(), page, size, documentId, version.getId(),
                version.getVersionNo(), version.getStatus(),
                profile == null ? null : profile.getId().toString(), version.getErrorCode(), version.getErrorMessage());
    }

    @Transactional(readOnly = true)
    public String authorizedSource(UUID knowledgeBaseId, UUID documentId, UUID versionId, UUID chunkId) {
        DocumentEntity document = requireDocument(knowledgeBaseId, documentId);
        DocumentVersionEntity version = versions.selectById(versionId);
        if (version == null || !documentId.equals(version.getDocumentId()) || !document.getTenantId().equals(version.getTenantId())) throw missing("Source not found");
        ChunkEntity chunk = chunks.selectById(chunkId);
        if (chunk == null || !versionId.equals(chunk.getDocumentVersionId())) throw missing("Source not found");
        return chunk.getContent();
    }

    @Transactional
    public ChunkDeleteResponse delete(UUID knowledgeBaseId, UUID chunkId) {
        ChunkEntity chunk = chunks.selectById(chunkId);
        if (chunk == null) throw missing("Chunk not found");
        DocumentVersionEntity version = versions.selectById(chunk.getDocumentVersionId());
        DocumentEntity document = version == null ? null : documents.selectById(version.getDocumentId());
        if (document == null || !knowledgeBaseId.equals(document.getKnowledgeBaseId()) || document.getDeletedAt() != null) {
            throw missing("Chunk not found");
        }
        ChunkIndexService.DeleteOutcome outcome = indexing.deleteChunksCompletely(List.of(chunkId));
        if (outcome.cleanupScheduled()) {
            tasks.enqueue(ProcessingTaskService.RESOURCE_CHUNK, chunkId,
                    ProcessingTaskService.TASK_DELETE_CHUNK_INDEX, document.getTenantId(), null, 1);
            log.info("切片 {} 的向量点未确认删除，已登记异步清理任务", chunkId);
        }
        return new ChunkDeleteResponse(chunkId, !outcome.cleanupScheduled(), outcome.rowsDeleted() > 0,
                outcome.retainedForCitations(), outcome.cleanupScheduled());
    }

    /** 重新索引单个切片：改完切片内容或索引失败后由服务层/运维调用。 */
    @Transactional
    public void enqueueReindex(UUID knowledgeBaseId, UUID chunkId) {
        ChunkEntity chunk = chunks.selectById(chunkId);
        if (chunk == null) throw missing("Chunk not found");
        DocumentVersionEntity version = versions.selectById(chunk.getDocumentVersionId());
        DocumentEntity document = version == null ? null : documents.selectById(version.getDocumentId());
        if (document == null || !knowledgeBaseId.equals(document.getKnowledgeBaseId()) || document.getDeletedAt() != null) {
            throw missing("Chunk not found");
        }
        tasks.enqueue(ProcessingTaskService.RESOURCE_CHUNK, chunkId,
                ProcessingTaskService.TASK_INDEX_CHUNK, document.getTenantId(), null, 5);
    }

    private DocumentVersionEntity resolveVersion(DocumentEntity document, UUID versionId) {
        if (versionId != null) {
            DocumentVersionEntity version = versions.selectById(versionId);
            if (version == null || !document.getId().equals(version.getDocumentId())) {
                throw missing("Document version not found");
            }
            return version;
        }
        if (document.getActiveVersionId() != null) {
            DocumentVersionEntity active = versions.selectById(document.getActiveVersionId());
            if (active != null && document.getId().equals(active.getDocumentId())) return active;
        }
        List<DocumentVersionEntity> latest = versions.selectList(new LambdaQueryWrapper<DocumentVersionEntity>()
                .eq(DocumentVersionEntity::getDocumentId, document.getId())
                .orderByDesc(DocumentVersionEntity::getVersionNo).last("LIMIT 1"));
        return latest.isEmpty() ? null : latest.get(0);
    }

    private DocumentEntity requireDocument(UUID knowledgeBaseId, UUID documentId) {
        DocumentEntity document = documents.selectById(documentId);
        // DocumentEntity 没有 @TableLogic，逻辑删除的记录仍会被 selectById 取到，这里显式挡掉，
        // 与 delete / enqueueReindex 保持一致：已删除文档的切片不再对外可见。
        if (document == null || document.getDeletedAt() != null || !knowledgeBaseId.equals(document.getKnowledgeBaseId())) {
            throw missing("Document not found");
        }
        return document;
    }

    private Map<String, Object> metadata(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return objectMapper.readValue(json, METADATA_TYPE);
        } catch (Exception e) {
            log.warn("chunk.metadata 不是合法 JSON，返回 null：{}", e.getMessage());
            return null;
        }
    }

    private String hex(byte[] value) {
        return value == null ? null : HexFormat.of().formatHex(value);
    }

    private LocalDateTime now() { return LocalDateTime.now(); }

    private ResponseStatusException missing(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }
}
