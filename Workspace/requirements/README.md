# 需求状态与架构基线

V1.0全产品需求基线见 [`V1.0-baseline.md`](V1.0-baseline.md)，建议项与拍板清单见 [`decision-register.md`](decision-register.md)。基线涵盖十个需求领域、API目录、权限矩阵、状态机和验收追踪；其TO-BE均不代表已实现。继续以本文件以下的AS-IS描述及源码为实现事实。

接口字段级契约、分层权限矩阵、功能级规格与追踪、统一状态机及冲突登记见 [`V1.0-interface-and-trace.md`](V1.0-interface-and-trace.md)。该附件与主基线合为同一套需求，不是平行基线。

阅读顺序：先读本 README，再读 [`V1.0-baseline.md`](V1.0-baseline.md) 定产品范围与业务原则，再读 [`V1.0-interface-and-trace.md`](V1.0-interface-and-trace.md) 查功能/API/授权/状态机/追踪，最后读 [`decision-register.md`](decision-register.md) 看正式产品决策及ADR边界。授权决策为产品需求批准，不改变 ADR 状态或实现状态。

本文区分 Accepted 目标决策、当前已实现能力和 PENDING 事项。决策索引见 [`../decisions/README.md`](../decisions/README.md)（ADR-001 至 ADR-014 为 Accepted，ADR-015/016 为 Proposed 待复核），当前架构与实际代码边界见 [`../architecture/README.md`](../architecture/README.md)。

## 已确认的目标架构需求（尚不表示已实现）

- 用户是全局身份，可加入多个租户；TenantMember 持有 OWNER/ADMIN/MEMBER 角色。
- 使用 Spring Security + JWT；租户和知识库权限由服务端根据可信身份及数据关系校验，不信任客户端 tenantId/userId。
- OWNER/ADMIN 管理所属租户 KB；MEMBER 通过 KnowledgeBaseMember 显式授权。KB 具体角色矩阵未定。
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
- Chat/会话 API：`POST /api/conversations`、`GET /api/conversations`、`GET /api/conversations/{id}`；会话归属 Principal 用户与活动租户，访问重验 `tenant_member.status=ACTIVE` 与 KB 授权（VIEWER+），不存在/越权/已删除返回 404 或 403。
- Chat/RAG SSE：`POST /api/chat/stream` 调用当前配置的 `ChatModel` 流式生成，检索复用 `VectorService.searchKnowledgeBase`（tenant/KB/profile filter）+ `RetrievalGate`，并额外核对 chunk/version/document 归属与活动版本；事件固定 `message_start/delta/citation/done/error`。USER 消息先落库，助手消息与 citations 仅在完整成功后同事务写入；失败/断连不伪造 COMPLETED。
- Actuator health/info 查询；前端登录页 + 路由守卫 + auth store（内存 access token）+ 租户切换 + KB 成员管理界面 + 用户/租户管理真实接口；侧栏会话仍为 localStorage；生成模式会话通过 `serverId` 关联服务端记录。

仍不具备：Embedding Profile 的管理/切换与多 Collection 路由迁移（现在只会在首次成功处理时建立指向 `knowledge_base` 的默认 profile，指向其他 Collection 会被 `PROFILE_COLLECTION_UNSUPPORTED` 拒绝）、会话删除、SSE 断线恢复/去重/取消、部分答案持久化、多轮上下文、评估、Dashboard 统计、审计落库、生命周期配额与对账清理、生产级 IP 限流。解析/切片的参数取值与任务一致性策略记录在 ADR-015/ADR-016，属 **Proposed 待复核**，不是已确认需求。实现明细见架构文档，不能把 UI 或 ADR 目标写成已交付。

## 验证边界（2026-11-29 更新）

后端 39 项测试全绿，含两项真实 Qdrant/Ollama 链路测试（`ChatRagIntegrationTest` 已按 DR-12 收紧断言并覆盖 JWT 身份 + SSE 异步再分发放行；`QdrantVectorStoreRealIntegrationTest`）。本轮 V1.0 P0 新增测试覆盖：`AuthIntegrationTest`（登录/锁定/refresh 轮换与重用/注销/改密/管理员边界，真实 MySQL）、`TenantManagementApiIntegrationTest`（租户创建/邀请/接受/角色/移除/OWNER 转让/切换）、`KbMemberApiIntegrationTest`（KB 授权/角色/即时撤销）、既有文档/文件/门禁测试全部改造为 JWT 身份并回归通过。

**真实环境端到端验证（2026-11-29，本机 MySQL/Qdrant/Ollama qwen2.5:0.5b，HTTP API 32/32 通过）**：`BOOTSTRAP_ADMIN_*` 引导创建 SYSTEM_ADMIN → 登录/me → 创建用户（一次性密码+强制改密）→ 改密后旧密码失效 → 非管理员 403 → 创建租户（slug 重复 409）→ OWNER 切租户 → 建 KB（自动 KB_ADMIN）→ 邀请 MEMBER（令牌一次性，二次接受 404）→ MEMBER 未授权访问 KB 403 → 授 VIEWER 后可读、改配置 403 → 撤销后立即 403 → 无租户上下文的局外人 404 防枚举 → 最后 OWNER 不可移除 409。浏览器验证：路由守卫跳登录页 → 管理员登录 → Dashboard 真实 health/registry → 用户管理页显示真实账号列表（含待改密标记）。

期间发现并修复两个真实缺陷：① `changePassword` 等先锁 `user` 行再以 REQUIRES_NEW 更新 `auth_refresh_token`，子表外键校验请求同一行 S 锁导致自锁等待（已改为 REQUIRED 加入外层事务）；② 随机初始密码可能不满足三类字符策略（生成器已追加固定后缀保证）。SSE 场景补充：Spring Security 对 ASYNC 再分发默认重新鉴权会拒绝已提交的流，已在 `SecurityConfig` 放行 ASYNC dispatcher type。

## 继续 PENDING 的事项

- ~~Access/Refresh Token 生命周期/刷新/撤销~~ → 已按 DR-03 实现（AUTH-01）；生产部署的密钥管理与令牌撤销运维仍待落地。
- ~~KB_ADMIN/EDITOR/VIEWER 权限矩阵；系统级管理员身份~~ → 已按 DR-06/07 实现（ACL-01/TEN-01）；ADR-003 的矩阵评审状态不变。
- SHA-256 去重后的物理复用、引用计数和物理删除时机。
- 文档任务超时、取消和补偿（人工重索引已提供 `POST /api/chunks/{id}/reindex`，任务取消入口仍无）。
- SSE 断线恢复、续传和重复事件处理。
- Chat 消息/引用删除、软删除和保留策略。
- 租户配额默认值及超限处理。
- Embedding/LLM 供应商选择。
- Embedding 迁移增量同步、一致性切换与失败回滚（DR-14 已批方案，未实现）。
- 重要操作审计落库（audit_log 表与实体就绪，Auth/TEN/ACL 操作尚未写审计记录）。
- ChunkVector/ChunkIndex 独立建模形态；Document/Version/Task 具体状态枚举；引用快照和 Profile 路由字段等未决实现细节。ADR-015/016 只登记了当前代码采用的建议值，不表示这些 PENDING 已关闭。
- ~~未激活过版本的文档是否允许被检索~~ → DR-12 已批准并实现（`RetrievalGate` 仅放行活动版本，未激活文档零结果，2026-11-29 落地）。

PENDING 事项不阻止已确认决策（当前 ADR-001 至 ADR-014）标记 Accepted，也不允许在实现时静默填补。
