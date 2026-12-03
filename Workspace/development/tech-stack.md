# 技术栈与现状基线

状态：根据当前仓库配置整理；版本以实际配置为准。检查日期：2026-11-26。

## 前端（`frontend/`）

- Vue 3.5、TypeScript 5.7、Vite 6、Vue Router 4、Pinia 2、Element Plus 2、Axios 1；版本范围取自 `frontend/package.json`。
- Vite 开发服务器默认 `127.0.0.1:5173`，将 `/api`、`/actuator` 代理到 `http://localhost:8080`（可用 `VITE_PROXY_TARGET` 覆盖）。
- 路由包含 Dashboard、Chat、Knowledge、Document/Chunks、Evaluation、Users、Tenants 等页面。前端 README 与 `src/api/registry.ts` 将未实现接口标为待开发；页面存在不代表后端功能已实现。
- `npm run build` 包含类型检查和生产构建。

## 后端（`spring-ai-qdrant-rag/`）

- Java 17；Spring Boot 3.5.7；Maven；Spring AI BOM 1.1.0。
- 文档解析依赖：Apache PDFBox 3.0.7（PDF 文本层提取）与 Apache POI `poi-ooxml` 5.5.1（DOCX XWPF）；TXT/MD 直接按严格 UTF-8 读取。选型与参数见 ADR-015（2026-12-03 定稿）。
- Spring AI 官方 Qdrant VectorStore starter；默认 Collection `knowledge_base`，gRPC 默认端口 6334；Qdrant HTTP 6333、gRPC 6334，Compose 命名卷持久化。
- Embedding/Chat provider 配置相互独立；当前提供 Ollama 与 OpenAI profile。默认 Ollama，默认 embedding 模型 `nomic-embed-text`，默认 chat 模型 `llama3.2`；OpenAI API Key 从 `OPENAI_API_KEY` 读取。
- 当前实现 `POST /api/vector/add`、`POST /api/vector/search`。添加接口写入 id/content/tenantId/category；搜索使用 Qdrant metadata filter 强制限制 tenantId，并额外经过 `RetrievalGate`：以 MySQL `chunk_vector.index_status=INDEXED` 为准丢弃失效/越权切片，没有 chunk 关联的旧数据点透传。
- 文档处理链路已实现：`processing_task` 表 + `DocumentProcessingWorker`（`@Scheduled` 轮询、租约领取）驱动「解析 → 切片 → embedding → 写 Qdrant → 版本 COMPLETED」，配置前缀 `app.processing.*`，可用 `app.processing.enabled=false` 关闭。一致性策略见 ADR-016（2026-12-03 定稿）。
- Actuator 暴露 health/info。持久层采用 Spring JDBC/Hikari、MyBatis-Plus 3.5.18、MySQL Connector/J、Flyway；本机 MySQL 8.0.29 的 rag schema 已初始化到 V9。Entity/Mapper 只代表物理表映射，业务能力以 Controller/Service 为准。
- 认证与授权已实现：Spring Security + JWT（HS256）、Argon2id、refresh 轮换、`/api/auth/*`、用户/租户管理、KB 成员授权；业务接口从 JWT Principal 解析身份并每请求校验。

## 运行依赖与未确认项

- Qdrant Compose 已配置；是否将 MySQL 纳入本地 Compose 属于部署实现选择，不影响 V1 需求；目标环境 MySQL 要求 8.0.16+。
- Spring Security + JWT、租户授权、SYSTEM_ADMIN 边界与 KB 权限矩阵已实现并定稿（ADR-001~003、DR-07、V1.0 定稿）。
- 知识库/文档数据库结构已由 V1–V9 建立，V10+ 为规划；详见 `Workspace/database/` 与 `design/schema-plan.md`。
- RAG 文档解析、切分、向量索引、Chat 流式生成、用户/租户管理已实现；评估、Dashboard、配额、审计查询、Prompt/模型 Profile、迁移仍为规划。
- 技术信息证据：`frontend/package.json`、`frontend/vite.config.ts`、`frontend/README.md`、`frontend/src/api/registry.ts`、`spring-ai-qdrant-rag/pom.xml`、`spring-ai-qdrant-rag/src/main/resources/application.yml`、`spring-ai-qdrant-rag/docker-compose.yml`、后端 `README.md` 和现有 Java 源码。

## 已确认但尚未实现的目标技术约束

以下源自 Accepted ADR，不代表当前依赖或代码已包含：

- 认证目标：Spring Security + JWT；当前 `pom.xml` 已包含并通过集成测试，安全配置以源码为准。
- 向量存储目标：Qdrant shared Collection + Payload Filter，Collection 按 Embedding Profile 管理；`embedding_profile` 表与知识库绑定关系已落地，但运行期仍只使用配置的单一 `knowledge_base` Collection——多 Collection 路由未实现，创建指向其他 Collection 的 profile 会返回 `PROFILE_COLLECTION_UNSUPPORTED`（ADR-004/ADR-016）。
- 文件处理目标：首版本地文件系统 + 可替换的存储接口；`LocalFileStorage` 已按此实现（SHA-256 去重），根目录由 `app.file.storage-root` 配置。
- 任务目标：MySQL task table + Spring Boot polling Worker；`processing_task` 与 `DocumentProcessingWorker` 已实现租约领取、重试与幂等，未引入 Broker；租约/批量/并发/重试参数为 ADR-016 定稿初始值。
- API 目标：统一 `{code,message,data,traceId}`、业务异常、限流/审计等；新增接口已按 envelope 实现，旧接口保留兼容结构。
- 运维目标：Compose 单机首版、DEV/TEST/PROD 隔离、Actuator + Micrometer 和联合备份；当前 Compose 只定义 Qdrant。

已确认目标见 [`../decisions/README.md`](../decisions/README.md)，未决项见各 ADR 的 PENDING 部分。不得通过本节推断安装了新依赖、创建了 schema 或完成了部署。

