package com.example.rag.service;

import com.example.rag.dto.VectorSearchResult;
import com.example.rag.persistence.entity.ChunkEntity;
import com.example.rag.persistence.entity.ChunkVectorEntity;
import com.example.rag.persistence.entity.DocumentEntity;
import com.example.rag.persistence.entity.DocumentVersionEntity;
import com.example.rag.persistence.mapper.ChunkMapper;
import com.example.rag.persistence.mapper.ChunkVectorMapper;
import com.example.rag.persistence.mapper.DocumentMapper;
import com.example.rag.persistence.mapper.DocumentVersionMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 检索结果的服务端二次校验（一致性分析 C3 的「权威门禁」，ADR-012/ADR-016；活动版本规则见 DR-12）。
 *
 * <p>Qdrant payload filter 不是删除门禁：旧向量可能仍在。因此候选必须能关联 MySQL 中的 Chunk、Version、
 * Document 和索引状态。没有 chunkId 的历史向量无法证明所属文档仍可访问，一律拒绝。</p>
 *
 * <p>活动版本（DR-12，APPROVED_PRODUCT_DECISION）：只检索活动版本；文档尚未激活任何版本
 * （active_version_id IS NULL）时其已索引版本不再放行，检索返回零结果。</p>
 */
@Service
public class RetrievalGate {

    public static final String LEGACY_PASSED = "LEGACY_PASSED";
    public static final String CHUNK_MISSING = "CHUNK_MISSING";
    public static final String INDEX_NOT_READY = "INDEX_NOT_READY";
    public static final String VERSION_UNAVAILABLE = "VERSION_UNAVAILABLE";
    public static final String DOCUMENT_DELETED = "DOCUMENT_DELETED";
    public static final String NOT_ACTIVE_VERSION = "NOT_ACTIVE_VERSION";

    private static final Logger log = LoggerFactory.getLogger(RetrievalGate.class);

    private final ChunkMapper chunks;
    private final ChunkVectorMapper chunkVectors;
    private final DocumentMapper documents;
    private final DocumentVersionMapper versions;

    public RetrievalGate(ChunkMapper chunks, ChunkVectorMapper chunkVectors, DocumentMapper documents,
                         DocumentVersionMapper versions) {
        this.chunks = chunks;
        this.chunkVectors = chunkVectors;
        this.documents = documents;
        this.versions = versions;
    }

    /** 过滤结果 + 原因计数，便于测试断言与排障日志。 */
    public record Outcome(List<VectorSearchResult> hits, Map<String, Integer> rejected) {
        public int rejectedCount() {
            return rejected.values().stream().mapToInt(Integer::intValue).sum();
        }
    }

    @Transactional(readOnly = true)
    public Outcome filter(List<VectorSearchResult> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return new Outcome(List.of(), Map.of());
        }
        Map<String, Integer> rejected = new LinkedHashMap<>();
        List<Candidate> parsed = new ArrayList<>(candidates.size());
        List<UUID> chunkIds = new ArrayList<>();
        List<UUID> versionIds = new ArrayList<>();
        for (VectorSearchResult hit : candidates) {
            Candidate candidate = new Candidate(hit, uuid(hit.metadata(), "chunkId"),
                    uuid(hit.metadata(), "documentVersionId"), uuid(hit.metadata(), "embeddingProfileId"),
                    uuid(hit.metadata(), "tenantId"), uuid(hit.metadata(), "knowledgeBaseId"),
                    uuid(hit.metadata(), "documentId"));
            parsed.add(candidate);
            if (candidate.chunkId() != null) chunkIds.add(candidate.chunkId());
            if (candidate.versionId() != null) versionIds.add(candidate.versionId());
        }
        Map<UUID, ChunkEntity> chunkById = new HashMap<>();
        for (ChunkEntity row : chunks.selectBatchIds(chunkIds)) chunkById.put(row.getId(), row);
        Map<UUID, DocumentVersionEntity> versionById = new HashMap<>();
        List<UUID> documentIds = new ArrayList<>();
        for (DocumentVersionEntity row : versions.selectBatchIds(versionIds)) {
            versionById.put(row.getId(), row);
            if (!documentIds.contains(row.getDocumentId())) documentIds.add(row.getDocumentId());
        }
        Map<UUID, DocumentEntity> documentById = new HashMap<>();
        if (!documentIds.isEmpty()) {
            for (DocumentEntity row : documents.selectBatchIds(documentIds)) documentById.put(row.getId(), row);
        }
        Map<UUID, Map<UUID, String>> statusByProfile = new HashMap<>();
        for (Candidate candidate : parsed) {
            if (candidate.chunkId() == null || candidate.profileId() == null) continue;
            statusByProfile.computeIfAbsent(candidate.profileId(), key -> new HashMap<>());
        }
        for (Map.Entry<UUID, Map<UUID, String>> entry : statusByProfile.entrySet()) {
            List<UUID> ids = new ArrayList<>();
            for (Candidate candidate : parsed) {
                if (entry.getKey().equals(candidate.profileId()) && candidate.chunkId() != null) {
                    ids.add(candidate.chunkId());
                }
            }
            for (ChunkVectorEntity row : chunkVectors.selectByChunkIds(entry.getKey(), ids)) {
                entry.getValue().put(row.getChunkId(), row.getIndexStatus());
            }
        }

        List<VectorSearchResult> kept = new ArrayList<>(candidates.size());
        for (Candidate candidate : parsed) {
            String reason = rejectionReason(candidate, chunkById, versionById, documentById, statusByProfile);
            if (reason == null) {
                kept.add(candidate.hit());
            } else {
                rejected.merge(reason, 1, Integer::sum);
            }
        }
        if (!rejected.isEmpty()) {
            log.info("检索门禁丢弃 {} 条结果，保留 {} 条：{}", candidates.size() - kept.size(), kept.size(), rejected);
        }
        return new Outcome(kept, rejected);
    }

    /** @return null 表示可以返回给调用方 */
    private String rejectionReason(Candidate candidate, Map<UUID, ChunkEntity> chunkById,
                                   Map<UUID, DocumentVersionEntity> versionById,
                                   Map<UUID, DocumentEntity> documentById,
                                   Map<UUID, Map<UUID, String>> statusByProfile) {
        if (candidate.chunkId() == null) return CHUNK_MISSING;               // 无法证明资源仍可访问的历史向量必须拒绝
        ChunkEntity chunk = chunkById.get(candidate.chunkId());
        if (chunk == null) return CHUNK_MISSING;                            // 切片行已删除（含被引用保留以外的清理）
        DocumentVersionEntity version = versionById.get(candidate.versionId());
        if (version == null) return VERSION_UNAVAILABLE;
        DocumentEntity document = documentById.get(version.getDocumentId());
        if (document == null || document.getDeletedAt() != null || "DELETED".equals(document.getStatus())) {
            return DOCUMENT_DELETED;
        }
        // Qdrant payload is a filter/display hint, never the resource relationship authority.
        // Verify the entire Chunk -> Version -> Document chain and ensure payload scope agrees
        // with MySQL so a stale/malformed point cannot relabel another version's chunk as active.
        if (!Objects.equals(version.getId(), chunk.getDocumentVersionId())
                || !Objects.equals(version.getDocumentId(), document.getId())
                || !Objects.equals(version.getTenantId(), document.getTenantId())
                || !Objects.equals(candidate.documentId(), document.getId())
                || !Objects.equals(candidate.tenantId(), document.getTenantId())
                || !Objects.equals(candidate.knowledgeBaseId(), document.getKnowledgeBaseId())) {
            return VERSION_UNAVAILABLE;
        }
        String status = statusByProfile.getOrDefault(candidate.profileId(), Map.of()).get(candidate.chunkId());
        if (!"INDEXED".equals(status)) return INDEX_NOT_READY;              // 缺行也算未索引
        if (!"COMPLETED".equals(version.getStatus())) {
            return VERSION_UNAVAILABLE;
        }
        UUID activeId = document.getActiveVersionId();
        // DR-12：只检索活动版本；从未激活过版本的文档（active_version_id IS NULL）同样拒绝
        if (!version.getId().equals(activeId)) return NOT_ACTIVE_VERSION;
        return null;
    }

    private UUID uuid(Map<String, Object> metadata, String key) {
        if (metadata == null) return null;
        Object value = metadata.get(key);
        if (value == null) return null;
        try {
            return UUID.fromString(value.toString());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private record Candidate(VectorSearchResult hit, UUID chunkId, UUID versionId, UUID profileId,
                             UUID tenantId, UUID knowledgeBaseId, UUID documentId) {
    }
}
