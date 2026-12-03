package com.example.rag.service.processing;

import com.example.rag.config.ProcessingProperties;
import com.example.rag.persistence.entity.ProcessingTaskEntity;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * MySQL 轮询式处理 Worker（ADR-009：task table + polling worker，不引入 broker）。
 *
 * <p>每一轮最多领取「空闲槽位数」个任务，租约保证多进程部署时同一任务只有一个执行者；
 * 进程崩溃后 lease_expires_at 过期，任务会被重新领取，因此 handler 必须幂等（见 ADR-016）。</p>
 */
@Component
public class DocumentProcessingWorker {

    private static final Logger log = LoggerFactory.getLogger(DocumentProcessingWorker.class);

    private final ProcessingTaskService tasks;
    private final ProcessingProperties properties;
    private final Map<String, ProcessingTaskHandler> handlers = new ConcurrentHashMap<>();
    private final ExecutorService pool;
    private final ScheduledExecutorService leaseRenewal;
    private final Semaphore slots;
    private final Map<java.util.UUID, ActiveExecution> activeExecutions = new ConcurrentHashMap<>();

    public DocumentProcessingWorker(ProcessingTaskService tasks, ProcessingProperties properties,
                                   List<ProcessingTaskHandler> handlerBeans) {
        this.tasks = tasks;
        this.properties = properties;
        for (ProcessingTaskHandler handler : handlerBeans) {
            for (String taskType : handler.taskTypes()) {
                ProcessingTaskHandler previous = handlers.put(taskType, handler);
                if (previous != null) {
                    throw new IllegalStateException("Duplicate ProcessingTaskHandler for task type " + taskType);
                }
            }
        }
        int concurrency = Math.max(1, properties.getConcurrency());
        this.slots = new Semaphore(concurrency);
        this.pool = Executors.newFixedThreadPool(concurrency, workerThreadFactory());
        this.leaseRenewal = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "doc-processing-lease-renewal");
            thread.setDaemon(true);
            return thread;
        });
        long renewalIntervalMs = Math.max(100L, properties.getLeaseSeconds() * 1000L / 3L);
        this.leaseRenewal.scheduleWithFixedDelay(this::renewActiveLeases,
                renewalIntervalMs, renewalIntervalMs, TimeUnit.MILLISECONDS);
        log.info("文档处理 Worker 已启动：workerId={} concurrency={} handlers={}",
                tasks.workerId(), concurrency, handlers.keySet());
    }

    @Scheduled(fixedDelayString = "${app.processing.poll-interval-ms:5000}")
    public void poll() {
        if (!properties.isEnabled()) return;
        int free = slots.availablePermits();
        if (free <= 0) return;
        List<ProcessingTaskEntity> claimable;
        try {
            claimable = tasks.findClaimable(Math.min(free, properties.getClaimBatchSize()));
        } catch (RuntimeException e) {
            log.warn("任务轮询失败（数据库或网络），下一轮重试：{}", e.getMessage());
            return;
        }
        for (ProcessingTaskEntity task : claimable) {
            if (!slots.tryAcquire()) break;
            if (!tasks.claim(task)) {
                slots.release();
                continue;
            }
            try {
                pool.submit(() -> execute(task));
            } catch (RejectedExecutionException e) {
                tasks.fail(task, task.getStage(), "WORKER_SHUTTING_DOWN", "Worker cannot accept the task", true);
                slots.release();
            }
        }
    }

    /**
     * 同步领取并执行一轮，供测试和「立即处理」场景使用。
     *
     * @return 本轮实际执行的任务数
     */
    public int drainOnce(int limit) {
        List<ProcessingTaskEntity> claimable = tasks.findClaimable(limit);
        int executed = 0;
        for (ProcessingTaskEntity task : claimable) {
            if (!tasks.claim(task)) continue;
            execute(task);
            executed++;
        }
        return executed;
    }

    private void execute(ProcessingTaskEntity task) {
        activeExecutions.put(task.getId(), new ActiveExecution(task, Thread.currentThread()));
        try {
            ProcessingTaskHandler handler = handlers.get(task.getTaskType());
            if (handler == null) {
                tasks.fail(task, task.getStage(), "NO_HANDLER",
                        "No ProcessingTaskHandler registered for task type " + task.getTaskType(), false);
                return;
            }
            tasks.heartbeat(task, task.getStage() == null ? "STARTED" : task.getStage());
            handler.handle(task);
            activeExecutions.remove(task.getId());
            tasks.succeed(task, task.getStage() == null ? "NOOP" : task.getStage());
        } catch (ProcessingTaskService.TaskCancelledException cancelled) {
            activeExecutions.remove(task.getId());
            boolean finalized = tasks.finishCancellation(task);
            if (finalized && ProcessingTaskService.TASK_PROCESS_VERSION.equals(task.getTaskType())) {
                tasks.enqueue(ProcessingTaskService.RESOURCE_DOCUMENT_VERSION, task.getResourceId(),
                        ProcessingTaskService.TASK_DELETE_VERSION_INDEX, task.getTenantId(), task.getCreatedBy(), 10);
            }
            log.info("任务 {} 已协作取消", task.getId());
        } catch (ProcessingTaskService.LeaseLostException lost) {
            activeExecutions.remove(task.getId());
            log.warn("任务 {} 租约已转移，放弃本次执行：{}", task.getId(), lost.getMessage());
        } catch (ProcessingException e) {
            activeExecutions.remove(task.getId());
            log.error("任务 {} 失败（{}）：{}", task.getId(), e.getErrorCode(), e.getMessage());
            tasks.fail(task, task.getStage(), e.getErrorCode(), e.getMessage(), e.isRetryable());
        } catch (Throwable e) {
            activeExecutions.remove(task.getId());
            log.error("任务 {} 未预期异常", task.getId(), e);
            tasks.fail(task, task.getStage(), e.getClass().getSimpleName(), describe(e), true);
        } finally {
            activeExecutions.remove(task.getId());
            slots.release();
        }
    }

    /** Keeps a lease alive while parsing or an external model/vector call is blocked. */
    private void renewActiveLeases() {
        for (ActiveExecution active : activeExecutions.values()) {
            ProcessingTaskEntity task = active.task();
            try {
                tasks.heartbeat(task, null);
            } catch (ProcessingTaskService.LeaseLostException lost) {
                active.thread().interrupt();
                log.warn("任务 {} 定时续租失败，已中断本地执行线程", task.getId());
            } catch (RuntimeException failure) {
                // A transient DB failure is retried on the next tick; all writes remain fenced.
                log.warn("任务 {} 定时续租暂时失败，后续周期重试：{}", task.getId(), failure.getMessage());
            }
        }
    }

    private record ActiveExecution(ProcessingTaskEntity task, Thread thread) { }

    private String describe(Throwable e) {
        String message = e.getMessage();
        StringBuilder text = new StringBuilder(e.getClass().getSimpleName());
        if (message != null && !message.isBlank()) text.append(": ").append(message);
        Throwable cause = e.getCause();
        if (cause != null && cause != e) {
            text.append(" / caused by ").append(cause.getClass().getSimpleName());
            if (cause.getMessage() != null) text.append(": ").append(cause.getMessage());
        }
        return text.toString();
    }

    private ThreadFactory workerThreadFactory() {
        AtomicInteger counter = new AtomicInteger(1);
        return runnable -> {
            Thread thread = new Thread(runnable, "doc-processing-" + counter.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
    }

    @PreDestroy
    void shutdown() {
        leaseRenewal.shutdownNow();
        pool.shutdownNow();
    }
}
