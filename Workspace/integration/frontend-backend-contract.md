# 前端工程规范与前后端接口契约

> **2026-12-03 说明：** V1.0 需求与接口契约以 [`../requirements/V1.0-final-baseline.md`](../requirements/V1.0-final-baseline.md) 为准。本文部分“前端现状”段落观察于认证 P0 之前（如“无路由守卫/tenant store 为开发上下文”），已不代表当前实现；当前实现状态以 [`../architecture/README.md`](../architecture/README.md) 和源码为准。本文保留工程规范、DTO 转换与 SSE 解析约定的参考价值。

> 依据：本次读取的 `frontend/README.md`、`frontend/src/api/`、`types/`、`stores/`、`router/`、`views/`、`components/`、`utils/`，以及当前后端 Controller、DTO、Service、异常处理器和 `application.yml`。状态判断以 `frontend/src/api/registry.ts` 为前端唯一接口状态来源，并用后端当前源码核实。本文描述当前工作树观察结果；Mapper/Entity 存在不代表对应 HTTP API 已实现。

## 1. 前端现状与目录职责

前端使用 Vue 3、TypeScript、Pinia、Axios、Vue Router、Element Plus。README 给出 Vite 开发代理 `/api`、`/actuator` 到后端的配置方式。路由使用 hash history。

- `src/api/`：Axios 封装、接口 registry 和按领域拆分的 API 函数。除向量与 Actuator 外，部分模块函数是预留调用，不能据此认定后端已有接口。
- `src/types/`：`api.ts` 定义接口状态、通用错误和 registry 类型；`vector.ts` 对应当前向量 DTO；`domain.ts` 多数是待开发业务能力的前端契约。
- `src/stores/`：`app` 保存侧栏展开状态；`tenant` 保存 tenantId/createdBy/category 开发期上下文；`chat` 保存本地侧栏会话，并在生成模式记录服务端会话 ID（`serverId`）；`system` 共用健康状态、info、延迟和检查时间。
- `src/router/`：声明页面路径及 `meta.status`，供侧边栏显示接入状态；未发现路由守卫或认证授权控制。
- `src/views/`：Dashboard、Chat、Knowledge、Document、Chunk、Evaluation、User、Tenant 和 NotFound 页面。
- `src/components/`：PageHeader、PendingNotice、EndpointTable、StatusLight、StatCard、SearchResultList、MarkdownView 等共用显示组件。
- `src/utils/`：SSE 解析/读取与格式化辅助函数。

页面存在不等于业务后端接口存在。页面中的空列表、待开发标记和真实请求错误状态应保持区分。

## 2. 页面与接口对应关系

| 页面 | 路径 | 实际接入或预留接口 | 页面现状 |
| --- | --- | --- | --- |
| Dashboard | `/dashboard` | Health、Info；预留 dashboard.stats；执行真实 vector.search 自检 | 健康信息真实；统计待开发 |
| AI 对话 | `/chat` | vector.search 引用检索；chat.stream、conversation.create/list/detail | 生成回答已接入真实 RAG + SSE 并写入 MySQL；侧栏列表仍保存在浏览器 localStorage，服务端会话通过 `serverId` 关联；服务端会话删除未实现 |
| 知识库 | `/knowledge` | knowledge-bases CRUD；列表使用 `tenantId` 查询分页 DTO | 列表真实请求；创建 API 请求字段尚未与后端对齐 |
| 文档 | `/document` | knowledge-bases 列表、files 上传、documents CRUD、versions | 使用真实知识库选择、文档列表/分页/详情/修改/删除和版本接口；创建版本即登记处理任务，Worker 处理成功后才允许激活；保留 vector.add |
| 切片 | `/document/chunks` | knowledge-bases/documents 下拉选择、chunk.list/delete/reindex、vector.search | 上半区是按文档的真实切片目录（分页、索引状态、删除、重索引），下半区保留检索核对；不再依赖相似度结果反推切片 |
| 评估 | `/evaluation` | vector.search 真实检索 + 前端命中判定；evaluations 预留 | 检索命中率/MRR可由真实检索算出；LLM评测及历史待开发；用例存本地 |
| 用户 | `/system/users` | users CRUD 预留 | 待开发 |
| 租户 | `/system/tenants` | tenants CRUD 预留；vector.search tenantId 过滤实验 | 租户实体管理待开发；当前开发身份由共享 Store 接收真实 UUID，初始为空 |

## 3. 已实现接口清单

`registry.ts` 当前登记的可用接口共 33 项，其余 4 项为 pending。**V1.0 P0（2026-11-29）起全部业务接口要求 Bearer JWT 认证**：身份（userId/tenantId）从 JWT Principal（sub=uid, tid=活动租户）解析，请求参数/body 中的 tenantId/userId 已删除；除 `/api/auth/*` 与 `/actuator/health` 外全部需登录。

| Key | 方法与路径 | 前端调用 | 当前后端证据/行为 |
| --- | --- | --- | --- |
| `auth.login/refresh/logout/me/change-password` | `/api/auth/*` | `api/auth.ts`、`stores/auth.ts`、登录页 | NEW-AUTH-1..5；Argon2id、失败锁定 423、限流 429、refresh 轮换/重用 409、改密撤销全部设备。响应为 envelope `{code,message,data,traceId}` |
| `admin.users` | `/api/admin/users` | `api/auth.ts`、用户管理页 | SYSTEM_ADMIN 专用；创建/重置下发一次性初始密码（forcePasswordChange=1）；禁用/删除撤销全部 refresh |
| `admin.tenants` | `/api/admin/tenants` | `api/auth.ts`、租户管理页 | SYSTEM_ADMIN 专用；slug 唯一 409；必填 ownerUserId 指定首个 OWNER（ADR-017），前端以用户下拉选择 |
| `tenant.list/switch` | `/api/tenants`、`/api/tenants/{id}/switch` | `api/auth.ts`、DefaultLayout 租户切换 | 返回当前用户成员租户；switch 校验 ACTIVE 成员关系后换发含新 tid 的 access token |
| `tenant.members`、`tenant.owner-transfer` | `/api/tenants/{id}/members`、`/owner-transfer` | `api/auth.ts`、租户管理页 | OWNER/ADMIN 管理面：邀请（一次性令牌 7 日）/角色/移除；最后 OWNER 保护；OWNER 转让单事务 |
| `kb.members` | `/api/knowledge-bases/{id}/members` | `api/auth.ts`、知识库管理页 | NEW-KB-1：KB_ADMIN/EDITOR/VIEWER；管理权 OWNER/ADMIN 或 KB_ADMIN；授权即时生效 |
| `vector.add` | `POST /api/vector/add` | `api/vector.ts` | 仅租户 OWNER/ADMIN；`tenantId` 由服务端按 Principal 注入，201 `{id,status:"stored"}` |
| `vector.search` | `POST /api/vector/search` | `api/vector.ts` | 租户范围由 Principal 决定；Qdrant filter + RetrievalGate（DR-12：仅活动版本可检索） |
| `system.health` | `GET /actuator/health` | `api/system.ts`、`system` Store | `application.yml` 暴露 health；配置 show-details=always。前端按 `status` 判在线状态 |
| `system.info` | `GET /actuator/info` | `api/system.ts`、`system` Store | `application.yml` 暴露 info 并开启 env 信息；Info 请求失败不影响健康判定 |
| `chat.stream` | `POST /api/chat/stream` | `api/chat.ts`、Chat 页面 | Bearer JWT；请求 `{conversationId,message,topK}`；真实 RAG 检索 + ChatModel 流式生成；事件名固定五类；完整落库后发 `done`。详见第 7、10 节 |
| `conversation.create/list/detail` | `/api/conversations` | `api/chat.ts`、Chat 页面 | Bearer JWT；会话归属 Principal 用户 + 活动租户；KB 授权 VIEWER+（ACL-01） |
| `knowledge.list/create/update/delete` | `/api/knowledge-bases` | `api/knowledge.ts`、Knowledge 页面、Document 页面 | Bearer JWT；OWNER/ADMIN 全租户 KB、MEMBER 仅显式授权 KB；创建者自动 KB_ADMIN（DR-07） |
| `file.upload`（registry key 仍为 `document.upload`） | `POST /api/files/upload` | `api/document.ts`、Document 页面 | multipart `knowledgeBaseId`、`file`；需 KB EDITOR+；成功 201 返回 FileObject DTO |
| `document.list/create/detail/update/delete` | `/api/documents` | `api/document.ts`、Document 页面 | Bearer JWT；读 KB VIEWER+、写 KB EDITOR+（AccessControlService 每请求实时校验） |
| `document.version.create/list/detail/activate` | `/api/documents/{id}/versions`、`/active-version` | `api/document.ts`、Document 页面 | Bearer JWT；按文档所属 KB 校验权限；只有 `COMPLETED` 可切换活动版本 |
| `chunk.list` | `GET /api/documents/{id}/chunks` | `api/document.ts`、Chunk 页面 | Bearer JWT；KB VIEWER+；按文档分页读取 MySQL `chunk`，附带 `indexStatus` |
| `chunk.delete` | `DELETE /api/chunks/{id}` | `api/document.ts`、Chunk 页面 | Bearer JWT；KB EDITOR+；被 citation 引用的切片保留正文，返回 200 + 结果体而非 204 |
| `chunk.reindex` | `POST /api/chunks/{id}/reindex` | `api/document.ts`、Chunk 页面 | Bearer JWT；KB EDITOR+；返回 202 `{id,status:"queued"}` |

需注意：后端验证失败与统一异常处理的具体状态码/错误体应以 `ApiExceptionHandler` 实际实现为准，不应把“未实现接口”处理成参数错误。

## 4. 待开发接口清单

以下均在 `registry.ts` 标为 `pending`，路径/方法是前端预留契约，不证明后端已有 Controller：

| Key | 前端预留方法与路径 | 页面 |
| --- | --- | --- |
| `evaluation.run/list` | POST/GET `/api/evaluations` | 评估 |
| `dashboard.stats` | GET `/api/dashboard/stats` | Dashboard |

认证、租户/成员/KB 成员、用户管理接口已于 V1.0 P0 落地并移入已实现清单。会话改名/删除接口（`conversation.rename` PATCH、`conversation.delete` DELETE `/api/conversations/{id}`）已于 2026-12-03 按 FR-CHAT-02 落地并移入已实现清单：删除为逻辑删除、幂等 204、仅本人会话、写 `CHAT_SESSION_DELETE` 审计；改名为 title 1..255 的 PATCH。前端 ChatView 侧栏已接入服务端改名与删除。

## 5. 请求与响应数据规范

- 普通 API 通过 `request<T>` 调用 Axios，base URL 默认 `/api`，API 函数路径通常不含 `/api` 前缀；Actuator 使用独立 `/actuator` base URL。
- 请求与响应字段采用 camelCase。普通请求 JSON 序列化；文件上传创建 FormData 并设置 120 秒超时，由浏览器/Axios 处理 multipart boundary。
- **认证（AUTH-01）**：`http.ts` 请求拦截器为所有请求注入内存中的 `Authorization: Bearer <accessToken>`（令牌不落 localStorage）；401 时用 HttpOnly Cookie 中的 refresh token 静默刷新一次并重放，失败跳登录页。新增接口走 `requestEnvelope<T>` 解包 `{code,message,data,traceId}`；旧接口仍用 `request<T>` 直连 DTO。
- **envelope 口径（ADR-010，trace 第 6 节冲突已关闭）**：新增接口（auth/tenants/admin/kb-members）成功 `{code:"OK",message:"ok",data,traceId}`，错误 `{timestamp,code:<业务码>,message,traceId}`；既有接口保持 DTO 直连与 `{timestamp,error}` 错误体不变。
- Axios 响应拦截器把错误收敛为 `ApiError`（含业务码 `code` 字段）。HTTP 404、405、415、501 被当作接口待开发；网络错误、超时和其他状态仍作为故障。注意：业务资源不存在也使用 404，普通 Axios 调用仍把所有 404 视为待开发，页面需要自行按 `status` 区分。`silent` 可关闭全局消息，由页面自行处理。
- Chat 的 SSE 客户端单独处理：`/api/chat/stream` 已实现，404 表示会话不存在/越权等真实业务错误，只有 405/415/501 视为协议层未实现；SSE 请求经 `api/chat.ts` 显式携带 Bearer 头。
- 前端类型泛型在运行时不校验 JSON。后端新增/变更字段、分页封装或统一信封时，须同时调整 API 调用和 DTO 类型。
- 前端预期错误字段为 `{timestamp?, error?, message?}`（旧接口）或 `{timestamp, code, message, traceId}`（envelope 接口）。读取 `ApiExceptionHandler` 源码确认的字段和状态码优先于注释中的示例。
- 参数 DTO 校验、类型不匹配、约束违反和无法解析 JSON 返回 400 `{timestamp,error:"请求参数校验失败"}`；`ResponseStatusException` 按业务状态返回 `{timestamp,error:<reason>}`；未知路由 404 返回 `{timestamp,error:"接口尚未实现"}`；未捕获异常返回 500 `{timestamp,error:"服务处理失败",message}`。

## 6. DTO 契约

当前已实现 DTO：

| DTO | 字段 | 约束/响应约定 |
| --- | --- | --- |
| VectorAddRequest | `id`, `content`, `category` | 三项 `@NotBlank`；tenantId 由服务端按 JWT Principal 注入；仅租户 OWNER/ADMIN |
| VectorAddResponse（Controller 内部响应记录） | `id`, `status` | 写入成功为 `stored`，HTTP 201 |
| VectorSearchRequest | `query`, `topK` | query 非空白，topK 1–100；租户范围由服务端按 Principal 决定 |
| VectorSearchResult | `id`, `content`, `score`, `metadata` | score 为数值；metadata 为键值对象；返回数组 |
| LoginRequest / AuthResponse | `{identifier,password}` / `{accessToken,expiresIn,refreshToken,user}` | NEW-AUTH-1..5 见 `api/auth.ts`；refresh 同时写 HttpOnly Cookie |
| ChatStreamRequest | `conversationId`, `message`, `topK` | Bearer JWT；身份从 Principal 解析 |

`types/vector.ts` 与上述字段相符。Health 类型只声明可选 `status/groups/components`，允许 Spring Boot 输出实际健康细节。

Conversation/Chat 相关 DTO（`ConversationResponse`、`ConversationDetailResponse`、`ChatMessageResponse`、`CitationResponse`、`ChatStreamRequest` 及五个 SSE 事件）见第 7、10 节。`frontend/src/types/domain.ts` 中 `Conversation` 仍是本地侧栏模型（可带 `serverId`），`ServerConversation/ServerChatMessage/ServerCitation` 才是后端 DTO。`EvaluationCase/Result`、`Tenant`、`AppUser` 仍是前端本地/预留类型，不代表后端已有同名接口。前端泛型不会运行时校验响应 JSON。

## 7. SSE 交互规范

`utils/sse.ts` 使用 `fetch` + `ReadableStream`，因为生成请求需要 POST JSON，不能使用只能 GET 的 EventSource。请求设置 `Content-Type: application/json`、`Accept: text/event-stream`，支持 AbortSignal 取消；`onEvent` 抛错或用户中断时释放 reader。解析器按空行拆事件，读取 `event:` 与一个或多个 `data:` 行（多行以换行拼接），默认事件名为 `message`，忽略注释行。成功响应必须是 `text/event-stream`；404 不再视为“接口未实现”，只有 405/415/501 视为协议层未实现。

请求（`ChatStreamRequest`）：

```json
{
  "conversationId": "uuid",
  "message": "泵体振动合格标准是什么？",
  "tenantId": "uuid",
  "userId": "uuid",
  "topK": 5
}
```

`message` 非空且最多 8000 字符；`topK` 可省略（实现默认 5），范围 1–100。`tenantId/userId` 是开发期身份上下文，不是认证凭据；服务端会校验当前租户成员状态、会话归属和知识库范围。

事件名固定为下列五类，`data` 都是 camelCase JSON；前端不得把未知事件拼进回答正文：

| 事件 | 载荷 | 语义 |
| --- | --- | --- |
| `message_start` | `{messageId,conversationId,role:"ASSISTANT"}` | 助手消息开始；`messageId` 是服务端消息 ID，前端本地占位 ID 与之独立 |
| `citation` | `{messageId,rank,documentId,documentVersionId,chunkId,score,documentTitleSnapshot,excerptSnapshot,sourceLocator}` | 来自本次真实检索且通过 MySQL 门禁的引用；`rank` 从 1 开始 |
| `delta` | `{messageId,delta}` | 模型增量文本；前端仅拼接 `delta` |
| `done` | `{messageId,status:"COMPLETED"}` | 助手消息与 citations 已在同一事务完整落库；必须是正常流的最后一个事件 |
| `error` | `{messageId,code,message}` | 终止本次生成；不会留下 COMPLETED 的助手消息。已实现 code：`RETRIEVAL_FAILED`、`MODEL_FAILED`、`PERSIST_FAILED` |

实际顺序：`message_start` → 检索 → 逐条 `citation` → 若模型可用则多个 `delta` → `done`；任一阶段失败改为 `error` 终止。检索无命中仍调用模型，`citation` 数量可以为 0。`score` 只存在于 SSE `citation` 事件，`citation` 表没有 score 列，详情接口不返回分数。

流开始前失败（参数校验、会话不存在/越权、知识库不可用、缺少租户成员）返回普通 JSON 400/403/404，不带事件流。流开始后客户端断开时服务端停止生成并清理订阅，不写 COMPLETED 助手消息；`done` 之前的异常都不会伪造成功。SSE 超时 300 秒。ADR-008 仍 PENDING 的断线恢复/续传/事件去重、显式取消协议、部分答案持久化、Chat/Citation 保留策略均未实现，前端也不得自行补协议。

## 8. 前后端接口对接流程

1. 先在 `frontend/src/api/registry.ts` 更新唯一状态清单和契约说明；只有后端实际可调用后才标为 `available`。
2. 后端新增 Controller 时定义请求/响应 DTO、校验、状态码、分页/错误语义；Entity 不直接作为 API 模型。
3. 同步前端 `types/` 与 `api/` 函数；复用 `http.ts` 的 baseURL、异常处理和类型，流式接口复用 SSE 工具。
4. 页面复用现有 Store 与公共组件；接口未实现时保持 PendingNotice/待开发，不填充虚构业务数据。
5. 用真实后端响应核对字段、空值、错误体、状态码、分页和权限行为，再调整 `registry.ts` 与路由状态。
6. API 或业务流程变化时同步 Workspace 对应文档。当前无登录/授权路由守卫；不得以 UI 隐藏代替后端访问控制。

## 9. 后续业务模块建议开发顺序

以下是基于页面依赖的建议，不是已批准的产品路线：

1. 基础 DTO、错误响应和健康信息已实现；知识库接口已实现，认证前 tenantId 仍为开发输入。
2. KnowledgeBase、FileObject、Document、DocumentVersion 元数据接口已实现；解析→切片→向量索引链路由 `processing_task` + `DocumentProcessingWorker` 落地，参数与一致性策略见 ADR-015/ADR-016（已定稿，压测属于实施后验证）。
3. 按文档分页列出切片、删除/停用与重新索引已实现，切片管理不再依赖相似度检索结果；检索侧以 MySQL `chunk_vector.index_status=INDEXED` 为门禁。
4. ✅ 对话生成 SSE、会话/消息/引用持久化已实现并通过真实 MySQL/Qdrant/Ollama 验证；侧栏历史仍为 localStorage，服务端会话删除与保留策略仍 PENDING。
5. 评估任务与历史；Dashboard 统计依赖前述真实业务数据。
6. 用户、租户 CRUD 与认证授权需按已确认安全决策实施，不能仅凭当前前端页面推导权限模型。

## 10. 当前后端接口实现与兼容注意事项

### Chat / Conversation API（已实现并通过真实 MySQL、Qdrant、Ollama 验证）

| 方法与路径 | 请求 | 成功响应 |
| --- | --- | --- |
| `POST /api/conversations` | JSON `{tenantId,userId,knowledgeBaseId,title?}`；ID 必填，title 最多 255 | 201 `ConversationResponse` |
| `GET /api/conversations?tenantId={uuid}&userId={uuid}&page=1&size=20` | 四个查询参数；page ≥1，size 1–100 | 200 `{items,total,page,size}`，按更新时间倒序 |
| `GET /api/conversations/{id}?tenantId={uuid}&userId={uuid}` | path 会话 ID + 两个查询参数 | 200 `ConversationDetailResponse`，含 messages/citations |
| `POST /api/chat/stream` | 见第 7 节 `ChatStreamRequest` | 200 `text/event-stream`；五类事件 |

`ConversationResponse`：`{id,tenantId,userId,knowledgeBaseId,title,status,createdAt,updatedAt}`。`ConversationDetailResponse` 额外含 `messages`；`ChatMessageResponse`：`{id,sequenceNo,role,content,status,modelName,errorCode,createdAt,completedAt,citations}`，`role` 为 `USER|ASSISTANT|SYSTEM|TOOL`；`CitationResponse`：`{id,rank,documentId,documentVersionId,chunkId,documentTitleSnapshot,excerptSnapshot,sourceLocator}`。时间字段为 `LocalDateTime`（无时区后缀），前端按字符串展示；`citation` 表没有 score。

- 开发期访问校验：先按会话 ID 查未删除的 `chat_session`，不存在、属于其他租户/用户、已逻辑删除或状态不是 `ACTIVE` 一律 404；随后校验 tenant/user 状态和 `tenant_member.status=ACTIVE`（否则 403）；再校验会话绑定的知识库属于该租户且未删除。请求中的 tenantId/userId 可被伪造，**不是认证**，不能据此宣称生产级租户隔离。
- 生成链路：读取知识库当前 embedding profile → `VectorService.searchKnowledgeBase` 在 Qdrant 强制 `tenantId + knowledgeBaseId + embeddingProfileId` filter → `RetrievalGate` 按 MySQL 丢弃未索引/缺失/版本不可用/文档删除/非活动版本 → ChatService 再核对 chunk/version/document 归属与状态 → 编号后的资料进入 Prompt → `ChatModel.stream`。未进入 Prompt 的资料不会发 `citation`；没有真实检索结果时不得虚构引用。
- 持久化：发送后先写 USER 消息；仅当模型流完整结束且助手消息 + citations 在同一事务写入成功后发 `done`。检索失败、模型失败、落库失败发 `error`，不写 COMPLETED 助手消息；客户端断开也不写。当前没有多轮上下文拼装（只使用本次问题 + 检索资料），没有部分答案/STREAMING 状态持久化。
- 既有测试和运行验证使用本机真实 MySQL/Qdrant 与 Ollama `qwen2.5:0.5b`；不依赖 Mock 回答。检索门禁用例覆盖其他租户/知识库、`DISABLED` 索引、文档/版本删除、非活动版本。详见 `Workspace/tasks/README.md` 阶段 5。
- 未实现或 PENDING：`DELETE /api/conversations/{id}`、SSE 断线续传/事件去重/显式取消、Chat/Citation 保留与删除策略、模型供应商选择、多轮历史上下文、按 Profile 的多 Collection 路由。

### KnowledgeBase API（已实现并通过真实 MySQL HTTP 集成测试）

- `POST /api/knowledge-bases`：请求 `{tenantId, createdBy, name, description}`；201 返回 `{id,tenantId,name,description,status,createdBy,createdAt,updatedAt}`。
- `GET /api/knowledge-bases?tenantId={uuid}&page=1&size=20`：page 从 1 开始，size 1–100，按 `updatedAt DESC`；返回 `{items,total,page,size}`。
- `GET /api/knowledge-bases/{id}`：返回知识库 DTO；不存在或已逻辑删除为 404。
- `PUT /api/knowledge-bases/{id}`：请求 `{name,description}`，返回知识库 DTO；不存在或已逻辑删除为 404。
- `DELETE /api/knowledge-bases/{id}`：逻辑删除，返回 204；重复删除/不存在为 404，关联记录不物理删除。
- 创建请求的 `tenantId`、`createdBy` 及列表 `tenantId` 来自共享 Pinia Store，是认证接入前的开发期临时上下文，并非可信身份或生产级租户授权。Store 只接受 UUID；没有有效值时不自动调用列表/创建接口。
- 保留唯一索引 `(tenant_id,name)`，因此逻辑删除后同租户仍不可重用同名知识库；需产品决策后续处理。

### FileObject API（当前 Controller / DTO）

- `POST /api/files/upload`：`multipart/form-data`，必需 part `file` 与请求参数 `knowledgeBaseId`；缺少 part/参数或提交空文件均为 400，超过 `app.file.max-size-bytes` 为 413，不支持扩展名为 415，知识库不存在为 404。默认最大 20 MiB，允许扩展名 `pdf,docx,txt,md`，均可由配置覆盖。
- 成功状态 201，响应 `{id,tenantId,sha256,byteSize,mediaType,storageStatus,createdAt}`。`id` 是 FileObject ID；创建 DocumentVersion 时作为 `fileObjectId` 传入。上传本身不创建 Document 或版本。
- `GET /api/files/{id}?knowledgeBaseId={uuid}`：返回同一 FileObject DTO；当前实现仅返回已通过某 DocumentVersion 关联至该 KnowledgeBase 的文件，未关联或不存在为 404。

### Document API（当前 Controller / DTO）

| 方法与路径 | 请求 | 成功响应 |
| --- | --- | --- |
| `POST /api/documents` | JSON `{knowledgeBaseId,displayName}`；ID 必填，displayName 非空且最多 255 字符 | 201 `DocumentResponse` |
| `GET /api/documents?knowledgeBaseId={uuid}&page=1&size=20&keyword=` | knowledgeBaseId 必填；page 默认 1 且 ≥1；size 默认 20 且 1–100；keyword 可选 | 200 `{items,total,page,size}`，按更新时间倒序 |
| `GET /api/documents/{id}?knowledgeBaseId={uuid}` | path ID 与 knowledgeBaseId | 200 `DocumentResponse` |
| `PUT /api/documents/{id}?knowledgeBaseId={uuid}` | JSON `{displayName}`；非空且最多 255 字符 | 200 更新后的 `DocumentResponse` |
| `DELETE /api/documents/{id}?knowledgeBaseId={uuid}` | path ID 与 knowledgeBaseId | 204；逻辑删除，已删除/不存在/知识库不匹配为 404。同时登记 `DELETE_DOCUMENT_INDEX` 任务，检索门禁立即生效、向量点异步清理 |

`DocumentResponse` 字段：`{id,tenantId,knowledgeBaseId,displayName,status,activeVersionId,versionCount,activeVersion,createdAt,updatedAt}`。当前创建状态为 `ACTIVE`；删除后设置 `DELETED`，但普通查询不再返回该记录。列表页响应的活动版本可为空。

### DocumentVersion API（当前 Controller / DTO）

| 方法与路径 | 请求 | 成功响应 |
| --- | --- | --- |
| `POST /api/documents/{id}/versions` | JSON `{fileObjectId,originalFilename}`；fileObjectId 必填，originalFilename 可空且最多 255 字符 | 201 `DocumentVersionResponse` |
| `GET /api/documents/{id}/versions` | 无 | 200 版本 DTO 数组，按 versionNo 倒序 |
| `GET /api/documents/{id}/versions/{versionId}` | 无 | 200 单个版本 DTO |
| `PUT /api/documents/{id}/active-version` | JSON `{versionId}`，必填 | 200 更新后的 `DocumentResponse` |

`DocumentVersionResponse` 字段：`{id,documentId,versionNo,fileObjectId,sha256,mediaType,byteSize,originalFilename,status,createdAt,activatedAt,errorCode,errorMessage}`。版本号由后端生成；新版本初始状态为 `UPLOADED`，同时登记一条 `PROCESS_DOCUMENT_VERSION` 处理任务（幂等：同类型同资源只保留一条未完成任务）。Worker 领取后置 `PROCESSING`，成功置 `COMPLETED`，不可恢复错误置 `FAILED` 并写入 `errorCode/errorMessage`（如 `FILE_MISSING`、`UNSUPPORTED_MEDIA_TYPE`、`NO_TEXT_LAYER`、`NOT_UTF8`、`TEXT_TOO_LARGE`、`CHUNK_LIMIT_EXCEEDED`、`PARSE_FAILED`）；`CANCELLED` 目前只在类型里预留，没有取消入口。只有 `COMPLETED` 版本允许设为活动版本，否则返回 409。`activatedAt`、`errorCode`、`errorMessage` 为空时序列化为 JSON `null`（Jackson null inclusion 配置若变化，前端类型应同步）。

处理链路依赖 `app.processing.enabled=true` 与 `DocumentProcessingWorker` 的 `@Scheduled` 轮询；关闭 Worker 时版本会停在 `UPLOADED`，此时激活必然 409，切片目录仍可读（回退到最新版本）。

### Chunk API（已实现并通过真实 MySQL HTTP 集成测试）

| 方法与路径 | 请求 | 成功响应 |
| --- | --- | --- |
| `GET /api/documents/{id}/chunks?knowledgeBaseId={uuid}&versionId={uuid}&page=1&size=20` | knowledgeBaseId 必填；versionId 可选；page ≥1 默认 1，size 1–100 默认 20 | 200 `ChunkPageResponse` |
| `DELETE /api/chunks/{id}?knowledgeBaseId={uuid}` | path 切片 ID 与 knowledgeBaseId | 200 `ChunkDeleteResponse`（刻意不返回 204） |
| `POST /api/chunks/{id}/reindex?knowledgeBaseId={uuid}` | path 切片 ID 与 knowledgeBaseId | 202 `{id,status:"queued"}` |

- `ChunkPageResponse`：`{items,total,page,size,documentId,documentVersionId,versionNo,versionStatus,embeddingProfileId,errorCode,errorMessage}`。`versionId` 省略时按「活动版本 → 最新版本」选择并回显实际使用的版本，因此处理失败（尚未激活）也能查看已落库的切片；文档没有任何版本时返回 `total=0` 且 `errorCode="NO_VERSION"`。文档不存在、knowledgeBaseId 不匹配、文档已逻辑删除或 versionId 不属于该文档均为 404。
- `ChunkResponse`：`{id,documentId,documentVersionId,chunkIndex,content,tokenCount,contentSha256,metadata,indexStatus,createdAt}`。`contentSha256` 是 64 位小写十六进制；`metadata` 是解析后的对象（含 `strategy`、`startChar`、`endChar` 等），非法 JSON 返回 `null` 而不阻塞列表。
- `indexStatus` 取自当前知识库生效 embedding profile 下的 `chunk_vector` 行：`INDEXED | PENDING | FAILED | DELETED | DISABLED | NONE`，`NONE` 表示该切片没有索引记录。知识库尚未绑定 profile（从未成功处理过版本）时整页都是 `NONE`。
- `ChunkDeleteResponse`：`{id,indexRemoved,chunkRowDeleted,retainedForCitations,cleanupScheduled}`。删除顺序是先让索引状态失效（检索立刻停止命中），再删 Qdrant 点，最后清理文本行；被 `citation` 引用的切片只停用索引、保留正文，此时 `chunkRowDeleted=false`、`retainedForCitations>0`。Qdrant 未确认删除时 `indexRemoved=false`、`cleanupScheduled=true`，同时登记 `DELETE_CHUNK_INDEX` 任务由 Worker 重试。
- `chunk.reindex` 只登记 `INDEX_CHUNK` 任务，不同步调用 embedding，前端需提示“稍后刷新查看状态”。
- 切片 ID 由 `UUID.nameUUIDFromBytes(documentVersionId + "#" + chunkIndex)` 确定性生成，且等于 Qdrant 点 ID，因此重复处理不会产生第二份切片。
- 检索侧 `POST /api/vector/search` 必须提交 `knowledgeBaseId`；服务端按当前 Principal 重新检查 KB VIEWER 权限并在 Qdrant 侧过滤 tenant+KB。所有候选必须能关联 MySQL Chunk/Version/Document 和 INDEXED 状态；无 chunk 关联的旧向量、已删除文档、非活动版本和残留向量一律丢弃。没有活动版本的文档也不会参与检索。

### 当前前端字段差异

- Chat 页生成模式首次发送时调用 `POST /api/conversations`，把返回 ID 存入本地会话的 `serverId`，后续消息复用该服务端会话；侧栏列表、标题和删除仍是 localStorage 行为，不代表服务端会话历史已可视化。`userId` 取 `tenant.createdBy`，仍是开发期 UUID。
- Chat 页会加载知识库列表并要求选择知识库；所选知识库只在首次创建服务端会话时生效，不能切换已创建会话的 KB。若当前开发库没有对应 `user`/`tenant_member` 记录，生成接口会返回真实 403，页面不会伪造回答。
- `citation` 事件在前端映射为 `SearchResultList` 展示（chunkId、摘录、score、documentId/versionId/title/locator）；`citation` 事件的 `score` 不进入详情接口。生成失败时仍可能展示本次真实检索的引用，但会标注“助手消息未确认落库”。
- 知识库创建前端现在发送 `{tenantId,createdBy,name,description}`，其中租户和创建者均来自共享 Pinia Store；页面需要先由开发者提供数据库中真实存在的 UUID。`tenantId`、`createdBy` 仍只是开发上下文，不是认证授权信息。
- Store 不再默认使用 `default`。当前开发库查询到的租户/用户记录均带有 `doc-version-it-*` 集成测试标识，没有专用开发身份；因此 Store 初始为空，不能把测试 fixture 设成永久默认身份。租户 CRUD/发现接口仍不存在。
- KnowledgeBase `description` 前端类型为 `string | null`，与后端允许空值一致；创建/编辑空描述时发送 `null`。
- `DocumentVersionResponse.originalFilename` 前端类型为 `string | null`，与后端允许 null 一致。
- 前端版本状态类型包含 `ACTIVE | UPLOADED | PROCESSING | COMPLETED | FAILED | CANCELLED | DELETED`；文档记录状态是 `ACTIVE`/`DELETED`，新版本是 `UPLOADED → PROCESSING → COMPLETED/FAILED`，激活校验 `COMPLETED`。`CANCELLED` 尚无产生路径。DTO 用 String 传输，前端不校验大小写。
- `ChunkListView.vue` 已改为真实接口页：知识库/文档下拉来自 `knowledge.list`、`document.list`，切片表格来自 `chunk.list`，删除/重索引调用 `chunk.delete`、`chunk.reindex`，页面不再渲染 `PendingNotice`；下半区保留原有的向量检索核对视图。前端 `document.ts` 新增 `ChunkRecord/ChunkPage/ChunkDeleteResult/ChunkIndexStatus` 类型，与后端 DTO 一一对应。
- 切片接口失败时页面按 `ApiError` 展示消息，而不是当成待开发；这三个接口已不返回 404/405/415/501 来表示“未实现”。
- 切片正文的物理删除时机：未被引用时 `chunk` 行与 `chunk_vector` 行会一起删掉，此时检索门禁给出的拒绝原因是 `CHUNK_MISSING` 而不是 `DELETED`，排查时不要按“状态行一定保留”来推断。
- `ApiExceptionHandler` 将 `MissingServletRequestParameterException`、`MissingServletRequestPartException`、`MethodArgumentNotValidException`、`ConstraintViolationException`、`HttpMessageNotReadableException` 统一映射为 HTTP 400 `{timestamp,error:"请求参数校验失败"}`；数据库与系统异常仍走通用 500，不伪装成参数错误。

- 保持 `/api` 路径前缀、HTTP method 与 camelCase 字段一致；注意前端 Axios baseURL 已是 `/api`，API 函数通常只写相对路径。
- 保持 vector.add 的 201、响应 `{id,status}` 和四字段校验；search 返回数组且 topK 范围 1–100。租户过滤发生于 Qdrant 查询侧，不能只在前端过滤；此外 `RetrievalGate` 会在服务端按 MySQL 复核并可能减少返回条数，因此 `results.length` 可能小于 topK 甚至为 0，页面文案不能假设「有向量点就有结果」。
- 前端将 404/405/415/501 统一判为“待开发”。后端真实业务错误不应滥用这些状态码，否则 UI 会误报为待开发；参数校验和服务错误需保持统一错误体。
- Spring Health 默认只承诺 status；当前配置开放 details。不要让页面依赖不稳定的内部组件字段，后端配置变化需同步校验 Dashboard。
- KnowledgeBase 与 Document 列表均使用 page 从 1 开始的 `{items,total,page,size}`；其他分页接口仍需在开发前明确结构。
- 文件上传正式字段是 `file` part 和 `knowledgeBaseId` 请求参数；不接收前端 tenantId/category。最大大小、允许扩展名由 `app.file.*` 配置控制。
- Chat SSE 请求体与五类事件载荷已按第 7 节实现；新增字段前必须同步后端 DTO、前端解析、契约与 registry。未知事件和未知字段不得被前端当成回答正文，也不能绕开 `done` 的完成语义。
- `domain.ts` 是预留契约，不是数据库 Schema。Entity 与前端字段之间应由后端 DTO 转换，时间、枚举、可空字段与删除语义需逐项定稿。
- 当前路由 `meta.status` 是页面接入提示，不提供认证授权；租户/创建者 UUID 的开发输入不是安全边界。
- Mapper/Entity 存在本身不构成 HTTP API；接口是否可用仍以 Controller、DTO、前端实际调用和验证结果为准。
