package com.example.rag.service.processing;

import com.example.rag.persistence.entity.ChunkEntity;
import com.example.rag.persistence.entity.ChunkVectorEntity;
import com.example.rag.persistence.entity.DocumentEntity;
import com.example.rag.persistence.entity.DocumentVersionEntity;
import com.example.rag.persistence.entity.EmbeddingProfileEntity;
import com.example.rag.persistence.mapper.ChunkMapper;
import com.example.rag.persistence.mapper.ChunkVectorMapper;
import com.example.rag.service.chunking.ChunkDraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.IntConsumer;

/**
 * MySQL 切片与 Qdrant 向量索引的写入与删除（ADR-004/006，一致性策略见 ADR-016）。
 *
 * <p>MySQL 与 Qdrant 不在同一事务：chunk 行先提交，再分批 embed+upsert 并回写 chunk_vector 状态。
 * 中途失败时 chunk 仍在、状态停在 PENDING/FAILED，重试会跳过已 INDEXED 的批次；point id 恒等于
 * chunk id，因此重复执行是覆盖而不是产生副本。</p>
 */
@Service
public class ChunkIndexService {

    public static final String PENDING = "PENDING";
    public static final String INDEXED = "INDEXED";
    public static final String FAILED = "FAILED";
    public static final int EMBEDDING_BATCH_SIZE = 16;
    public static final String DELETED = "DELETED";
    /** 已停用：保留 MySQL 文本供审计，但检索门禁会拒绝该 chunk。 */
    public static final String DISABLED = "DISABLED";

    /** 可被检索门禁放行的状态集合，其它状态（含无记录）一律拒绝。 */
    public static boolean isSearchable(String indexStatus) {
        return INDEXED.equals(indexStatus);
    }

    private static final Logger log = LoggerFactory.getLogger(ChunkIndexService.class);

    private final ChunkMapper chunks;
    private final ChunkVectorMapper chunkVectors;
    private final VectorStore vectorStore;

    public ChunkIndexService(ChunkMapper chunks, ChunkVectorMapper chunkVectors, VectorStore vectorStore) {
        this.chunks = chunks;
        this.chunkVectors = chunkVectors;
        this.vectorStore = vectorStore;
    }

    /** 幂等写入切片文本（确定性主键 + INSERT IGNORE）。 */
    @Transactional
    public void persistChunks(UUID documentVersionId, List<ChunkDraft> drafts) {
        LocalDateTime now = LocalDateTime.now();
        for (ChunkDraft draft : drafts) {
            chunks.insertIgnore(toEntity(documentVersionId, draft, now));
        }
    }

    /** 索引对象：只带写向量库必需的三个字段，切片来源（刚切出来的还是库里读出来的）与此无关。 */
    public record Indexable(UUID id, int chunkIndex, String content) {
    }

    public static List<Indexable> fromDrafts(List<ChunkDraft> drafts) {
        List<Indexable> items = new ArrayList<>(drafts.size());
        for (ChunkDraft draft : drafts) {
            items.add(new Indexable(draft.id(), draft.chunkIndex(), draft.content()));
        }
        return items;
    }

    /** 把待索引切片登记为 PENDING，让检索门禁在索引完成前就拒绝它们。 */
    @Transactional
    public void markPending(UUID profileId, List<Indexable> items) {
        for (Indexable item : items) {
            upsert(profileId, item.id(), PENDING, null);
        }
    }

    /** Lease-fenced PENDING write used by workers; stale attempts cannot regress INDEXED rows. */
    public void markPending(UUID profileId, List<Indexable> items, UUID taskId, String leaseOwner, Runnable leaseFence) {
        for (Indexable item : items) {
            leaseFence.run();
            chunkVectors.markPendingForTask(profileId, item.id(), taskId, leaseOwner, LocalDateTime.now());
            leaseFence.run();
        }
    }

    /**
     * 分批 embedding + upsert。已经是 INDEXED 的切片直接跳过，所以任务重试只补失败的部分。
     *
     * @return 本次实际写入向量库的切片数
     */
    public int index(EmbeddingProfileEntity profile, DocumentVersionEntity version, DocumentEntity document,
                     List<Indexable> items) {
        return index(profile, version, document, items, () -> { });
    }

    /** A lease fence brackets every external upsert and its MySQL status commit. */
    public int index(EmbeddingProfileEntity profile, DocumentVersionEntity version, DocumentEntity document,
                     List<Indexable> items, Runnable leaseFence) {
        return index(profile, version, document, items, leaseFence, ignored -> { });
    }

    public int index(EmbeddingProfileEntity profile, DocumentVersionEntity version, DocumentEntity document,
                     List<Indexable> items, Runnable leaseFence, IntConsumer progressReporter) {
        return index(profile, version, document, items, leaseFence, progressReporter, null, null);
    }

    public int index(EmbeddingProfileEntity profile, DocumentVersionEntity version, DocumentEntity document,
                     List<Indexable> items, Runnable leaseFence, IntConsumer progressReporter,
                     UUID taskId, String leaseOwner) {
        List<Indexable> pending = new ArrayList<>();
        for (Indexable item : items) {
            ChunkVectorEntity existing = chunkVectors.selectByCompositeId(item.id(), profile.getId());
            if (existing == null || !INDEXED.equals(existing.getIndexStatus())) {
                pending.add(item);
            }
        }
        if (pending.isEmpty()) {
            log.info("版本 {} 的 {} 个切片均已索引，跳过向量写入", version.getId(), items.size());
            return 0;
        }
        int written = 0;
        for (int from = 0; from < pending.size(); from += EMBEDDING_BATCH_SIZE) {
            leaseFence.run();
            List<Indexable> batch = pending.subList(from, Math.min(from + EMBEDDING_BATCH_SIZE, pending.size()));
            List<Document> documents = new ArrayList<>(batch.size());
            for (Indexable item : batch) {
                documents.add(Document.builder()
                        .id(item.id().toString())
                        .text(item.content())
                        .metadata(payload(profile, version, document, item))
                        .build());
            }
            try {
                vectorStore.add(documents);
            } catch (RuntimeException e) {
                if (e instanceof ProcessingTaskService.LeaseLostException) throw e;
                leaseFence.run();
                markBatchFailure(profile.getId(), batch, e, taskId, leaseOwner, leaseFence);
                throw new ProcessingException("EMBEDDING_FAILED",
                        "Embedding/indexing failed at chunk index " + batch.get(0).chunkIndex()
                                + " (" + batch.size() + " chunks in batch): " + safeMessage(e), e);
            }
            leaseFence.run();
            markBatchIndexed(profile.getId(), batch, taskId, leaseOwner, leaseFence);
            written += batch.size();
            progressReporter.accept(Math.min(100, written * 100 / pending.size()));
        }
        return written;
    }

    /**
     * 一次删除动作的对外结果。
     *
     * @param indexRemoved         已置为 DELETED 的切片数
     * @param rowsDeleted          chunk 行被物理删除的数量
     * @param retainedForCitations 因被 citation 引用而保留文本的切片数（索引已移除）
     * @param cleanupScheduled     Qdrant 未确认删除，已登记异步清理任务
     */
    public record DeleteOutcome(int indexRemoved, int rowsDeleted, int retainedForCitations, boolean cleanupScheduled) {
    }

    /**
     * 删除切片的完整动作：先让索引状态失效（门禁立刻生效），再移除向量点，最后清理 MySQL 行。
     * 被引用（citation）的切片只删索引、保留文本，历史回答的来源快照才不会断（ADR-008/012）。
     */
    @Transactional
    public DeleteOutcome deleteChunksCompletely(List<UUID> chunkIds) {
        return deleteChunksCompletely(chunkIds, () -> { });
    }

    @Transactional
    public DeleteOutcome deleteChunksCompletely(List<UUID> chunkIds, Runnable leaseFence) {
        if (chunkIds == null || chunkIds.isEmpty()) return new DeleteOutcome(0, 0, 0, false);
        boolean cleaned = deleteIndexForChunks(chunkIds, leaseFence);
        if (!cleaned) return new DeleteOutcome(chunkIds.size(), 0, 0, true);
        leaseFence.run();
        List<UUID> cited = chunks.selectCitedChunkIds(chunkIds);
        List<UUID> deletable = new ArrayList<>();
        for (UUID id : chunkIds) {
            if (!cited.contains(id)) deletable.add(id);
        }
        chunkVectors.deleteByChunkIds(chunkIds);
        int rows = deletable.isEmpty() ? 0 : chunks.deleteByIds(deletable);
        return new DeleteOutcome(chunkIds.size(), rows, chunkIds.size() - deletable.size(), false);
    }

    @Transactional
    public void markFailed(UUID profileId, UUID chunkId, String errorCode) {
        upsert(profileId, chunkId, FAILED, errorCode);
    }

    /** 删除向量点并登记状态；Qdrant 失败只记日志，业务可用性由 MySQL 门禁保证（ADR-012/016）。 */
    public void deleteVector(UUID chunkId) {
        try {
            vectorStore.delete(List.of(chunkId.toString()));
        } catch (RuntimeException e) {
            log.warn("Qdrant 删除 point {} 失败，交由状态记录与后续对账处理：{}", chunkId, safeMessage(e));
        }
    }

    /**
     * 批量移除向量点并把 chunk_vector 全 profile 状态置为 DELETED。
     * 返回是否成功删除了向量点；失败时 MySQL 状态已生效，调用方可继续（检索门禁以 MySQL 为准）。
     */
    @Transactional
    public boolean deleteIndexForChunks(List<UUID> chunkIds) {
        return deleteIndexForChunks(chunkIds, () -> { });
    }

    @Transactional
    public boolean deleteIndexForChunks(List<UUID> chunkIds, Runnable leaseFence) {
        if (chunkIds == null || chunkIds.isEmpty()) return true;
        boolean allDeleted = true;
        for (int from = 0; from < chunkIds.size(); from += 100) {
            List<UUID> batch = chunkIds.subList(from, Math.min(from + 100, chunkIds.size()));
            leaseFence.run();
            List<String> pointIds = new ArrayList<>(batch.size());
            for (UUID id : batch) pointIds.add(id.toString());
            try {
                vectorStore.delete(pointIds);
            } catch (RuntimeException e) {
                if (e instanceof ProcessingTaskService.LeaseLostException) throw e;
                leaseFence.run();
                allDeleted = false;
                log.warn("Qdrant 批量删除 {} 个 point 失败：{}", pointIds.size(), safeMessage(e));
            }
            leaseFence.run();
        }
        LocalDateTime now = LocalDateTime.now();
        chunkVectors.updateStatusAnyProfile(chunkIds, DELETED, now, null, now);
        return allDeleted;
    }

    @Transactional
    public void markDeleted(UUID profileId, UUID chunkId) {
        upsert(profileId, chunkId, DELETED, null);
    }

    @Transactional
    public void markDisabled(UUID profileId, UUID chunkId) {
        upsert(profileId, chunkId, DISABLED, null);
    }

    public List<ChunkVectorEntity> indexStates(UUID profileId, List<UUID> chunkIds) {
        if (chunkIds == null || chunkIds.isEmpty()) return List.of();
        return chunkVectors.selectByChunkIds(profileId, chunkIds);
    }

    public List<ChunkEntity> chunksOfDocument(UUID documentId) {
        return chunks.selectByDocument(documentId);
    }

    private ChunkEntity toEntity(UUID documentVersionId, ChunkDraft draft, LocalDateTime now) {
        ChunkEntity entity = new ChunkEntity();
        entity.setId(draft.id());
        entity.setDocumentVersionId(documentVersionId);
        entity.setChunkIndex(draft.chunkIndex());
        entity.setContent(draft.content());
        entity.setContentSha256(draft.contentSha256());
        entity.setTokenCount(draft.estimatedTokens());
        entity.setMetadata(draft.metadata());
        entity.setCreatedAt(now);
        return entity;
    }

    private Map<String, Object> payload(EmbeddingProfileEntity profile, DocumentVersionEntity version,
                                        DocumentEntity document, Indexable item) {
        // metadata 是检索门禁之外的展示信息；权威判定始终回到 MySQL（C3）。
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("tenantId", String.valueOf(version.getTenantId()));
        metadata.put("knowledgeBaseId", String.valueOf(document.getKnowledgeBaseId()));
        metadata.put("documentId", String.valueOf(version.getDocumentId()));
        metadata.put("documentVersionId", String.valueOf(version.getId()));
        metadata.put("chunkId", item.id().toString());
        metadata.put("chunkIndex", item.chunkIndex());
        metadata.put("embeddingProfileId", String.valueOf(profile.getId()));
        metadata.put("category", "document");
        metadata.put("sourceType", "DOCUMENT_VERSION");
        metadata.put("documentTitle", document.getDisplayName());
        metadata.put("indexStatus", INDEXED);
        return metadata;
    }

    /** 正常路径下 markPending 已建好行，一条 UPDATE 即可；行数不符说明有缺失，退回逐条 upsert。 */
    private void markBatchIndexed(UUID profileId, List<Indexable> batch, UUID taskId, String leaseOwner,
                                  Runnable leaseFence) {
        List<UUID> ids = ids(batch);
        LocalDateTime now = LocalDateTime.now();
        int updated = taskId == null
                ? chunkVectors.updateStatusByChunkIds(profileId, ids, INDEXED, now, null, now)
                : chunkVectors.updateStatusByChunkIdsForTask(profileId, ids, INDEXED, now, null, now, taskId, leaseOwner, now);
        if (updated < ids.size()) {
            if (taskId != null) {
                leaseFence.run();
                throw new ProcessingException("CHUNK_STATE_WRITE_INCOMPLETE",
                        "Could not update all chunk index states under the current worker lease");
            }
            for (UUID id : ids) upsert(profileId, id, INDEXED, null);
        }
    }

    private void markBatchFailure(UUID profileId, List<Indexable> batch, RuntimeException cause,
                                  UUID taskId, String leaseOwner, Runnable leaseFence) {
        try {
            if (taskId != null) {
                LocalDateTime now = LocalDateTime.now();
                int updated = chunkVectors.updateStatusByChunkIdsForTask(profileId, ids(batch), FAILED, null,
                        abbreviate(cause.getClass().getSimpleName(), 64), now, taskId, leaseOwner, now);
                if (updated < batch.size()) leaseFence.run();
                return;
            }
            for (Indexable item : batch) {
                upsert(profileId, item.id(), FAILED, abbreviate(cause.getClass().getSimpleName(), 64));
            }
        } catch (RuntimeException stateWriteFailure) {
            log.warn("回写 chunk_vector FAILED 状态失败：{}", safeMessage(stateWriteFailure));
        }
    }

    private void upsert(UUID profileId, UUID chunkId, String status, String errorCode) {
        LocalDateTime now = LocalDateTime.now();
        ChunkVectorEntity existing = chunkVectors.selectByCompositeId(chunkId, profileId);
        if (existing == null) {
            ChunkVectorEntity entity = new ChunkVectorEntity();
            entity.setChunkId(chunkId);
            entity.setEmbeddingProfileId(profileId);
            entity.setIndexStatus(status);
            entity.setLastIndexedAt(INDEXED.equals(status) ? now : null);
            entity.setLastErrorCode(errorCode);
            entity.setCreatedAt(now);
            entity.setUpdatedAt(now);
            try {
                chunkVectors.insert(entity);
                return;
            } catch (DuplicateKeyException race) {
                existing = chunkVectors.selectByCompositeId(chunkId, profileId);
                if (existing == null) throw race;
            }
        }
        existing.setIndexStatus(status);
        existing.setLastIndexedAt(INDEXED.equals(status) || DELETED.equals(status) ? now : existing.getLastIndexedAt());
        existing.setLastErrorCode(errorCode);
        existing.setUpdatedAt(now);
        chunkVectors.updateByCompositeId(existing);
    }

    private List<UUID> ids(List<Indexable> batch) {
        List<UUID> ids = new ArrayList<>(batch.size());
        for (Indexable item : batch) ids.add(item.id());
        return ids;
    }

    /** 检索门禁与切片列表用：按 profile 取回 chunk_id → index_status，缺行视为未索引。 */
    public Map<UUID, String> statusByChunk(UUID profileId, List<UUID> chunkIds) {
        Map<UUID, String> statuses = new HashMap<>();
        for (ChunkVectorEntity row : indexStates(profileId, chunkIds)) {
            statuses.put(row.getChunkId(), row.getIndexStatus());
        }
        return statuses;
    }

    private String abbreviate(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }

    private String safeMessage(Throwable e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getName() : message;
    }
}
