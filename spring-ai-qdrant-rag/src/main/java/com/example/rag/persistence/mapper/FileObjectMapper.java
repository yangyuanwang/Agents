package com.example.rag.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.rag.persistence.entity.FileObjectEntity;
import com.example.rag.persistence.entity.DocumentEntity;
import com.example.rag.persistence.entity.DocumentVersionEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.UUID;

@Mapper
public interface FileObjectMapper extends BaseMapper<FileObjectEntity> {
    FileObjectEntity selectByIdForUpdate(@Param("id") UUID id);
    FileObjectEntity selectByTenantAndHashForUpdate(@Param("tenantId") UUID tenantId, @Param("hash") byte[] hash);

    int countLinkedToKnowledgeBase(@Param("knowledgeBaseId") UUID knowledgeBaseId, @Param("tenantId") UUID tenantId, @Param("fileId") UUID fileId);

    int countVersionReferences(@Param("tenantId") UUID tenantId, @Param("fileId") UUID fileId);
    int incrementReference(@Param("id") UUID id);
    int reconcileReferenceCount(@Param("id") UUID id);
    java.util.List<FileObjectEntity> findReferenceCountMismatches(@Param("limit") int limit);

    int markDeleting(@Param("id") UUID id, @Param("updatedAt") LocalDateTime updatedAt);

    int markDeleted(@Param("id") UUID id, @Param("deletedAt") LocalDateTime deletedAt);

    int touch(@Param("id") UUID id, @Param("updatedAt") LocalDateTime updatedAt);

    java.util.List<UUID> findExpiredDeleting(@Param("cutoff") LocalDateTime cutoff, @Param("limit") int limit);
    DocumentEntity findDownloadDocument(@Param("knowledgeBaseId") UUID knowledgeBaseId, @Param("documentId") UUID documentId, @Param("tenantId") UUID tenantId);
    DocumentVersionEntity findDownloadVersion(@Param("documentId") UUID documentId, @Param("versionId") UUID versionId, @Param("fileId") UUID fileId, @Param("tenantId") UUID tenantId);
    int insertStorageReleaseFact(@Param("id") UUID id, @Param("tenantId") UUID tenantId, @Param("fileId") UUID fileId, @Param("bytes") long bytes, @Param("createdAt") LocalDateTime createdAt);
}
