package com.example.rag.service.processing;

import com.example.rag.config.ProcessingProperties;
import com.example.rag.persistence.entity.ProcessingTaskEntity;
import com.example.rag.persistence.mapper.ProcessingTaskMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * processing_task 的入队、领取与状态推进（ADR-009 / ADR-016）。
 *
 * <p>MySQL 与 Qdrant 没有共享事务，因此这里只做 at-least-once 交付：领取是单语句条件 UPDATE，
 * 处理逻辑必须幂等；租约过期后同一任务可以被其他 worker 重新领取。</p>
 */
@Service
public class ProcessingTaskService {

    public static final String RESOURCE_DOCUMENT_VERSION = "DOCUMENT_VERSION";
    public static final String RESOURCE_CHUNK = "CHUNK";
    public static final String RESOURCE_DOCUMENT = "DOCUMENT";
    public static final String TASK_PROCESS_VERSION = "PROCESS_DOCUMENT_VERSION";
    public static final String TASK_INDEX_CHUNK = "INDEX_CHUNK";
    public static final String TASK_DELETE_CHUNK_INDEX = "DELETE_CHUNK_INDEX";
    public static final String TASK_DELETE_DOCUMENT_INDEX = "DELETE_DOCUMENT_INDEX";
    public static final String TASK_DELETE_VERSION_INDEX = "DELETE_VERSION_INDEX";

    public static final String QUEUED = "QUEUED";
    public static final String RUNNING = "RUNNING";
    public static final String SUCCEEDED = "SUCCEEDED";
    public static final String FAILED = "FAILED";

    private static final Logger log = LoggerFactory.getLogger(ProcessingTaskService.class);

    private final ProcessingTaskMapper tasks;
    private final ProcessingProperties properties;
    private final String workerId = "worker-" + UUID.randomUUID().toString().substring(0, 8);

    public ProcessingTaskService(ProcessingTaskMapper tasks, ProcessingProperties properties) {
        this.tasks = tasks;
        this.properties = properties;
    }

    public String workerId() { return workerId; }

    /** 同一资源只保留一个未完成任务；重复调用返回既有任务，保证入队幂等。 */
    public ProcessingTaskEntity enqueue(String resourceType, UUID resourceId, String taskType,
                                        UUID tenantId, UUID createdBy, int priority) {
        LocalDateTime now = LocalDateTime.now();
        ProcessingTaskEntity task = new ProcessingTaskEntity();
        task.setId(UUID.randomUUID());
        task.setTenantId(tenantId);
        task.setResourceType(resourceType);
        task.setResourceId(resourceId);
        task.setTaskType(taskType);
        task.setStatus(QUEUED);
        task.setStage(null);
        task.setProgressPercent(0);
        task.setPriority(priority);
        task.setAvailableAt(now);
        task.setAttemptCount(0);
        task.setMaxAttempts(properties.getMaxAttempts());
        task.setCreatedBy(createdBy);
        task.setCreatedAt(now);
        task.setUpdatedAt(now);
        // V8's generated unique key is the cross-worker arbiter. The XML upsert is
        // a no-op when another request has already opened a task for this resource.
        for (int attempt = 0; attempt < 2; attempt++) {
            tasks.insertIfNoOpenTask(task);
            ProcessingTaskEntity winner = tasks.selectOpenForResource(resourceType, resourceId);
            if (winner != null) {
                if (!task.getId().equals(winner.getId())) {
                    log.debug("任务已存在，跳过入队 type={} resource={} task={}", resourceType, resourceId, winner.getTaskType());
                }
                return winner;
            }
            ProcessingTaskEntity created = tasks.selectById(task.getId());
            if (created != null) return created;
            // The prior open task may have become terminal between the upsert and
            // lookup. Retry once so this call either creates or observes an open task.
        }
        throw new IllegalStateException("Unable to enqueue or find active processing task for resource " + resourceId);
    }

    public List<ProcessingTaskEntity> findClaimable(int limit) {
        LocalDateTime now = LocalDateTime.now();
        return tasks.selectClaimable(now, workerId, limit);
    }

    /** @return 是否成功把任务占为己有 */
    public boolean claim(ProcessingTaskEntity task) {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime expires = now.plusSeconds(properties.getLeaseSeconds());
        boolean claimed = tasks.tryClaim(task.getId(), workerId, now, expires) == 1;
        if (claimed) {
            task.setStatus(RUNNING);
            task.setLeaseOwner(workerId);
            task.setLeaseExpiresAt(expires);
            task.setHeartbeatAt(now);
            task.setAttemptCount((task.getAttemptCount() == null ? 0 : task.getAttemptCount()) + 1);
            task.setProgressPercent(0);
        }
        return claimed;
    }

    /** 执行过程中的心跳兼续租；租约所有者不是自己时抛异常，让上层立即停手避免双写。 */
    public void heartbeat(ProcessingTaskEntity task, String stage) {
        LocalDateTime now = LocalDateTime.now();
        int updated = tasks.renewLease(task.getId(), workerId, now, now.plusSeconds(properties.getLeaseSeconds()));
        if (updated == 0) {
            throw new LeaseLostException("Lease lost for task " + task.getId());
        }
        if (stage != null && !stage.equals(task.getStage())) {
            tasks.updateStage(task.getId(), workerId, stage, now);
            task.setStage(stage);
        }
    }

    /** Persists a real progress checkpoint; stale workers cannot overwrite a new lease owner. */
    public void reportProgress(ProcessingTaskEntity task, int progress) {
        int bounded = Math.max(0, Math.min(100, progress));
        LocalDateTime now = LocalDateTime.now();
        if (tasks.updateProgress(task.getId(), workerId, bounded, now) == 0) {
            throw new LeaseLostException("Lease lost while updating progress for task " + task.getId());
        }
        task.setProgressPercent(bounded);
    }

    public void succeed(ProcessingTaskEntity task, String stage) {
        LocalDateTime now = LocalDateTime.now();
        int updated = tasks.markSucceeded(task.getId(), workerId, stage, now);
        if (updated == 0) {
            log.warn("任务 {} 已完成阶段 {}，但租约已不属于 {}，不覆盖状态", task.getId(), stage, workerId);
        } else {
            task.setProgressPercent(100);
        }
    }

    public void fail(ProcessingTaskEntity task, String stage, String errorCode, String errorMessage) {
        fail(task, stage, errorCode, errorMessage, true);
    }

    /**
     * 失败处理：可重试且还有次数就退回 QUEUED 并退避，否则进入 FAILED 终态。
     * 无论哪种都清空租约，让任务立刻可被重新领取或被人工看到。
     */
    public void fail(ProcessingTaskEntity task, String stage, String errorCode, String errorMessage, boolean retryable) {
        LocalDateTime now = LocalDateTime.now();
        int attempts = task.getAttemptCount() == null ? 0 : task.getAttemptCount();
        Integer max = task.getMaxAttempts() == null ? properties.getMaxAttempts() : task.getMaxAttempts();
        boolean terminal = !retryable || (max != null && attempts >= max);
        LocalDateTime availableAt = terminal ? now : now.plusNanos(properties.getRetryBackoffMs() * 1_000_000L);
        tasks.markFailed(task.getId(), workerId, terminal ? FAILED : QUEUED,
                terminal ? failedStage(stage) : stage,
                abbreviate(errorCode, 64), abbreviate(errorMessage, 1000),
                availableAt, terminal ? now : null, now);
        if (terminal) {
            log.error("任务 {} 判定失败终态（attempt={}/{}, retryable={}）：{}", task.getId(), attempts, max, retryable, errorCode);
        } else {
            log.warn("任务 {} 第 {} 次尝试失败（{}），{}ms 后重试", task.getId(), attempts, errorCode,
                    properties.getRetryBackoffMs());
        }
    }

    /** 重试中的任务保持原阶段名，只有终态才标 *_FAILED，避免多次失败叠加出 PARSING_FAILED_FAILED。 */
    private String failedStage(String stage) {
        if (stage == null) return "FAILED";
        return stage.endsWith("_FAILED") ? stage : stage + "_FAILED";
    }

    public boolean hasOpenTask(String resourceType, UUID resourceId) {
        return tasks.countOpenByResource(resourceType, resourceId) > 0;
    }

    public ProcessingTaskEntity latestForResource(String resourceType, UUID resourceId) {
        return tasks.selectLatestForResource(resourceType, resourceId);
    }

    public int requestCancellation(String resourceType, UUID resourceId, String taskType, UUID actorId, String reason) {
        return cancelQueued(resourceType, resourceId, taskType, actorId, reason)
                + requestRunningCancellation(resourceType, resourceId, taskType, actorId, reason);
    }

    public int cancelQueued(String resourceType, UUID resourceId, String taskType, UUID actorId, String reason) {
        LocalDateTime now = LocalDateTime.now();
        String safeReason = abbreviate(reason == null || reason.isBlank() ? "User requested cancellation" : reason.trim(), 500);
        return tasks.cancelQueuedByResource(resourceType, resourceId, taskType, actorId, safeReason, now);
    }

    public int requestRunningCancellation(String resourceType, UUID resourceId, String taskType, UUID actorId, String reason) {
        LocalDateTime now = LocalDateTime.now();
        String safeReason = abbreviate(reason == null || reason.isBlank() ? "User requested cancellation" : reason.trim(), 500);
        return tasks.requestRunningCancellation(resourceType, resourceId, taskType, actorId, safeReason, now);
    }

    public void checkCancellation(ProcessingTaskEntity task) {
        if (tasks.isCancellationRequested(task.getId())) throw new TaskCancelledException(task.getId());
    }

    public boolean finishCancellation(ProcessingTaskEntity task) {
        return tasks.finishCancellation(task.getId(), workerId, LocalDateTime.now()) == 1;
    }

    public static class TaskCancelledException extends RuntimeException {
        public TaskCancelledException(UUID id) { super("Cancellation requested for task " + id); }
    }

    private String abbreviate(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }

    /** 租约丢失：当前执行必须停止写入，交由新持有者重放。 */
    public static class LeaseLostException extends RuntimeException {
        public LeaseLostException(String message) { super(message); }
    }
}
