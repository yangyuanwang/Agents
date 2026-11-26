package com.example.rag.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.rag.persistence.entity.ProcessingTaskEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Mapper
public interface ProcessingTaskMapper extends BaseMapper<ProcessingTaskEntity> {

    /**
     * 可领取任务 = 未开始、或租约已过期/同 owner 重入的 RUNNING 任务。
     * 排序使用 ix_task_claim(status, available_at, lease_expires_at, priority)。
     */
    @Select("SELECT * FROM processing_task WHERE status IN ('QUEUED','RUNNING') AND available_at <= #{now} "
            + "AND (lease_owner = #{owner} OR lease_expires_at IS NULL OR lease_expires_at <= #{now}) "
            + "AND (max_attempts IS NULL OR attempt_count < max_attempts) "
            + "ORDER BY priority DESC, available_at ASC LIMIT #{limit}")
    List<ProcessingTaskEntity> selectClaimable(@Param("now") LocalDateTime now, @Param("owner") String owner,
                                              @Param("limit") int limit);

    /** 单语句原子领取：并发 Worker 中只有一个能把同一行改成 RUNNING。 */
    @Update("UPDATE processing_task SET status='RUNNING', lease_owner=#{owner}, lease_expires_at=#{expires}, "
            + "heartbeat_at=#{now}, started_at=COALESCE(started_at, #{now}), attempt_count=attempt_count+1, updated_at=#{now} "
            + "WHERE id=#{id} AND status IN ('QUEUED','RUNNING') "
            + "AND (lease_owner = #{owner} OR lease_expires_at IS NULL OR lease_expires_at <= #{now})")
    int tryClaim(@Param("id") UUID id, @Param("owner") String owner, @Param("now") LocalDateTime now,
                 @Param("expires") LocalDateTime expires);

    @Update("UPDATE processing_task SET lease_expires_at=#{expires}, heartbeat_at=#{now}, updated_at=#{now} "
            + "WHERE id=#{id} AND status='RUNNING' AND lease_owner=#{owner}")
    int renewLease(@Param("id") UUID id, @Param("owner") String owner, @Param("now") LocalDateTime now,
                   @Param("expires") LocalDateTime expires);

    @Update("UPDATE processing_task SET status='SUCCEEDED', stage=CONCAT(#{stage},'_DONE'), completed_at=#{now}, "
            + "updated_at=#{now}, lease_owner=NULL, lease_expires_at=NULL, error_code=NULL, error_message=NULL "
            + "WHERE id=#{id} AND lease_owner=#{owner}")
    int markSucceeded(@Param("id") UUID id, @Param("owner") String owner, @Param("stage") String stage,
                      @Param("now") LocalDateTime now);

    /**
     * 同一个语句写终态或退避重排；只有仍持有租约的 worker 能更新，避免过期执行覆盖新认领者。
     * stage 由调用方决定是否加 {@code _FAILED} 后缀：重试中的任务保留原阶段名，方便观察卡在哪一步。
     */
    @Update("UPDATE processing_task SET status=#{status}, stage=#{stage}, error_code=#{errorCode}, "
            + "error_message=#{errorMessage}, available_at=#{availableAt}, completed_at=#{completedAt}, updated_at=#{now}, "
            + "lease_owner=NULL, lease_expires_at=NULL WHERE id=#{id} AND lease_owner=#{owner}")
    int markFailed(@Param("id") UUID id, @Param("owner") String owner, @Param("status") String status,
                   @Param("stage") String stage,
                   @Param("errorCode") String errorCode, @Param("errorMessage") String errorMessage,
                   @Param("availableAt") LocalDateTime availableAt, @Param("completedAt") LocalDateTime completedAt,
                   @Param("now") LocalDateTime now);

    /** 只更新阶段心跳，不改变租约所有权。 */
    @Update("UPDATE processing_task SET stage=#{stage}, heartbeat_at=#{now}, updated_at=#{now} "
            + "WHERE id=#{id} AND lease_owner=#{owner} AND status='RUNNING'")
    int updateStage(@Param("id") UUID id, @Param("owner") String owner, @Param("stage") String stage,
                    @Param("now") LocalDateTime now);

    @Select("SELECT COUNT(*) FROM processing_task WHERE resource_type=#{resourceType} AND resource_id=#{resourceId} "
            + "AND status IN ('QUEUED','RUNNING')")
    int countOpenByResource(@Param("resourceType") String resourceType, @Param("resourceId") UUID resourceId);
}
