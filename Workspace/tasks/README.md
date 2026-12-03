# 架构落地阶段与任务路线

**V1.0 需求与验收以 [`../requirements/V1.0-final-baseline.md`](../requirements/V1.0-final-baseline.md) 为准（2026-12-03 定稿）。** 本文保留阶段划分，旧 PENDING/Proposed 描述为历史。

本计划以 Accepted ADR（ADR-001 至 ADR-017）为目标基线；Accepted 表示已确认，不表示实施完成。ADR-015/016 已于 2026-12-03 定稿为 Accepted，参数作为初始实施基线。当前代码实现状态见 [`../architecture/README.md`](../architecture/README.md)。

## 阶段 0：决策与架构基线（文档已完成）

- ADR-001 至 ADR-017 均为 Accepted；ADR-015/016 于 2026-12-03 定稿。
- 一致性分析 C1-C5 的实现选择已由 V1.0 定稿，剩余为技术验证，详见 [`../architecture/consistency-analysis.md`](../architecture/consistency-analysis.md)。
- 数据库 V1–V9 已建立；V10+ 为设计草案，不是已执行 DDL。

## 阶段 1：基础工程与认证授权（✅ 核心已实现，2026-11-29）

- ✅ Spring Security + JWT（HS256，access 15 分钟 / refresh opaque 30 天轮换 + 重用撤销整族 + HttpOnly Cookie）；`/api/auth/*` 五接口（NEW-AUTH-1..5）；Argon2id；连续失败锁定；登录内存滑窗限流（非生产级）。
- ✅ 租户与 KB 授权上下文：全部业务 API 从 JWT Principal 解析身份（`AccessControlService` 每请求实时校验），请求参数中的 tenantId/userId 已删除；KB 成员授权（NEW-KB-1）落地；OWNER/ADMIN/MEMBER 与 KB_ADMIN/EDITOR/VIEWER 两层取交集（DR-06/07 产品决策）。
- ✅ 租户/成员/SYSTEM_ADMIN 管理面（NEW-TEN-1..3、`/api/admin/users`）：slug 唯一、一次性邀请令牌、最后 OWNER 保护、单事务 OWNER 转让、一次性初始密码、部署引导（`BOOTSTRAP_ADMIN_*`）。
- ✅ ADR-010 envelope `{code,message,data,traceId}`（新增接口）+ TraceIdFilter + ErrorCode/BusinessException；旧接口响应格式不变。
- ⚠️ 未完成：审计查询与完整动作字典（部分管理动作已写 audit_log）、生产级 IP 限流、Actuator 生产暴露收紧、refresh 令牌清理任务。
- 前置已按 DR-01~07 关闭；实现证据见 [`../requirements/README.md`](../requirements/README.md) 验证边界。

## 阶段 2：MySQL 业务模型与知识库管理

- 在逻辑实体评审基础上确定 ER、字段、索引、主键、迁移工具和结构基准。
- 实现 Tenant/KB/KB member 元数据 API 与权限。
- 明确 KB 当前 active Embedding Profile 的解析和切换路由。
- 前置：系统级/知识库权限边界、ChunkVector 持久化形态等相关 PENDING。

## 阶段 3：文件、文档版本和任务

- 实现本地文件适配器及受控对象 key；文档 API/版本状态和 MySQL ProcessingTask。 ✅ 已实现（`LocalFileStorage`、`/api/files/upload`、documents/versions API、`processing_task`）。
- 实现 Worker 定时领取、lease/恢复、幂等及受控重试。 ✅ 已实现（`DocumentProcessingWorker` + 租约 SQL；参数为 ADR-016 定稿初始值）。
- 处理失败后的重试与人工重索引已可用（`POST /api/chunks/{id}/reindex`、任务重放幂等）；⚠️ 取消入口、超时抢占后的告警与人工补偿仍缺。
- 前置：SHA-256 复用、引用关系、物理清理时机前需关闭 ADR-005 PENDING。
- 区分 Document 资源状态、DocumentVersion 产物状态和 ProcessingTask 执行状态；✅ 代码已按三层落值，状态枚举已由 V1.0 定稿，⚠️ 仅 RUNNING 协作式取消待实现。

## 阶段 4：解析、切片和 Qdrant 索引

- ✅ 实现 PDF/DOCX/TXT/Markdown 解析（PDFBox 3.0.7 / POI 5.5.1 / 严格 UTF-8）、Chunk 文本持久化（MySQL `chunk`）和 `chunk_vector` 索引状态；Embedding Profile 记录目前只有指向 `knowledge_base` 的默认 SYSTEM profile。
- ⚠️ 按 Profile 写入独立 Collection：未实现，配置只支持一个 Collection，指向其他 Collection 的 profile 会被 `PROFILE_COLLECTION_UNSUPPORTED` 拒绝；新版验证后切 active、失败保留旧版本已实现。
- ✅ Document/Chunk 逻辑删除后检索立即过滤（`RetrievalGate`），再异步清理 Qdrant/文件并重试对账（`DELETE_CHUNK_INDEX`/`DELETE_DOCUMENT_INDEX` 任务）。
- ✅ 前端切片目录页接入 `chunk.list`/`chunk.delete`/`chunk.reindex`。
- ✅ DR-12 门禁收紧（2026-11-29）：`RetrievalGate` 只放行活动版本，`active_version_id IS NULL` 的文档返回零结果（`NOT_ACTIVE_VERSION`）；`chunkId==null` 的旧手工片段仍透传（不属于新模型）。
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

## 后续治理与发布前事项（不阻塞其他业务模块开发）

阶段 4 的单文档真实上传→处理→索引→检索→删除链路已完成运行验证。以下工作保留到后续治理/发布准备阶段；继续开发其他业务模块时，不应将其描述为已完成，也不得把本地开发身份当作认证授权。

### 后续阶段处理

- [ ] **认证与租户/知识库授权**：按 ADR-001～003 落实 Spring Security + JWT、可信身份上下文和 KB 角色校验。实施前由负责人确认 Token 生命周期、系统管理员边界及 KB role matrix；当前客户端传入的 `tenantId`、`knowledgeBaseId` 不是授权边界。
- [ ] **验证 ADR-015 参数**：使用代表性中文工业文档评估 PDF/DOCX 顺序、切片质量与检索效果；参数已定稿为初始基线，验证结果用于调优而非重新确认需求。
- [ ] **验证 ADR-016 参数**：对并发领取、租约过期、Worker 崩溃、Qdrant 不可用、重试退避及删除竞争进行故障/压力验证；参数已定稿，验证结果用于调优。
- [ ] **确认未激活版本检索规则**：当 `active_version_id IS NULL` 时当前门禁允许已索引版本参与检索；是否要求仅检索活动版本仍为 PENDING，需产品/负责人确认，不由实现自行定规则。
- [ ] **处理任务失败可观测性**：评估将首轮失败原因/error_code 持久化到 `processing_task.checkpoint` 或专用字段的方案；当前某次重试成功记录未保留首错原因，排障依赖应用日志。确定字段前不得直接修改数据库结构。
- [ ] **生命周期和一致性补齐**：明确文档逻辑删除后 `DocumentVersion` 状态/`retired_at`、FileObject 引用清理、失败补偿与 MySQL/Qdrant 周期对账策略；当前验证只证明该次任务路径，不代表完整清理治理已完成。
- [ ] **补充故障与并发验收**：DOCX/PDF 表格顺序、并发 Worker 抢占、Qdrant 不可用后的恢复及多 Collection 路由尚未验证。多 Collection 当前明确不支持，其他 Collection 的 profile 会被拒绝。

### 发布前必须完成（继续本地开发时不阻塞）

- [ ] **保护本地上传数据**：将运行期文件目录 `spring-ai-qdrant-rag/data/` 纳入 Git 忽略规则，检查 Git 暂存区和提交内容，确保包含个人信息的本地上传文件不会提交。若目录中存在需保留的唯一用户数据，先确认备份后再调整清理策略；不得在开发期间擅自删除。
- [ ] **治理 Qdrant 凭据**：检查 `application.yml` 中的 `QDRANT_API_KEY` 默认值是否为真实凭据、是否进入 Git 历史；如已泄露/提交，发布前轮换，并改由受控环境配置注入。不要在没有替代本机配置前简单移除默认值导致开发服务无法启动。
- [ ] **部署与恢复验收**：在发布前确认秘密管理、备份保留、MySQL/文件存储/Qdrant 联合备份及恢复演练，按 ADR-011 和阶段 7 完成。
- [ ] **容量与性能验收**：按 ADR-013 定义负载和统计口径，验证 API、Worker、Embedding/LLM 并发及目标 SLO；当前单文档运行验证不是容量验收。


## 阶段 5：Chat/RAG、Citation 与 SSE（✅ 已实现核心范围，PENDING 未关闭）

- ✅ 会话创建/列表/详情与 USER/ASSISTANT 消息持久化；访问时按开发期 tenant/user 重验 `tenant_member.status=ACTIVE` 和 KB 归属。⚠️ 未接入正式认证，tenantId/userId 仍是客户端输入，不构成生产级授权。
- ✅ 复用 `VectorService.searchKnowledgeBase`：当前 KB 有效 embedding profile、Qdrant tenant/KB/profile filter、`RetrievalGate` MySQL 门禁，并额外核对 chunk/version/document 归属、删除状态和活动版本。
- ✅ Prompt 只使用本次真实检索且进入上下文的资料；`citation` 仅来自这些资料，数据库落 document/version/chunk 与标题/摘录/定位快照，不生成虚构引用。citation 表没有 score 列，分数只在 SSE 事件返回。
- ✅ 已确认事件名 `message_start`、`delta`、`citation`、`done`、`error`；回答完整结束后助手消息 + citations 同事务落库再发 `done`，失败/断连不写 COMPLETED 助手消息。
- ✅ `POST /api/conversations`、`GET /api/conversations`、`GET /api/conversations/{id}`、`POST /api/chat/stream` 已接入前端生成模式；侧栏历史仍为 localStorage。
- ⚠️ 未实现：会话删除接口、SSE 断线恢复/续传/事件去重/显式取消、部分答案/STREAMING 持久化、多轮历史上下文、模型供应商选择、Chat/Citation 保留策略。ADR-008 这些 PENDING 不由实现自行补规则。

### 阶段 5 真实链路验证（2026-11-26，非压测）

以下证据来自本机真实 MySQL、Qdrant 与 Ollama `qwen2.5:0.5b`，未用 Mock/内存集合替代回答或检索：

- 自动化：`ChatRagIntegrationTest` 1/1 通过；全量 34 项测试通过。测试 fixture 使用独立 UUID 租户/用户/KB/文档/版本/切片，写入真实 Qdrant 点；覆盖 SSE 顺序、数据库消息与 citation 一致性、跨租户/跨 KB/无成员 403/404，以及 `DISABLED` 索引、文档删除、版本删除、非活动版本门禁；`@AfterEach` 按依赖顺序只清理自身数据。
- 正常生成：`POST /api/chat/stream` 返回 `message_start`、5 条 `citation`、526 个 `delta`、`done(COMPLETED)`；数据库 USER 问题、ASSISTANT 回答、model_name 和 5 条 citation 的 document/version/chunk/rank 与事件一致；详情接口返回同一批消息与引用。
- 模型不可用：将配置模型改为不存在的名称后，真实 Ollama 返回 404，SSE 以 `error(code=MODEL_FAILED)` 结束，MySQL 只有 USER 消息，没有伪造 ASSISTANT/COMPLETED。
- Qdrant 不可用：使用错误 Qdrant API key 时，真实返回 403/PERMISSION_DENIED，SSE 以 `error(code=RETRIEVAL_FAILED)` 结束，未写助手消息。
- 客户端断连：生成中中断请求后，数据库只留 USER 消息；修复异常处理器后不再出现 `No converter ... text/event-stream` 或 ERROR 日志，也没有 COMPLETED 助手消息。
- 前端联调（浏览器）：生成模式加载真实 KB，`POST /api/conversations` 201、`POST /api/chat/stream` 200，USER 消息落库；手动停止后页面显示“生成已中断”，无 ASSISTANT/citation。该次运行使用的是 `application.yml` 默认 `OLLAMA_CHAT_MODEL=llama3.2`，本机未安装该模型且 Ollama 请求未返回，故未观察到 `done`；成功 SSE 用例使用 `OLLAMA_CHAT_MODEL=qwen2.5:0.5b` 完成。模型选择仍 PENDING，不能把默认值当作已验证能力。
- 清理：运行期测试会话、消息、citation 已删除；验证终态 `chat_session`/`chat_message`/`citation` 无测试残留，未修改既有用户数据或向量。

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

认证/租户权限仍先于任何真实多租户上线；数据库迁移前先完成逻辑模型和 PENDING 取舍；文件/任务为解析和切片前置；Chunk/Profile 映射和增量机制先于安全迁移。Chat/RAG 已在开发期身份 + 现有检索门禁上实现，正式认证接入后必须把 tenantId/userId 入参替换为可信 Principal 并重验会话访问；数据生命周期和联合备份需覆盖新增存储。不得在本阶段执行数据库设计、建表或迁移。
