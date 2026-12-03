package com.example.rag.service.processing;

import com.example.rag.persistence.entity.ChunkEntity;
import com.example.rag.persistence.entity.DocumentEntity;
import com.example.rag.persistence.entity.DocumentVersionEntity;
import com.example.rag.persistence.entity.EmbeddingProfileEntity;
import com.example.rag.persistence.entity.ProcessingTaskEntity;
import com.example.rag.persistence.mapper.ChunkMapper;
import com.example.rag.persistence.mapper.DocumentMapper;
import com.example.rag.persistence.mapper.DocumentVersionMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 切片级索引维护任务：重新索引、删除单切片索引、删除整篇文档索引（ADR-012 的异步物理清理）。
 *
 * <p>删除路径先改 MySQL 状态再删 Qdrant 点：门禁以 MySQL 为准，所以即使 Qdrant 暂时不可用，
 * 已删除内容也不会再被检索到，任务只是把物理清理重试完。</p>
 */
@Service
public class ChunkMaintenanceService implements ProcessingTaskHandler {

    private static final Logger log = LoggerFactory.getLogger(ChunkMaintenanceService.class);

    private final ProcessingTaskService tasks;
    private final ChunkMapper chunks;
    private final DocumentVersionMapper versions;
    private final DocumentMapper documents;
    private final EmbeddingProfileService profiles;
    private final ChunkIndexService indexing;

    public ChunkMaintenanceService(ProcessingTaskService tasks, ChunkMapper chunks, DocumentVersionMapper versions,
                                   DocumentMapper documents, EmbeddingProfileService profiles, ChunkIndexService indexing) {
        this.tasks = tasks;
        this.chunks = chunks;
        this.versions = versions;
        this.documents = documents;
        this.profiles = profiles;
        this.indexing = indexing;
    }

    @Override
    public List<String> taskTypes() {
        return List.of(ProcessingTaskService.TASK_INDEX_CHUNK,
                ProcessingTaskService.TASK_DELETE_CHUNK_INDEX,
                ProcessingTaskService.TASK_DELETE_DOCUMENT_INDEX,
                ProcessingTaskService.TASK_DELETE_VERSION_INDEX);
    }

    @Override
    public void handle(ProcessingTaskEntity task) {
        switch (task.getTaskType()) {
            case ProcessingTaskService.TASK_INDEX_CHUNK -> reindexChunk(task);
            case ProcessingTaskService.TASK_DELETE_CHUNK_INDEX -> deleteChunkIndex(task);
            case ProcessingTaskService.TASK_DELETE_DOCUMENT_INDEX -> deleteDocumentIndex(task);
            case ProcessingTaskService.TASK_DELETE_VERSION_INDEX -> deleteVersionIndex(task);
            default -> log.warn("ChunkMaintenanceService 收到未知任务类型 {}", task.getTaskType());
        }
    }

    private void reindexChunk(ProcessingTaskEntity task) {
        ChunkEntity chunk = chunks.selectById(task.getResourceId());
        if (chunk == null) {
            log.info("切片 {} 已不存在，索引任务按空操作完成", task.getResourceId());
            return;
        }
        DocumentVersionEntity version = versions.selectById(chunk.getDocumentVersionId());
        DocumentEntity document = version == null ? null : documents.selectById(version.getDocumentId());
        if (document == null || document.getDeletedAt() != null) {
            tasks.heartbeat(task, "CLEANUP");
            indexing.deleteChunksCompletely(List.of(chunk.getId()), () -> tasks.heartbeat(task, "CLEANUP"));
            log.info("切片 {} 的文档已删除，改为移除索引", chunk.getId());
            return;
        }
        EmbeddingProfileEntity profile = profiles.requireForKnowledgeBase(document.getKnowledgeBaseId());
        tasks.heartbeat(task, "EMBEDDING");
        ChunkIndexService.Indexable item =
                new ChunkIndexService.Indexable(chunk.getId(), chunk.getChunkIndex(), chunk.getContent());
        indexing.index(profile, version, document, List.of(item), () -> tasks.heartbeat(task, "EMBEDDING"));
        log.info("切片 {} 重新索引完成（版本 {}）", chunk.getId(), version.getId());
    }

    private void deleteChunkIndex(ProcessingTaskEntity task) {
        tasks.heartbeat(task, "CLEANUP");
        ChunkIndexService.DeleteOutcome outcome = indexing.deleteChunksCompletely(List.of(task.getResourceId()), () -> tasks.heartbeat(task, "CLEANUP"));
        if (outcome.cleanupScheduled()) {
            throw new ProcessingException("VECTOR_DELETE_FAILED",
                    "Qdrant did not confirm deletion of chunk point " + task.getResourceId());
        }
        log.info("切片 {} 索引清理完成：删除文本行 {}，因引用保留 {}",
                task.getResourceId(), outcome.rowsDeleted(), outcome.retainedForCitations());
    }

    private void deleteDocumentIndex(ProcessingTaskEntity task) {
        List<ChunkEntity> rows = indexing.chunksOfDocument(task.getResourceId());
        if (rows.isEmpty()) {
            log.info("文档 {} 没有切片记录，无需清理索引", task.getResourceId());
            return;
        }
        tasks.heartbeat(task, "CLEANUP");
        List<UUID> ids = new ArrayList<>(rows.size());
        for (ChunkEntity row : rows) ids.add(row.getId());
        ChunkIndexService.DeleteOutcome outcome = indexing.deleteChunksCompletely(ids, () -> tasks.heartbeat(task, "CLEANUP"));
        log.info("文档 {} 的 {} 个切片索引清理：移除 {}，删除文本行 {}，因引用保留 {}，待重试 {}",
                task.getResourceId(), ids.size(), outcome.indexRemoved(), outcome.rowsDeleted(),
                outcome.retainedForCitations(), outcome.cleanupScheduled());
        if (outcome.cleanupScheduled()) {
            throw new ProcessingException("VECTOR_DELETE_FAILED",
                    "Qdrant deletion incomplete for document " + task.getResourceId());
        }
    }

    private void deleteVersionIndex(ProcessingTaskEntity task) {
        List<ChunkEntity> rows = chunks.selectList(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ChunkEntity>()
                .eq(ChunkEntity::getDocumentVersionId, task.getResourceId()));
        if (rows.isEmpty()) return;
        tasks.heartbeat(task, "CLEANUP");
        List<UUID> ids = rows.stream().map(ChunkEntity::getId).toList();
        ChunkIndexService.DeleteOutcome outcome = indexing.deleteChunksCompletely(ids, () -> tasks.heartbeat(task, "CLEANUP"));
        if (outcome.cleanupScheduled()) throw new ProcessingException("VECTOR_DELETE_FAILED", "Vector cleanup incomplete for version " + task.getResourceId());
    }
}
