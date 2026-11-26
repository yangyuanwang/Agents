# 架构落地阶段与任务路线

本计划以 Accepted ADR（当前 ADR-001 至 ADR-014）为目标基线；Accepted 表示已确认，不表示实施完成。ADR-015/ADR-016 是实现过程中按推荐值落地的 **Proposed** 记录，需复核后才转 Accepted。未决事项必须按 ADR 标为 PENDING，不能由开发自行填补。当前代码实现状态见 [`../architecture/README.md`](../architecture/README.md)。

## 阶段 0：决策与架构基线（文档已完成）

- ADR-001 至 ADR-013 已正式整理为 Accepted，ADR-014（MySQL UUID 字符存储）为 Accepted；ADR-015/016 处于 Proposed。
- 一致性分析 C1-C5 已协调为实现约束或保留 PENDING，详见 [`../architecture/consistency-analysis.md`](../architecture/consistency-analysis.md)。
- 数据库文档仍是逻辑模型草案，不是最终 ER/DDL。

## 阶段 1：基础工程与认证授权

- 实现 Spring Security + JWT、User 和 TenantMember 认证/会话链路。
- 实现租户与 KB 授权上下文，所有业务 API 依据可信身份校验，拒绝信任请求 tenantId/userId。
- 落实统一 API envelope、traceId、错误体系、审计、限流和 Actuator 最小端点。
- 前置：Token 生命周期、系统管理员边界、KB role matrix 等 PENDING 安全细节；由负责人确认后实现。

## 阶段 2：MySQL 业务模型与知识库管理

- 在逻辑实体评审基础上确定 ER、字段、索引、主键、迁移工具和结构基准。
- 实现 Tenant/KB/KB member 元数据 API 与权限。
- 明确 KB 当前 active Embedding Profile 的解析和切换路由。
- 前置：系统级/知识库权限边界、ChunkVector 持久化形态等相关 PENDING。

## 阶段 3：文件、文档版本和任务

- 实现本地文件适配器及受控对象 key；文档 API/版本状态和 MySQL ProcessingTask。 ✅ 已实现（`LocalFileStorage`、`/api/files/upload`、documents/versions API、`processing_task`）。
- 实现 Worker 定时领取、lease/恢复、幂等及受控重试。 ✅ 已实现（`DocumentProcessingWorker` + 租约 SQL；参数为 ADR-016 待复核建议值）。
- 处理失败后的重试与人工重索引已可用（`POST /api/chunks/{id}/reindex`、任务重放幂等）；⚠️ 取消入口、超时抢占后的告警与人工补偿仍缺。
- 前置：SHA-256 复用、引用关系、物理清理时机前需关闭 ADR-005 PENDING。
- 区分 Document 资源状态、DocumentVersion 产物状态和 ProcessingTask 执行状态；✅ 代码已按三层落值，⚠️ 枚举转移需评审（ADR-015/016 为 Proposed）。

## 阶段 4：解析、切片和 Qdrant 索引

- ✅ 实现 PDF/DOCX/TXT/Markdown 解析（PDFBox 3.0.7 / POI 5.5.1 / 严格 UTF-8）、Chunk 文本持久化（MySQL `chunk`）和 `chunk_vector` 索引状态；Embedding Profile 记录目前只有指向 `knowledge_base` 的默认 SYSTEM profile。
- ⚠️ 按 Profile 写入独立 Collection：未实现，配置只支持一个 Collection，指向其他 Collection 的 profile 会被 `PROFILE_COLLECTION_UNSUPPORTED` 拒绝；新版验证后切 active、失败保留旧版本已实现。
- ✅ Document/Chunk 逻辑删除后检索立即过滤（`RetrievalGate`），再异步清理 Qdrant/文件并重试对账（`DELETE_CHUNK_INDEX`/`DELETE_DOCUMENT_INDEX` 任务）。
- ✅ 前端切片目录页接入 `chunk.list`/`chunk.delete`/`chunk.reindex`。
- 待办：解析与切片参数的压测复核（ADR-015）、租约/批量/并发取值复核（ADR-016）、ChunkVector 逻辑持久化形态与 Profile 迁移增量同步仍 PENDING。

### 阶段 4 真实链路运行验证（2026-11-26，非压测）

以下证据全部来自本机运行中的后端（8080）、真实 Qdrant 与 MySQL，未使用 `@MockBean`，只覆盖单文档单版本路径：

- 浏览器上传：`frontend` 文档管理页选择 2795 字节中文 Markdown，`POST /api/files/upload → 201`，页面回显 FileObject `f9e89ff3-07d9-45a0-86d8-2f7f00c9fccb`；MySQL `file_object.storage_key=f4/f4374f5e-a6fb-43e6-a2a1-a88757d87bda`、`storage_status=AVAILABLE`、`byte_size=2795`，`sha256` 与本地文件一致；磁盘副本存在，`data/files/.staging` 为空。
- 处理链路：新建文档 `e2f4ceb6-0343-4bfe-9978-6dbd4a673c70` → 建版本 `e09b6e04-66be-46f4-becc-d1822e1ca095`（`POST .../versions → 201`）→ 任务 `8d32b638-...`（`PROCESS_DOCUMENT_VERSION`）在 22:18:28.381~22:18:33.207 内 `SUCCEEDED`/`stage=INDEXING_DONE`/`attempt_count=1` → 版本 `COMPLETED` → `chunk 386ce72b-d3cf-3148-90f8-8c06e1a2ae00`（`token_count=271`，与 1085 字符 < 目标 1200 相符）→ `chunk_vector.index_status=INDEXED`（profile `9aea8333-29c6-41b8-8d53-edfbb907861d`）→ Qdrant 点存在，payload 含 13 个键（`chunkId`/`documentVersionId`/`embeddingProfileId`/`indexStatus` 等）。
- 活动版本切换：切片目录页版本列显示「当前」，网络日志 `PUT /api/documents/{id}/active-version → 200`，MySQL `document.active_version_id` 与 `document_version.activated_at=2026-11-26 22:21:16.999` 同步写入（历史上恒为 409 的缺陷在真实前端已不复现）。
- 检索：`POST /api/vector/search`（tenant `08357c29-e97f-11f1-bc17-7a8bab0699b9`，query「泵体振动合格标准」）返回 5 条，该切片排名第 2、score 0.586759，`metadata.chunkId` 与 MySQL 主键一致。
- 删除门禁：切片页删除该切片后，MySQL `chunk`/`chunk_vector` 均 0 行（未被 `citation` 引用走物理删除），Qdrant 点 REST 读取返回 404、集合点数 9→8，再次检索不再出现该 ID；未登记 `DELETE_CHUNK_INDEX` 说明删除已同步确认（`cleanupScheduled=false`）。
- 文档删除：`DELETE /api/documents/{id} →` 列表即时只剩其他文档，`document.status=DELETED`、`deleted_at=22:24:24.149`，任务 `6207056b-...`（`DELETE_DOCUMENT_INDEX`）3.5 秒内 `SUCCEEDED`。
- 重试证据（用户既有 PDF，版本 `4fd9e095-...`）：任务 `2d1abf27-...` 最终 `SUCCEEDED` 且 `attempt_count=2 / max_attempts=3`，证明首次失败后租约到期重放成功；但 `checkpoint` 为空、成功态不保留首错原因，排障只能靠日志——属可观测性缺口，待 ADR-016 复核时一并决定。
- 未验证/残留：`FileObject` 仍为 `AVAILABLE` 且磁盘副本保留（文档删除不触发物理清理，对账逻辑本就未实现）；`document_version` 在文档删除后仍为 `COMPLETED`、`retired_at` 为空；DOCX/PDF 表格顺序、并发 Worker 抢占、Qdrant 不可用时的重试与真实多 Collection 路由均未验证。


## 阶段 5：Chat/RAG、Citation 与 SSE

- 会话和消息持久化，访问时重验 tenant/user/KB 权限。
- 实现 query embedding、profile 路由、强制 metadata filter、删除状态门禁、Prompt 与 ChatModel。
- 实现已确认事件名 `message_start`、`delta`、`citation`、`done`、`error`，缓冲并批量落库。
- 前置：SSE 断线恢复/事件去重、Chat 与 Citation 保留策略、具体模型供应商等 PENDING。

## 阶段 6：生命周期、配额与治理

- 文档删除异步清理、消息/引用和审计按各自保留策略清理。
- 实现租户资源配额和超限处理；相关默认值 PENDING。
- 增加清理失败重试、周期对账、审计与安全操作追踪。

## 阶段 7：部署与备份恢复

- Compose DEV/TEST/PROD 部署隔离；Actuator + Micrometer。
- 联合备份 MySQL、原始文件和各 Profile Qdrant Collection；进行定期恢复演练与一致性检查。
- 前置：MySQL 版本、秘密管理、RPO/RTO 与备份保留 PENDING。

## 阶段 8：容量压测和验收

- 验证 100 租户、1000 用户、20 Chat、5 Worker 和普通 API P95 500ms 规划目标。
- 分开测 API、租户公平性、Worker、Embedding provider、LLM Chat 并发；避免批量 embedding 挤占 Chat 资源。
- 定义负载数据、API 范围、统计窗口、模型供应商限额及 SSE 首 token/完成延迟口径后再验收。目标当前未压测验证。

## 依赖关系与约束

认证/租户权限先于任何真实多租户业务；数据库迁移前先完成逻辑模型和 PENDING 取舍；文件/任务为解析和切片前置；Chunk/Profile 映射和增量机制先于安全迁移；有检索索引及权限门禁后再完成 Chat/RAG；数据生命周期和联合备份需覆盖新增存储。不得在本阶段执行数据库设计、建表或迁移。
