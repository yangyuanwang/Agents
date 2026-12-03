# 需求状态与架构基线

**V1.0 需求唯一权威：[`V1.0-final-baseline.md`](V1.0-final-baseline.md)（2026-12-03 定稿）。** 本文与 `V1.0-baseline.md`、`V1.0-interface-and-trace.md`、`V1.0-implementation-roadmap.md`、`decision-register.md` 中与定稿冲突的 PENDING、建议值、旧编号和状态名均已失效，仅保留追溯价值。

阅读顺序：先读 [`V1.0-final-baseline.md`](V1.0-final-baseline.md)，再读本文的 AS-IS 实现事实和 [`../architecture/README.md`](../architecture/README.md) 的代码边界。历史需求推导过程如需查证，再读 `V1.0-baseline.md`、`V1.0-interface-and-trace.md`、`V1.0-implementation-roadmap.md`、`decision-register.md`。

补充设计见 [`../design/README.md`](../design/README.md)：该设计包为技术草案，用于补齐字段化/接口化的规划能力。与定稿冲突时以定稿为准；设计包中的"待确认"仅表示技术复核，不改变本文的 AS-IS 或已定稿需求。

V1.0 定稿涵盖范围、角色权限、功能需求、状态机、接口目录、迁移计划、非功能要求、验收门禁与全部矛盾裁定；其 TO-BE 均不代表已实现。继续以本文件以下的 AS-IS 描述及源码为实现事实。

本文区分 Accepted 目标决策、当前已实现能力和实施待办。决策索引见 [`../decisions/README.md`](../decisions/README.md)（ADR-001 至 ADR-017 均为 Accepted，ADR-015/016 于 2026-12-03 定稿），当前架构与实际代码边界见 [`../architecture/README.md`](../architecture/README.md)。

## 已确认的目标架构需求（尚不表示已实现）

- 用户是全局身份，可加入多个租户；TenantMember 持有 OWNER/ADMIN/MEMBER 角色。
- 使用 Spring Security + JWT；租户和知识库权限由服务端根据可信身份及数据关系校验，不信任客户端 tenantId/userId。
- OWNER/ADMIN 管理所属租户 KB；MEMBER 通过 KnowledgeBaseMember 显式授权。KB 角色矩阵已按 `V1.0-final-baseline.md` 第 2 节定稿：KB_ADMIN/EDITOR/VIEWER，KB_ADMIN 不得授予或撤销 KB_ADMIN。
- 同 Embedding Profile 的多个租户/KB 共用 Qdrant Collection，强制 Payload Filter；不同向量空间不混用，Collection 按 Profile 管理。
- 首版本地文件系统、存储接口抽象、租户内 SHA-256 去重、逻辑删除和异步物理清理；支持 PDF、DOCX、TXT、Markdown，不向 API 暴露本地路径。
- MySQL 保存完整 Chunk 文本；使用 DocumentVersion，新版完成并验证后切换；Chunk ID 与 Qdrant Point ID 相同，Point ID 应使用 Qdrant 支持的格式（建议 UUID）。
- Embedding 模型迁移使用新 Collection，按 KB 整体切换 Profile，验证后切换并暂留旧 Collection 回滚；使用固定集评估质量/延迟。
- ChatSession 绑定 tenant/user/KB，每次访问重验权限；ChatMessage 角色 USER/ASSISTANT/SYSTEM/TOOL；Citation 独立关联来源；采用指定五种 SSE 事件名并缓冲批量持久化。
- 文档处理采用 MySQL task table + Spring Boot polling Worker、lease/锁、幂等和可恢复；暂不引入 RabbitMQ/Kafka；新版失败保留旧有效版本。
- API 统一 envelope/traceId/异常和状态码，列表默认 20 最大 100，审计重要操作，默认认证、服务端权限校验、上传限制、限流和最小 Actuator 暴露。
- Docker Compose 单机首版、DEV/TEST/PROD 隔离、Actuator + Micrometer 起步、联合备份与恢复演练。
- 数据按类型保留；文档逻辑删除后立即停止检索并异步清理；Chat 可由用户主动删除；审计单独保留；首版配置化租户配额，暂不计费。
- 初期容量目标：100 租户、1000 用户、20 路 Chat、5 个 Worker、普通 API P95 500ms；这些是规划目标，不是实测结果。

## 当前代码已实现

- **认证与授权（AUTH-01/TEN-01/ACL-01，2026-11-29 V1.0 P0 落地）**：Spring Security + JWT（HS256，access 15 分钟 / refresh opaque 30 天轮换 + 重用撤销整族 + HttpOnly Cookie 恢复会话）；`/api/auth/login|refresh|logout|me|change-password`；Argon2id、连续失败锁定（10 次/15 分钟锁 15 分钟）、登录内存滑窗限流；SYSTEM_ADMIN 部署引导（`BOOTSTRAP_ADMIN_*`），关闭公开注册；`/api/admin/users` 一次性初始密码/重置/启停/软删除；`/api/admin/tenants`（slug 唯一）；租户成员邀请（一次性令牌 7 日）/接受/角色/移除/OWNER 转让（单事务、最后 OWNER 保护）；`/api/tenants/{id}/switch` 换发活动租户 token；`/api/knowledge-bases/{id}/members`（KB_ADMIN/EDITOR/VIEWER，DR-07）。全部业务接口从 JWT Principal 解析身份（`AccessControlService` 每请求实时校验租户/KB 授权），请求参数中的 tenantId/userId 已删除；新增接口采用 ADR-010 envelope `{code,message,data,traceId}` + TraceIdFilter + ErrorCode/BusinessException。
- `POST /api/vector/add` 单条向量写入（仅租户 OWNER/ADMIN），metadata 有 tenantId/category。
- `POST /api/vector/search` Qdrant 相似度检索，租户范围由 Principal 决定，并由 `RetrievalGate` 以 MySQL 索引/版本/文档状态二次门禁：切片行存在、版本可用且未删除、文档未逻辑删除、`chunk_vector.index_status=INDEXED`、**命中版本必须等于 `active_version_id`（DR-12：从未激活版本的文档零结果）**。
- 知识库 CRUD（OWNER/ADMIN 创建 + KB_ADMIN 配置 + MEMBER 显式授权可见）、文件上传（本地存储 + SHA-256 去重，KB EDITOR+）、文档 CRUD 与文档版本/活动版本切换（读 VIEWER+/写 EDITOR+）。
- 文档处理流水线：`processing_task`（MySQL 任务表 + 租约/重试/幂等）+ `DocumentProcessingWorker` 轮询，PDFBox/POI/严格 UTF-8 解析 → 确定性切片写入 MySQL `chunk` → embedding 写入 Qdrant 并记录 `chunk_vector.index_status` → 版本置 `COMPLETED` 后才允许激活。默认 `app.processing.enabled=true`：**任何本机实例启动即会领取共享任务表里的待办任务**，开发期多开一个进程就会消耗真实任务，复核时需显式关闭。
- 切片管理 API：按文档分页列出切片（含索引状态）、删除/停用切片、登记单切片重索引（KB VIEWER+/EDITOR+）。
- Chat/会话 API：`POST /api/conversations`、`GET /api/conversations`、`GET /api/conversations/{id}`；会话归属 Principal 用户与活动租户，访问重验 `tenant_member.status=ACTIVE` 与 KB 授权（VIEWER+），不存在/越权/已删除返回 404 或 403。`PATCH /api/conversations/{id}`（改名，title 1..255）与 `DELETE /api/conversations/{id}`（FR-CHAT-02，2026-12-03 实现）已落地：删除为逻辑删除（status=DELETED + deleted_at）、幂等 204、仅本人会话、立即对列表/详情不可见，并写 `CHAT_SESSION_DELETE` 审计；会话标题在首条 USER 消息落库时默认取问题前 50 字（显式标题不被覆盖）。
- Chat/RAG SSE：`POST /api/chat/stream` 调用当前配置的 `ChatModel` 流式生成，检索复用 `VectorService.searchKnowledgeBase`（tenant/KB/profile filter）+ `RetrievalGate`，并额外核对 chunk/version/document 归属与活动版本；事件固定 `message_start/delta/citation/done/error`。USER 消息先落库，助手消息与 citations 仅在完整成功后同事务写入；失败/断连不伪造 COMPLETED。
- Actuator health/info 查询；前端登录页 + 路由守卫 + auth store（内存 access token）+ 租户切换 + KB 成员管理界面 + 用户/租户管理真实接口；侧栏合并 localStorage 仅检索会话与服务端会话；生成模式会话通过 `serverId` 关联服务端记录，侧栏已接入服务端改名与删除（先调服务端接口再更新本地列表）。

仍不具备：Embedding Profile 的管理/切换与多 Collection 路由迁移（现在只会在首次成功处理时建立指向 `knowledge_base` 的默认 profile，指向其他 Collection 会被 `PROFILE_COLLECTION_UNSUPPORTED` 拒绝）、SSE 断线恢复/去重/取消、部分答案持久化、多轮上下文、评估、Dashboard 统计、审计查询、生命周期配额与对账清理、生产级 IP 限流。部分管理动作已写 `audit_log`，但查询、保留和完整动作字典仍未交付。解析/切片的参数取值与任务一致性策略已由 `V1.0-final-baseline.md` 采纳为实施基线（ADR-015/016 文档状态待架构同步）。实现明细见架构文档，不能把 UI 或 ADR 目标写成已交付。

## 验证边界（2026-12-03 更新）

FR-CHAT-02 会话删除/改名落地后新增 `ConversationLifecycleIntegrationTest`（7 项，真实 MySQL + 真实 JWT 身份）：逻辑删除后立即对 list/detail 不可见、幂等删除只写一次审计、跨用户/跨租户删除与改名返回 404、改名标题边界（空/超 255 → 400）、首问默认标题取前 50 字、显式标题不被覆盖；同时修复 `ChatRagIntegrationTest` 夹具清理未删 `audit_log` 导致 `fk_audit_tenant` 阻挡租户删除的既有缺陷。两项测试同批回归 8/8 通过（JDK 17 + Maven，profile=ollama）。

后端 39 项测试全绿，含两项真实 Qdrant/Ollama 链路测试（`ChatRagIntegrationTest` 已按 DR-12 收紧断言并覆盖 JWT 身份 + SSE 异步再分发放行；`QdrantVectorStoreRealIntegrationTest`）。本轮 V1.0 P0 新增测试覆盖：`AuthIntegrationTest`（登录/锁定/refresh 轮换与重用/注销/改密/管理员边界，真实 MySQL）、`TenantManagementApiIntegrationTest`（租户创建/邀请/接受/角色/移除/OWNER 转让/切换）、`KbMemberApiIntegrationTest`（KB 授权/角色/即时撤销）、既有文档/文件/门禁测试全部改造为 JWT 身份并回归通过。

**真实环境端到端验证（2026-11-29，本机 MySQL/Qdrant/Ollama qwen2.5:0.5b，HTTP API 32/32 通过）**：`BOOTSTRAP_ADMIN_*` 引导创建 SYSTEM_ADMIN → 登录/me → 创建用户（一次性密码+强制改密）→ 改密后旧密码失效 → 非管理员 403 → 创建租户（slug 重复 409）→ OWNER 切租户 → 建 KB（自动 KB_ADMIN）→ 邀请 MEMBER（令牌一次性，二次接受 404）→ MEMBER 未授权访问 KB 403 → 授 VIEWER 后可读、改配置 403 → 撤销后立即 403 → 无租户上下文的局外人 404 防枚举 → 最后 OWNER 不可移除 409。浏览器验证：路由守卫跳登录页 → 管理员登录 → Dashboard 真实 health/registry → 用户管理页显示真实账号列表（含待改密标记）。

期间发现并修复两个真实缺陷：① `changePassword` 等先锁 `user` 行再以 REQUIRES_NEW 更新 `auth_refresh_token`，子表外键校验请求同一行 S 锁导致自锁等待（已改为 REQUIRED 加入外层事务）；② 随机初始密码可能不满足三类字符策略（生成器已追加固定后缀保证）。SSE 场景补充：Spring Security 对 ASYNC 再分发默认重新鉴权会拒绝已提交的流，已在 `SecurityConfig` 放行 ASYNC dispatcher type。

## 定稿后的实施待办与技术验证

- ~~Access/Refresh Token 生命周期/刷新/撤销~~ → 已按 DR-03 实现（AUTH-01）；生产部署的密钥管理与令牌撤销运维仍待落地。
- ~~KB_ADMIN/EDITOR/VIEWER 权限矩阵；系统级管理员身份~~ → 已按 DR-06/07 实现（ACL-01/TEN-01）；ADR-003 的矩阵评审状态不变。
- 已定稿、待实现：SSE 断线恢复/续传/取消、部分答案持久化、多轮上下文、反馈。
- 已定稿、待实现：Chat/引用保留 30 天与到期清理；配额六键、默认值与 80/90 告警；审计查询与保留 365 天。
- 已定稿、待实现：Embedding Profile 多 Collection 路由、迁移冻结/校验/切换/回滚；供应商默认 Ollama。
- 已定稿、待实现：知识库检索设置、元数据过滤、提示词版本化、评估与 Dashboard。
- 已定稿：任务状态 `QUEUED/RUNNING/SUCCEEDED/FAILED/CANCELLED`；版本状态 `UPLOADED/PROCESSING/COMPLETED/FAILED/CANCELLED`；ChunkVector 独立表；引用快照与 Profile 路由字段按定稿执行。
- 仅剩技术验证（不改变需求）：目标 MySQL 生成列/CHECK/FK 行为、Flyway V5–V15 升级路径、Qdrant 多 Collection 实例、token 计数口径、SSE 网关行为、压测与恢复演练；见定稿第 12 节。
- ~~未激活过版本的文档是否允许被检索~~ → DR-12 已批准并实现（`RetrievalGate` 仅放行活动版本，未激活文档零结果，2026-11-29 落地）。

ADR-015/016 的推荐参数已被定稿采纳为实施基线，两份 ADR 已同步为 Accepted，不再是需求未决项。实现时不得以“参数待复核”为由偏离定稿值；调整走需求变更。
