package com.example.rag.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.rag.persistence.entity.DocumentVersionEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import java.time.LocalDateTime;
import java.util.UUID;

@Mapper
public interface DocumentVersionMapper extends BaseMapper<DocumentVersionEntity> {
    int markCancelledForLease(@Param("versionId") UUID versionId, @Param("taskId") UUID taskId,
                              @Param("owner") String owner, @Param("now") LocalDateTime now);
    int updateForLease(@Param("versionId") UUID versionId, @Param("taskId") UUID taskId, @Param("owner") String owner,
                       @Param("now") LocalDateTime now, @Param("status") String status,
                       @Param("errorCode") String errorCode, @Param("errorMessage") String errorMessage,
                       @Param("processingConfig") String processingConfig);
}
