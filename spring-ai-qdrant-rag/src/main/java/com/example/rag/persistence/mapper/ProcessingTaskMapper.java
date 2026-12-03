package com.example.rag.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.rag.persistence.entity.ProcessingTaskEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Mapper
public interface ProcessingTaskMapper extends BaseMapper<ProcessingTaskEntity> {
    int insertIfNoOpenTask(@Param("task") ProcessingTaskEntity task);
    ProcessingTaskEntity selectOpenForResource(@Param("resourceType") String resourceType,
                                               @Param("resourceId") UUID resourceId);

    /**
     * 可领取任务 = 未开始、或租约已过期/同 owner 重入的 RUNNING 任务。
     * 排序使用 ix_task_claim(status, available_at, lease_expires_at, priority)。
     */
    List<ProcessingTaskEntity> selectClaimable(@Param("now") LocalDateTime now, @Param("owner") String owner,
                                              @Param("limit") int limit);

    /** 单语句原子领取：并发 Worker 中只有一个能把同一行改成 RUNNING。 */
    int tryClaim(@Param("id") UUID id, @Param("owner") String owner, @Param("now") LocalDateTime now,
                 @Param("expires") LocalDateTime expires);

    int renewLease(@Param("id") UUID id, @Param("owner") String owner, @Param("now") LocalDateTime now,
                   @Param("expires") LocalDateTime expires);

    int markSucceeded(@Param("id") UUID id, @Param("owner") String owner, @Param("stage") String stage,
                      @Param("now") LocalDateTime now);

    /**
     * 同一个语句写终态或退避重排；只有仍持有租约的 worker 能更新，避免过期执行覆盖新认领者。
     * stage 由调用方决定是否加 {@code _FAILED} 后缀：重试中的任务保留原阶段名，方便观察卡在哪一步。
     */
    int markFailed(@Param("id") UUID id, @Param("owner") String owner, @Param("status") String status,
                   @Param("stage") String stage,
                   @Param("errorCode") String errorCode, @Param("errorMessage") String errorMessage,
                   @Param("availableAt") LocalDateTime availableAt, @Param("completedAt") LocalDateTime completedAt,
                   @Param("now") LocalDateTime now);

    /** 只更新阶段心跳，不改变租约所有权。 */
    int updateStage(@Param("id") UUID id, @Param("owner") String owner, @Param("stage") String stage,
                    @Param("now") LocalDateTime now);
    int updateProgress(@Param("id") UUID id, @Param("owner") String owner,
                       @Param("progress") int progress, @Param("now") LocalDateTime now);

    int countOpenByResource(@Param("resourceType") String resourceType, @Param("resourceId") UUID resourceId);

    int requestRunningCancellation(@Param("resourceType") String resourceType, @Param("resourceId") UUID resourceId,
                                  @Param("taskType") String taskType,
                                  @Param("actorId") UUID actorId, @Param("reason") String reason, @Param("now") LocalDateTime now);
    int cancelQueuedByResource(@Param("resourceType") String resourceType, @Param("resourceId") UUID resourceId,
                               @Param("taskType") String taskType,
                               @Param("actorId") UUID actorId, @Param("reason") String reason, @Param("now") LocalDateTime now);
    int finishCancellation(@Param("id") UUID id, @Param("owner") String owner, @Param("now") LocalDateTime now);
    boolean isCancellationRequested(@Param("id") UUID id);
    ProcessingTaskEntity selectLatestForResource(@Param("resourceType") String resourceType, @Param("resourceId") UUID resourceId);
    java.util.List<ProcessingTaskEntity> findExpiredExhausted(@Param("now") LocalDateTime now, @Param("limit") int limit);
    int failExpiredLease(@Param("id") UUID id, @Param("now") LocalDateTime now);
    int cancelExpiredLease(@Param("id") UUID id, @Param("now") LocalDateTime now);
}
