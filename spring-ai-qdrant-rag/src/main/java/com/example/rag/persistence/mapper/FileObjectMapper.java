package com.example.rag.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.rag.persistence.entity.FileObjectEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.UUID;

@Mapper
public interface FileObjectMapper extends BaseMapper<FileObjectEntity> {
    FileObjectEntity selectByIdForUpdate(@Param("id") UUID id);

    int countLinkedToKnowledgeBase(@Param("knowledgeBaseId") UUID knowledgeBaseId, @Param("tenantId") UUID tenantId, @Param("fileId") UUID fileId);

    int countVersionReferences(@Param("tenantId") UUID tenantId, @Param("fileId") UUID fileId);

    int markDeleting(@Param("id") UUID id, @Param("updatedAt") LocalDateTime updatedAt);

    int markDeleted(@Param("id") UUID id, @Param("deletedAt") LocalDateTime deletedAt);

    int touch(@Param("id") UUID id, @Param("updatedAt") LocalDateTime updatedAt);

    java.util.List<UUID> findExpiredDeleting(@Param("cutoff") LocalDateTime cutoff, @Param("limit") int limit);
}
