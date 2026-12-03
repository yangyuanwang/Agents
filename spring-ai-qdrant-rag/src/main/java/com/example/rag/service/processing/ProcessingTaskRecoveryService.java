package com.example.rag.service.processing;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.example.rag.persistence.entity.DocumentVersionEntity;
import com.example.rag.persistence.mapper.DocumentVersionMapper;
import com.example.rag.persistence.mapper.ProcessingTaskMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/** Converts abandoned, exhausted worker leases into explicit terminal task/version failures. */
@Service
public class ProcessingTaskRecoveryService {
    private final ProcessingTaskMapper tasks;
    private final DocumentVersionMapper versions;
    private final ProcessingTaskService processingTasks;

    public ProcessingTaskRecoveryService(ProcessingTaskMapper tasks, DocumentVersionMapper versions, ProcessingTaskService processingTasks) {
        this.tasks = tasks;
        this.versions = versions;
        this.processingTasks = processingTasks;
    }

    @Scheduled(fixedDelayString = "${app.processing.lease-recovery-interval-ms:60000}")
    @Transactional
    public void failExhaustedExpiredLeases() {
        LocalDateTime now = LocalDateTime.now();
        for (var task : tasks.findExpiredExhausted(now, 100)) {
            boolean cancelled = Boolean.TRUE.equals(task.getCancelRequested());
            int updated = cancelled ? tasks.cancelExpiredLease(task.getId(), now) : tasks.failExpiredLease(task.getId(), now);
            if (updated == 1 && ProcessingTaskService.TASK_PROCESS_VERSION.equals(task.getTaskType())) {
                versions.update(null, new LambdaUpdateWrapper<DocumentVersionEntity>()
                        .eq(DocumentVersionEntity::getId, task.getResourceId())
                        .eq(DocumentVersionEntity::getStatus, "PROCESSING")
                        .set(DocumentVersionEntity::getStatus, cancelled ? "CANCELLED" : "FAILED")
                        .set(DocumentVersionEntity::getErrorCode, cancelled ? "CANCELLED_BY_USER" : "WORKER_LEASE_EXPIRED")
                        .set(DocumentVersionEntity::getErrorMessage, cancelled ? task.getCancelReason() : "Processing worker stopped after maximum lease attempts"));
                if (cancelled) processingTasks.enqueue(ProcessingTaskService.RESOURCE_DOCUMENT_VERSION, task.getResourceId(),
                        ProcessingTaskService.TASK_DELETE_VERSION_INDEX, task.getTenantId(), task.getCancelRequestedBy(), 10);
            }
        }
    }
}
