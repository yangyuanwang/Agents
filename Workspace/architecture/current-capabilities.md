# Agent 当前功能设计说明

> 本文按当前仓库前端与后端源码整理，描述“已经实现的行为”，不把页面占位、预留 API 或规划需求算作已交付功能。核对日期：2026-11-30。详细接口字段和决策状态分别见 [前后端契约](../integration/frontend-backend-contract.md)、[架构基线](README.md) 与 [需求状态](../requirements/README.md)。

## 1. 产品定位与用户路径

Agent 是面向多租户的知识库问答与管理应用。管理员创建用户和租户；租户成员在有权限的知识库中上传文档，系统解析并索引文档；用户选择知识库提问，服务端检索可用切片并流式生成答案和引用。界面还提供知识库、文档、切片、用户、租户与服务健康管理。

主要路径：登录/恢复登录 → 选择活动租户 → 创建或获授权访问知识库 → 上传文件并等待处理 → 查看文档和切片 → 创建会话并进行 RAG 问答 → 查看历史消息与引用。

## 2. 功能状态总览

| 功能域 | 当前能力 | 状态与边界 |
|---|---|---|
| 登录与账号安全 | 登录、刷新、注销、当前用户、改密、失败锁定、强制改密 | 已实现；刷新令牌使用 HttpOnly Cookie，access token 在前端内存中 |
| 用户管理 | SYSTEM_ADMIN 创建/分页查询/启停/删除用户、重置一次性初始密码 | 已实现；无公开注册 |
| 租户与成员 | 租户创建/查询/更新/停用、成员邀请/接受/角色调整/移除、OWNER 转让、活动租户切换 | 已实现；最后 OWNER 保护、邀请令牌一次性且有期限 |
| 知识库授权 | KB_ADMIN、EDITOR、VIEWER 成员授权、改角色、撤权 | 已实现；服务端逐请求校验，权限变更即时生效 |
| 知识库 | 按权限列表、创建、修改、逻辑删除 | 已实现；具体 CRUD 与成员权限由后端授权服务约束 |
| 文件与文档 | 上传、租户内 SHA-256 去重、文档及版本管理、活动版本切换 | 已实现；文件本地存储，不向业务 API 暴露物理路径 |
| 文档处理 | PDF/DOCX/TXT/Markdown 解析、切片、Embedding、Qdrant 索引、任务轮询/租约/重试 | 已实现；取消接口已存在但 RUNNING 协作式取消待补；参数按 ADR-015/016 定稿 |
| 切片管理 | 分页查看、删除、重索引 | 已实现；被引用的切片正文保留；索引状态受 MySQL 管理 |
| 向量检索 | 写入向量、按相似度检索、租户过滤、MySQL 状态门禁 | 已实现；只允许符合活动版本、索引完成且文档未删除的数据进入结果 |
| Chat/RAG | 创建/列表/详情会话；真实检索；模型流式响应、citation；消息和引用持久化 | 部分完整；侧栏历史仍有 localStorage 状态；无服务端删除、续传/去重、显式取消和多轮上下文 |
| Dashboard | health/info 与状态展示 | 部分；真实业务统计 API 未实现 |
| Evaluation | 页面结构与接口预留 | 未实现服务端评估任务、数据集、指标计算 |
| 运维 | Actuator health/info、Compose 本地依赖 | 已有基础能力；生产暴露、安全、备份恢复和容量目标仍需验收 |

## 3. 角色与访问控制

- 全局身份由用户账号承载；租户成员角色包括 OWNER、ADMIN、MEMBER。SYSTEM_ADMIN 管理全局用户和租户。
- 租户 OWNER/ADMIN 可管理租户范围内知识库；普通 MEMBER 需获得知识库成员关系。
- 知识库角色为 KB_ADMIN、EDITOR、VIEWER，角色与租户角色共同决定具体操作。读操作通常要求 VIEWER+，文档内容写入要求 EDITOR+，知识库配置和成员授权要求 KB_ADMIN 或租户 OWNER/ADMIN。
- 所有业务身份从 JWT Principal 获取；客户端不能通过传入 tenantId/userId 自行声明身份。访问时检查账号、租户成员及资源归属/授权。
- 前端路由守卫用于登录体验；真正的访问控制由后端完成。

## 4. 典型业务流程

### 4.1 登录与租户切换

SYSTEM_ADMIN 由部署环境变量引导创建。用户登录后获得短期 access token，refresh token 由 HttpOnly Cookie 保存并轮换；刷新令牌重用时撤销令牌族。前端在页面刷新时尝试 Cookie 恢复登录，401 时静默刷新并重放一次请求。用户可切换其 ACTIVE 成员身份所在租户，服务端验证成员关系并签发新活动租户 token。

### 4.2 文档入库与索引

1. 用户在有 EDITOR 权限的知识库上传文件；服务端校验并保存本地文件，以租户范围 SHA-256 去重。
2. 建立文档版本和处理任务。Worker 从 MySQL 任务表领取任务，使用租约和重试机制执行。
3. 解析支持格式，生成确定性切片并保存完整文本到 MySQL。
4. 对切片生成向量并写入 Qdrant，同时在 MySQL 记录各切片索引状态。
5. 处理成功后版本为 COMPLETED；只有完成版本可以设为活动版本。新版本失败时旧活动版本仍可用。

### 4.3 检索与 RAG 对话

1. 前端创建服务端会话，会话绑定当前用户、活动租户和知识库。
2. 客户端提交问题和 topK。服务端重新验证会话和知识库权限。
3. 服务端以 Principal 构造租户/知识库范围过滤条件查询 Qdrant，再由 RetrievalGate 查询 MySQL 状态，剔除缺失切片、未索引/不可用版本、非活动版本或已删除文档。
4. 服务端发送 `message_start`、零个或多个 `citation`、零个或多个 `delta`，最后发送 `done`；失败以 `error` 终止。具体阶段顺序与异常边界以接口契约为准。
5. USER 消息先写入 MySQL；助手消息与 citation 仅在完整成功后一起持久化。流中断或失败不会被标记成完成。

## 5. 系统组成

- **Vue 前端**：Vue 3、TypeScript、Vite、Vue Router、Pinia、Element Plus。页面包括 Dashboard、Chat、知识库、文档/切片、Evaluation、用户、租户和登录。Axios 负责普通接口；`fetch`/ReadableStream 解析 POST SSE。API registry 为页面展示接口状态的清单，不是后端能力本身。
- **Spring Boot 后端**：REST Controller、Service、DTO、统一异常处理；Spring Security/JWT 认证，AccessControlService 做租户及 KB 授权。
- **MySQL**：通过 MyBatis-Plus 持久化账号/租户/成员、知识库/文件/文档/版本/切片/任务、会话/消息/引用等业务数据；Flyway 管理结构迁移。
- **Qdrant**：向量存储。当前实现有默认 `knowledge_base` Collection；非支持 Collection/Profile 路由会拒绝，Embedding Profile 管理、多 Collection 迁移尚未交付。
- **本地文件系统**：保存上传文件；存储配置抽象保留，但 MinIO/S3 未实现。
- **模型服务**：Spring AI ChatModel/EmbeddingModel 接入由应用配置决定；模型或外部向量服务故障会影响相关功能。
- **后台任务**：Spring 定时 Worker 扫描 MySQL `processing_task`，解析、切片和索引；启用配置下运行实例会领取共享任务。

```mermaid
flowchart LR
  U[用户浏览器] --> FE[Vue 页面 / Pinia]
  FE -->|Axios| API[Spring Boot REST API]
  FE -->|POST SSE| CHAT[Chat Controller]
  API --> ACL[JWT Principal 与访问控制]
  CHAT --> ACL
  API --> SVC[业务 Services]
  CHAT --> SVC
  SVC --> DB[(MySQL)]
  SVC --> Q[(Qdrant)]
  SVC --> MODEL[Chat / Embedding 模型]
  SVC --> FS[本地文件存储]
  WORKER[定时文档 Worker] --> DB
  WORKER --> FS
  WORKER --> Q
```

## 6. 前端页面实际范围

- **登录**：登录、修改初始密码/密码；登录态由 auth store 管理。
- **Dashboard**：显示服务 health/info 与接入状态，尚无租户业务统计。
- **Chat**：选择知识库、建立服务端会话、流式问答和 citation 展示；会话侧栏的本地状态与服务端历史尚未完全统一。
- **知识库**：列表、创建/编辑/删除和知识库成员授权。
- **文档**：上传、列表及版本相关操作；页面个别操作是否可用受 API registry 和权限影响。
- **切片**：按文档查阅、删除与重新索引。
- **用户/租户**：管理员操作实际后端接口。
- **Evaluation**：当前为页面/占位能力，不提供真实评估执行。

## 7. 接口与数据边界

后端接口以 Controller 与 `frontend/src/api/registry.ts` 的 available 项为准；接口详细请求响应请看 [前后端接口契约](../integration/frontend-backend-contract.md)。新接口（认证、租户、管理和 KB 成员等）采用 `{code,message,data,traceId}` envelope；既有业务接口保留原有 DTO 直返及旧错误体，当前并非全域统一迁移完成。

MySQL 是文档、版本、切片、任务和权限等业务状态的权威来源；Qdrant 保存向量点及检索 metadata。逻辑删除或活动版本变化后，MySQL 检索门禁保证新检索不返回无效内容，异步物理清理由另一流程处理。Citation 记录来源快照，但详情接口不提供检索 score。

## 8. 已知缺口与设计边界

- Dashboard 统计、Evaluation 服务端功能尚未实现。
- Embedding Profile 管理、多 Collection 路由和迁移/回滚未实现。
- Chat 服务端删除、断线恢复、事件去重、显式取消、多轮上下文、失败部分答案持久化未实现。
- 配额计量/强制策略、完整审计查询与落库、生产级 IP 限流及生产运维验收仍有缺口。
- 文档处理取消接口已存在，但 RUNNING 协作式取消与部分清理重试仍未完整；ADR-015/016 参数已定稿为 V1.0 初始基线。
- MySQL 与 Qdrant/文件系统之间没有分布式事务；任务重试、索引状态及清理逻辑用于协调跨存储状态。
- 容量指标和目标部署拓扑是规划值，未在本文宣称达到。

## 9. 代码入口

- 前端路由/页面：`frontend/src/router/index.ts`、`frontend/src/views/`
- 前端 API 与接口状态：`frontend/src/api/`，尤其 `registry.ts`
- 后端 HTTP 入口：`spring-ai-qdrant-rag/src/main/java/com/example/rag/controller/`
- 核心服务：同包下 `service/`、`service/parsing/`、`service/chunking/`、`service/processing/`
- 身份及授权：`security/`、`service/AccessControlService.java`、`config/SecurityConfig.java`
- 数据结构与迁移：`spring-ai-qdrant-rag/src/main/resources/db/migration/`、`Workspace/database/`
