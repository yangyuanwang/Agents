# 系统架构基线与实现状态

功能视角的当前设计说明见 [`current-capabilities.md`](current-capabilities.md)，按当前源码描述已实现能力及其边界。

本文分开记录 **Accepted 目标架构** 和 **当前代码实现**。Accepted 决策索引见 [`../decisions/README.md`](../decisions/README.md)；一致性冲突/PENDING 详见 [`consistency-analysis.md`](consistency-analysis.md)。**V1.0 范围、状态名、权限、参数和验收以 [`../requirements/V1.0-final-baseline.md`](../requirements/V1.0-final-baseline.md) 为准**；ADR-015/016 的实施参数已被该定稿采纳。架构决策已确认不等于功能已交付；本文“已实现”只描述代码现状。

## 1. 技术栈与模块

前端配置见 `frontend/package.json`：Vue 3.5、TypeScript 5.7、Vite 6、Vue Router 4、Pinia 2、Element Plus 2、Axios 1。后端 `pom.xml`：Java 17、Spring Boot 3.5.7、Spring AI BOM 1.1.0、Maven，Spring AI 官方 Qdrant VectorStore starter，MyBatis-Plus 3.5.18 + Flyway + MySQL Connector/J，文档解析依赖 PDFBox 3.0.7 与 POI（poi-ooxml）5.5.1。本机 MySQL 的 `rag` schema 已由 Flyway 迁移建立业务表（knowledge_base、file_object、document、document_version、chunk、chunk_vector、embedding_profile、processing_task 等），结构基准见 `../database/`。

- `frontend/src/views/`：Dashboard、Chat、Knowledge、Document/Chunks、Evaluation、Users、Tenants 页面。
- `frontend/src/api/`：功能 API 与 SSE reader；`registry.ts` 用于页面状态提示，不覆盖所有 API 函数。
- `frontend/src/stores/`：Pinia app/chat/system/tenant 状态；侧栏会话和 tenantId 有 localStorage 本地状态，生成模式会话用 `serverId` 关联服务端记录。
- `spring-ai-qdrant-rag/.../controller/`：`VectorController`（add/search）、`KnowledgeBaseController`、`FileController`、`DocumentController`、`ChunkController`（切片目录/删除/重索引）、`ConversationController`（创建/列表/详情）、`ChatController`（SSE 生成）。
- `.../service/`：`VectorService` + `RetrievalGate`（以 MySQL 为准的检索门禁）、`DocumentService`、`ChunkService`、`ConversationService`（会话访问校验与消息/引用持久化）、`ChatService`（RAG Prompt、ChatModel 流与 SSE），以及 `service/parsing`、`service/chunking`、`service/processing`（解析、切片规划、任务租约与 Worker）。
- `.../dto/`、`.../common/ApiExceptionHandler.java`：请求/响应 DTO、校验和当前异常响应。
- `src/main/resources/application.yml`：模型 provider、Qdrant、MySQL、Actuator 与 `app.file.*`、`app.processing.*` 配置。

## 2. 当前实现图

```mermaid
flowchart LR
 U[浏览器] --> V[Vue 页面 / Router]
 V --> P[Pinia]
 V --> A[Axios API]
 V --> S[fetch + ReadableStream SSE reader]
 A -->|Vite dev proxy| B[Spring Boot :8080]
 S -->|POST chat/stream| B
 B --> C[Vector / KnowledgeBase / File / Document / Chunk / Conversation / Chat Controller]
 C --> D[VectorService / DocumentService / ChunkService / ConversationService / ChatService]
 D --> L[ChatModel stream]
 D --> E[Spring AI VectorStore / EmbeddingModel]
 E --> Q[(Qdrant 固定 knowledge_base Collection)]
 D --> G[MyBatis-Plus Mapper]
 G --> M[(MySQL rag schema)]
 D --> RW[RetrievalGate: 以 chunk_vector.index_status 为准]
 RW --> E
 B --> W[DocumentProcessingWorker @Scheduled]
 W --> T[processing_task 租约/重试] --> M
 W --> PA[PDFBox / POI / UTF-8 解析] --> CH[ChunkPlanningService] --> IX[ChunkIndexService] --> E
 IX --> M
 B --> H[Actuator health / info]
```

处理链路的业务表访问已通过 MyBatis-Plus Mapper 落地；Chat 会话、消息和 citation 也已写入 MySQL。**V1.0 P0（2026-11-29）已实现认证与授权**：Spring Security + JWT（HS256，access 15 分钟 / refresh 30 天轮换 + 重用撤销）、`/api/auth/*` 五接口、租户/成员管理（`/api/admin/tenants`、`/api/tenants/{id}/members`、owner-transfer、switch）、SYSTEM_ADMIN 用户管理（`/api/admin/users` + 部署引导）与 KB 成员授权（NEW-KB-1）；全部业务接口从 JWT Principal 解析身份并经 `AccessControlService` 实时校验租户/KB 授权，请求参数中的 tenantId/userId 已删除。新增接口采用 ADR-010 envelope `{code,message,data,traceId}` + TraceIdFilter + `ErrorCode`/`BusinessException`。SSE 断线恢复/去重/取消、部分答案持久化、多轮上下文、评估与 Dashboard 统计仍未实现。

开发代理默认 `http://localhost:8080`（`frontend/vite.config.ts`）。Qdrant Compose 映射 HTTP 6333、gRPC 6334，并持久化到命名卷。生产部署拓扑按 ADR-011 目标规划，尚未实现。

## 3. 当前 API 和页面对接状态

| 页面/模块 | 当前后端能力 | 状态 |
|---|---|---|
| 登录/认证 | `/api/auth/login|refresh|logout|me|change-password` | 已实现（AUTH-01）：Argon2id、失败锁定、refresh 轮换/重用检测、改密撤销全部设备、HttpOnly refresh Cookie；SYSTEM_ADMIN 由 `BOOTSTRAP_ADMIN_*` 环境变量引导，关闭公开注册。 |
| 用户管理 | `/api/admin/users`（SYSTEM_ADMIN） | 已实现：创建/重置一次性初始密码、启停、软删除（OWNER 转让前置检查）。 |
| 租户/成员管理 | `/api/admin/tenants`、`/api/tenants`、`/api/tenants/{id}/members`、`/invitations/{token}/accept`、`/owner-transfer`、`/switch` | 已实现（TEN-01/NEW-TEN-1..3）：slug 唯一、一次性邀请令牌 7 日、最后 OWNER 保护、单事务 OWNER 转让、活动租户换发 token。 |
| KB 成员授权 | `/api/knowledge-bases/{id}/members` | 已实现（NEW-KB-1）：KB_ADMIN/EDITOR/VIEWER，授权每请求实时生效。 |
| Dashboard/顶栏 | `GET /actuator/health`、`GET /actuator/info` | 当前已配置暴露并由前端调用；`health.show-details: always`，生产访问策略须落实 ADR-010。统计聚合未实现。 |
| Document 手工向量写入 | `POST /api/vector/add` | 仅租户 OWNER/ADMIN；tenantId 从 Principal 注入；写入的点没有 chunk 关联，检索门禁按透传处理。 |
| Chunks、Chat 引用检索、Evaluation、仅检索对话 | `POST /api/vector/search` | topK 相似度检索，按 Principal 租户做 metadata filter，再经 `RetrievalGate` 过滤（DR-12：仅活动版本）。 |
| Chat / 会话 | `POST /api/conversations`、`GET /api/conversations`、`GET /api/conversations/{id}`、`POST /api/chat/stream` | 已实现真实 RAG 检索 + ChatModel 流式回答、SSE 五类事件、消息/citation 持久化；会话归属 Principal 用户，KB 授权 VIEWER+。仍无会话删除、断线恢复/去重/部分答案持久化。 |
| 切片目录与管理 | `GET /api/documents/{id}/chunks`、`DELETE /api/chunks/{id}`、`POST /api/chunks/{id}/reindex` | 已实现（KB VIEWER+/EDITOR+ 授权）：MySQL `chunk` 分页 + `chunk_vector` 索引状态；删除先停索引再删点，被 citation 引用的保留正文。 |
| 知识库 / 文件 / 文档 / 版本 | `KnowledgeBaseController`、`FileController`、`DocumentController` | 元数据 CRUD、上传去重、版本与活动版本切换已实现；授权按 ADR-001~003 + DR-07 落地（读 VIEWER+、写 EDITOR+、KB 配置 KB_ADMIN+）。 |
| 文档处理流水线 | `processing_task` + `DocumentProcessingWorker` | 解析→切片→embedding→索引→版本 COMPLETED 已实现；ADR-015/016 参数已被 V1.0 定稿采纳。取消接口已存在，但 RUNNING 协作式取消与 `CANCELLED` 终态仍待补齐。 |
| 评估 | 前端契约或页面 | 后端无对应业务 Controller，未实现。 |

当前 add 请求 `{id,content,category}`（tenantId 由服务端注入），成功 201 `{id,status}`；search 请求 `{query,topK}`，topK 1..100，响应 `[{id,content,score,metadata}]`。所有业务接口要求 Bearer JWT，授权经 `AccessControlService` 实时校验。错误体：旧接口校验失败为 `{timestamp,error}`，其他异常为 `{timestamp,error,message}`；新增接口（auth/tenants/admin/kb-members）为 ADR-010 envelope `{code,message,data,traceId}` + 错误 `{timestamp,code,message,traceId}`，由 `TraceIdFilter`/`ErrorCode`/`BusinessException` 支撑。审计落库与生产级限流仍未实现。

## 4. 安全/授权边界（ADR-001/002/003/010；P0 已实现，细节仍 PENDING）

Accepted 目标：全局 User、多租户 TenantMember；Spring Security + JWT；TenantMember 角色 OWNER/ADMIN/MEMBER；OWNER/ADMIN 拥有租户内 KB 管理权限，MEMBER 需 KnowledgeBaseMember 明确授权。所有受保护资源通过可信身份和数据库权限服务端校验，客户端 tenantId/userId 不能作为授权依据。

当前实现：`SecurityConfig`（无状态、Bearer filter、匿名仅放行 login/refresh/logout 与 /actuator/health）+ `JwtAuthenticationFilter`（每请求核对 user 状态，禁用即刻拒绝）+ `AccessControlService`（requireTenantRole / requireKnowledgeBaseAccess / requireDocumentAccess，OWNER/ADMIN 直通、MEMBER 显式 KB 授权、角色每请求查库）。请求链已按目标落地：JWT Principal → TenantMember ACTIVE → KB 归属与 KB 角色 → 业务调用；Qdrant Payload Filter 由服务端用可信租户构造。KB 角色矩阵按 DR-07 与 V1.0 定稿实现（KB_ADMIN/EDITOR/VIEWER 与租户角色取交集；KB_ADMIN 不得授予 KB_ADMIN）；审计查询、生产级 IP 限流（当前仅登录内存滑窗）与 Actuator 生产暴露收紧仍未完成。

## 5. Accepted RAG/文档/向量架构边界

- ADR-004：同一 Embedding Profile 的 Collection 由多个租户/KB 共享；服务端强制 Payload Filter；不同 Profile 向量空间不混用，Collection 按 Profile 管理。
- ADR-005：首版本地文件系统，通过接口预留 MinIO/S3；租户内 SHA-256 去重；Document 逻辑删除并异步物理清理；支持 PDF/DOCX/TXT/Markdown，业务 API 不暴露物理路径。
- ADR-006：MySQL 保存完整 Chunk 文本；Chunk 与 Qdrant Point ID 相同（建议 UUID）；Chunk 归属 DocumentVersion；新版本完成校验后切换。
- ADR-007：新模型使用新 Collection；全量迁移和评估通过后按 KB 整体切换 Profile，旧 Collection 暂留回滚；固定集评估 Recall@K/MRR/命中率/延迟。
- ADR-009：MySQL task table + Spring Boot Worker 定时扫描领取，lease/锁定、幂等、可恢复，不急于引入 Broker。
- ADR-012：文档逻辑删除后立即停止检索，后台异步清理并重试。

### C1/C5 实现协调约束（非新增业务决策）

Chunk 是稳定文本身份。依 ADR-006，Chunk UUID 可在不同 Profile 的独立 Collection 中作为相同 point ID；不同 Profile 不可混入同 Collection。系统必须能记录/推导每个 Chunk 对每个 Profile 的索引状态及清理目标。ChunkVector/ChunkIndex 已按独立持久实体定稿：`chunk_vector(chunk_id, embedding_profile_id, index_status, last_indexed_at, last_error_code)` 复合主键，并以 `UUID.nameUUIDFromBytes(documentVersionId + "#" + chunkIndex)` 派生 point ID。多 Profile 并存的清理/迁移路径仍未跑通，属于实现待办而非需求未决。

ADR-007 是按知识库整体切换 Profile，因此检索路由必须解析每个 KB 当前生效 Profile，而非假设全系统只有一个 active profile。字段、迁移状态机与切换规则已由 `design/model-profile-migration.md` 和 V1.0 定稿给出；当前代码仍只支持配置 Collection，多 Collection 路由待实现。检索不得在未经校准的情况下混排不同 Profile 的相似度分数。

### C2 状态职责约束（状态枚举 PENDING）

- **Document：** 业务资源生命周期和可访问性（含逻辑删除）；不承担每个处理步骤状态。
- **DocumentVersion：** 特定内容版本及其解析/切片/索引产物是否可用、是否为 active version。
- **ProcessingTask：** 一次执行的阶段、领取/租约、attempt、成功/失败/取消、checkpoint 和错误。

ADR-009 列出的阶段名是处理流水线阶段基线；不应全部塞进同一个 Document.status。具体状态字段、枚举、合法转移、超时/取消规则已由 [`../requirements/V1.0-final-baseline.md`](../requirements/V1.0-final-baseline.md) 第 5 节定稿。当前代码的分层是：Document 只承载 `ACTIVE/DELETED` 与 `activeVersionId`，DocumentVersion 承载 `UPLOADED/PROCESSING/COMPLETED/FAILED/CANCELLED` 加 `errorCode/errorMessage`，ProcessingTask 承载 `QUEUED/RUNNING/SUCCEEDED/FAILED/CANCELLED` 加 stage/lease/attempt。新版本失败时保留旧有效版本继续检索为已确认约束。

### C3 逻辑删除的立即检索门禁

Document 逻辑删除生效后，新的检索响应必须立即排除该 Document 的 Chunk，不得等待 Qdrant 异步物理删除。MySQL 与 Qdrant 没有共同事务；实现必须以权威业务删除/active-version 状态进行服务端检索门禁，并以幂等重试清理 Qdrant。使用 MySQL 后过滤、权威 active 集合或其他等效方法属于实现选择；ADR 已确认的语义不能被异步清理窗口削弱。历史 Citation 展示/删除保留细则 PENDING。

当前实现采用「检索后过滤」：`RetrievalGate` 用点 ID 批查 `chunk`/`chunk_vector`/`document_version`/`document`，丢弃 `INDEX_NOT_READY`、`CHUNK_MISSING`、`VERSION_UNAVAILABLE`、`NOT_ACTIVE_VERSION`、`DOCUMENT_DELETED`。逐条判定顺序是：没有 `chunkId` 的旧手工点直接透传；`chunk` 行不存在 → `CHUNK_MISSING`；`document_version` 行不存在或状态为 `DELETED/CANCELLED` → `VERSION_UNAVAILABLE`；文档不存在、`deleted_at` 非空或 `status=DELETED` → `DOCUMENT_DELETED`；`chunk_vector.index_status` 不是 `INDEXED`（含缺行）→ `INDEX_NOT_READY`；**命中版本不等于文档 `active_version_id`（含从未激活的文档，`active_version_id IS NULL`）→ `NOT_ACTIVE_VERSION`（DR-12，APPROVED_PRODUCT_DECISION，2026-11-29 实现收紧，此前从未激活的文档会放行其已索引版本）**。删除切片时先置 `DELETED` 再删点，点删除未确认则登记 `DELETE_CHUNK_INDEX` 重试。检索的租户范围由 JWT Principal 构造 Qdrant filter，门禁与授权在每请求实时校验。

## 6. 目标 RAG 流程与当前实现边界

```mermaid
flowchart TD
 U[Vue 上传] --> AUTH[Spring Security JWT 认证]
 AUTH --> TEN[校验 TenantMember / KB 权限]
 TEN --> META[MySQL Document / DocumentVersion]
 U --> FILE[本地 File Storage Adapter]
 META --> TASK[MySQL ProcessingTask]
 TASK --> WORKER[Spring Boot Worker: lease / retry]
 WORKER --> PARSE[解析]
 PARSE --> CHUNK[DocumentVersion + Chunk 文本]
 CHUNK --> EMB[Embedding Profile / EmbeddingModel]
 EMB --> Q[(Profile Collection: Qdrant Point + Payload)]
 U --> ASK[Chat 请求]
 ASK --> AUTH
 TEN --> SESSION[MySQL ChatSession / ChatMessage]
 SESSION --> RET[Vector search + 强制 tenant/kb/profile filter]
 RET --> GATE[Document/Version 可用性门禁]
 GATE --> CITE[Citation]
 CITE --> PROMPT[Prompt]
 PROMPT --> LLM[ChatModel]
 LLM --> SSE[message_start / delta / citation / done / error]
 SSE --> SAVE[缓冲批量持久化 ChatMessage]
 META --> DELETE[逻辑删除后立即关闭检索门禁]
 DELETE --> CLEAN[异步清理 File/Qdrant + 重试/对账]
```

已实现子链路：知识库/文件/文档/版本元数据 API，以及「`processing_task` → Worker 租约领取 → PDFBox/POI/UTF-8 解析 → `ChunkPlanningService` 切片 → `ChunkIndexService` 写 Qdrant + `chunk_vector` → 版本置 COMPLETED」，检索侧由 `RetrievalGate` 做 MySQL 权威门禁。Chat 侧已实现「会话访问校验 → 用户消息落库 → 当前 KB 有效 Profile → Qdrant tenant/KB/profile filter → RetrievalGate + 文档/版本归属复核 → Prompt → ChatModel.stream → 助手消息与 citation 同事务落库 → done」，事件名固定为五类，失败或断连不写 COMPLETED 助手消息。JWT、TenantMember/KB 授权与用户/租户管理已实现（见第 2、4 节）。按 Profile 的多 Collection 路由与迁移、SSE 断线恢复/去重/取消、部分答案持久化、多轮上下文、评估、Dashboard、配额与审计查询仍未实现。

## 7. SSE 实现

`POST /api/chat/stream` 已按 ADR-008 的事件名实现 `message_start`、`delta`、`citation`、`done`、`error`，`data` 为 camelCase JSON；前端 `src/utils/sse.ts` 用 POST fetch/readable stream 解析。服务端在生成期间缓冲回答，完整结束后同一事务写入助手消息和 citations，成功后才发 `done`；检索/模型/落库失败发 `error`，客户端断开则停止并清理订阅，不写 COMPLETED 助手消息。`citation` 的 `score` 只在事件中返回，数据库 citation 表没有该列。SSE 超时 300 秒。断线恢复/续传、事件去重、显式取消、部分答案/STREAMING 状态、Chat/Citation 30 天保留规则已在 V1.0 定稿和 `design/chat-lifecycle-and-sse.md` 中确定，但尚未实现。详见 `../integration/frontend-backend-contract.md` 第 7 节。

## 8. 关联文档

- Accepted 决策和各 ADR PENDING：[`../decisions/README.md`](../decisions/README.md)。
- ER/逻辑字段草案（非最终数据库结构）：[`../database/README.md`](../database/README.md)。
- 功能状态与待确认需求：[`../requirements/README.md`](../requirements/README.md)。
- 13 项决策冲突分析：[`consistency-analysis.md`](consistency-analysis.md)。
