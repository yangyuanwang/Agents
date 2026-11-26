package com.example.rag.service.processing;

import com.example.rag.persistence.entity.ProcessingTaskEntity;

import java.util.List;

/**
 * 一类（或多类）processing_task 的执行者。Worker 按 {@code task_type} 路由，不关心业务细节。
 *
 * <p>约定：实现必须幂等（同一资源重复执行结果一致），并在耗时步骤之间调用
 * {@link ProcessingTaskService#heartbeat} 续租；租约丢失时抛 {@link ProcessingTaskService.LeaseLostException}，
 * 由 Worker 静默放弃而不是覆盖新持有者的状态。</p>
 */
public interface ProcessingTaskHandler {

    List<String> taskTypes();

    void handle(ProcessingTaskEntity task);
}
