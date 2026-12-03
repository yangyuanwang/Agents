# ADR-016：处理任务租约与 MySQL/Qdrant 一致性

## 状态

Accepted（2026-12-03 V1.0 定稿）。本 ADR 落实 ADR-009 的 PENDING 项（超时、租约、心跳、重试、优先级）与一致性分析 C3/C5 的协调方案。文中数值被 [`../requirements/V1.0-final-baseline.md`](../requirements/V1.0-final-baseline.md) 采纳为 V1.0 初始实施基线；压测后调整走配置变更与需求变更，不阻塞实现。

## 决策背景

ADR-009 定了「MySQL 任务表 + 轮询 Worker」，但没有定租约时长、重试与退避策略；同时 Qdrant 与 MySQL 没有共享事务（一致性分析 C5），逻辑删除后向量点可能仍然存在（C3）。在这两个前提下，如果检索仍然信任 Qdrant 的返回，就会出现「文档已删除但还能被问答引用」的脏结果。

## 决策内容

### 任务领取：单语句条件 UPDATE

`processing_task` 已具备 `lease_owner / lease_expires_at / heartbeat_at / attempt_count / max_attempts / checkpoint` 列，领取不靠先查后改的两步：

```sql
UPDATE processing_task
   SET status='RUNNING', lease_owner=?, lease_expires_at=?, heartbeat_at=?,
       started_at=COALESCE(started_at, ?), attempt_count=attempt_count+1, updated_at=?
 WHERE id=? AND status IN ('QUEUED','RUNNING')
   AND (lease_owner = ? OR lease_expires_at IS NULL OR lease_expires_at <= ?)
```

同一行并发只有一个 Worker 能改成 `RUNNING`；`lease_owner = self` 让同一进程崩溃重启后的重入成为可能。可领取查询走 `ix_task_claim(status, available_at, lease_expires_at, priority)`，按 `priority DESC, available_at ASC` 排序。

### 首轮默认值

| 参数 | 默认值 | 配置键 |
|---|---|---|
| 轮询间隔 | 5000 ms | `app.processing.poll-interval-ms` |
| 单次领取上限 | 5 | `app.processing.claim-batch-size` |
| 进程内并发 | 2 | `app.processing.concurrency` |
| 租约时长 | 120 s | `app.processing.lease-seconds` |
| 最大尝试次数 | 3 | `app.processing.max-attempts` |
| 失败退避 | 30000 ms | `app.processing.retry-backoff-ms` |
| 总开关 | true | `app.processing.enabled` |

`concurrency` 同时是线程池大小与 `Semaphore` 许可数：空闲槽位为 0 时本轮不再领取任务，形成背压。

### 心跳与租约丢失

`ProcessingTaskService.heartbeat(task, stage)` 在阶段切换时兼做续租。续租影响 0 行说明租约已被别人接管，直接抛 `LeaseLostException`，上层**只记日志、不写任何状态**，避免过期执行覆盖新认领者的结果。

### 状态与终态

- 任务状态：`QUEUED → RUNNING → SUCCEEDED | FAILED`，可重试失败回到 `QUEUED` 并把 `available_at` 推到退避时间之后。
- `stage` 只在终态加后缀：成功写 `<STAGE>_DONE`，终态失败写 `<STAGE>_FAILED`；重试中的任务保留原阶段名，避免叠成 `PARSING_FAILED_FAILED`。
- 任何进入终态的语句都会清空 `lease_owner / lease_expires_at`，只有仍持有租约的 Worker 能更新（`WHERE lease_owner = ?`）。
- `ProcessingException.retryable=false` 或 `attempt_count >= max_attempts` → 终态 `FAILED`；否则退避重试。
- 任务类型：`PROCESS_DOCUMENT_VERSION`、`INDEX_CHUNK`、`DELETE_CHUNK_INDEX`、`DELETE_DOCUMENT_INDEX`；资源类型 `DOCUMENT_VERSION / CHUNK / DOCUMENT`。入队以「同一资源只有一个未完成任务」为幂等条件，文档删除与版本创建的优先级分别为 1 和 5。

### 检索以 MySQL 为权威（C3 的门禁）

`chunk_vector.index_status` 取值 `PENDING / INDEXED / FAILED / DELETED / DISABLED`，只有 `INDEXED` 才允许进入结果。Qdrant payload 里的 `indexStatus` 只用于展示与排障，**不作为门禁依据**。

`VectorService.search()` 的候选一律过 `RetrievalGate.filter()`，逐条批量回查 `chunk / document_version / document / chunk_vector`，拒绝原因：

| 原因 | 触发条件 |
|---|---|
| `CHUNK_MISSING` | 切片行已物理清理 |
| `VERSION_UNAVAILABLE` | 版本记录不存在，或状态为 `DELETED/CANCELLED` |
| `DOCUMENT_DELETED` | 文档 `deleted_at` 非空或状态 `DELETED` |
| `INDEX_NOT_READY` | 该 profile 下状态不是 `INDEXED`（含缺行） |
| `NOT_ACTIVE_VERSION` | 文档已设 `active_version_id` 且命中的不是它 |

历史 `/api/vector/add` 写入的片段没有 `chunkId`，不属于新模型，原样放行，避免把已有演示数据判成「没有结果」。

### 删除顺序

`ChunkIndexService.deleteChunksCompletely()`：先把 `chunk_vector` 全 profile 置为 `DELETED` 并删除向量点（门禁立刻生效），再删状态行与切片行。被 `citation` 引用的切片只失效索引、保留正文，保证历史回答的来源快照不断（ADR-008/ADR-012）。Qdrant 未确认删除时**不清理 MySQL 行**，改为返回 `cleanupScheduled` 并登记 `DELETE_CHUNK_INDEX / DELETE_DOCUMENT_INDEX` 任务重试。

### 向量写入范围

`embedding_profile.collection_name` 必须等于当前 VectorStore 配置的 collection，否则 `PROFILE_COLLECTION_UNSUPPORTED` 终态失败。多 collection 路由属于 ADR-007 的 PENDING 项，首版不实现，宁可失败也不静默写错向量空间。

### 版本状态推进

`UPLOADED → PROCESSING → COMPLETED | FAILED | CANCELLED`。只有全部切片 `INDEXED` 才置 `COMPLETED`；`document.active_version_id` 因此永远指向可检索版本（激活接口此前必然 409 的问题随之消除）。文档在版本处理前被删除 → 版本 `CANCELLED` + `DOCUMENT_DELETED`。`processing_config` 记录该批切片的参数快照，便于复现。

## 备选方案

- 引入 RabbitMQ/Kafka：ADR-009 已明确首版不做。
- 依赖 Qdrant payload filter 做删除门禁：payload 与 MySQL 无事务保证，且历史点没有新字段，无法作为权威。
- 删除时先删 Qdrant 再改 MySQL：Qdrant 不可用时删除接口直接失败，检索还会继续命中已删内容。现在的顺序保证「业务可用性由 MySQL 决定」。

## 决策理由

**分析补充：** 至少一次交付 + 幂等 handler 是跨存储无分布式事务下唯一现实的组合；把权威判定放在关系库、把向量库当可重建索引，故障域最清晰。

## 影响及约束

- 所有 handler 必须可重入（确定性主键、`INSERT IGNORE`、跳过已 `INDEXED`、`COALESCE(started_at, …)`）。
- 轮询带来最长一个 `poll-interval` 的延迟；无 broker 的死信队列，终态 `FAILED` 需人工查表排障。
- `concurrency` 是单进程线程数，不等于 ADR-013 的 5 个独立 Worker 进程目标；实际并发还受 embedding 模型侧限速约束。
- 检索门禁每次查询会增加若干次 `selectBatchIds`，当前规模可接受，批量大时需评估（见 PENDING）。
- `application.yml` 中 `app.processing.enabled=true` 意味着本地启动即会消费任务表；若要「只跑接口不跑处理」，把它设为 false。

## 相关决策

ADR-004、ADR-006、ADR-007、ADR-008、ADR-009、ADR-012、ADR-013、ADR-015。

## 实施后验证与后续版本

以下事项不阻塞 V1.0，已转为验证或实现待办，不再是需求未决项：

- 验证：租约 120 s / 退避 30 s / 最大 3 次按真实文件大小与模型延迟压测后标定；调整走配置与需求变更。
- 实现待办：RUNNING 协作式取消在阶段边界响应；`checkpoint` 当前未使用，后续用于大文件断点续跑。
- 后续：多 Worker 进程间的公平调度与优先级饥饿保护。
- 后续：MySQL ↔ Qdrant 定期对账（孤儿点、缺失点）与修复任务。
- 后续：`DISABLED`（停用但保留正文）的产品入口与批量启停；V1 无 UI 入口。
- 验证：检索门禁的批量查询性能与缓存策略（一致性分析 C3 的长期方案）。
- 已定：同一资源仅一条未完成任务；失败版本重试在该约束下重新入队，不新建并行任务。
