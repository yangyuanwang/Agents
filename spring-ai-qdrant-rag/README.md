# Spring AI + Qdrant RAG 实战（第一阶段）

基于 Spring Boot **3.5.7**、Spring AI **1.1.0**、Java 17、Maven 与 Qdrant。Spring AI 1.1.x 面向 Spring Boot 3.x；Spring AI 2.x 需要 Spring Boot 4.x，因此此项目通过 BOM 统一管理 Spring AI 版本。Qdrant 使用官方 `spring-ai-starter-vector-store-qdrant` 集成及 `VectorStore` 抽象。Chat 与 embedding 供应商分别配置；当前示例包含 Ollama/OpenAI profile。

## 架构

`VectorController` 接收 DTO，`VectorService` 组装 Spring AI `Document` 并调用 `VectorStore`，Spring AI 将内容交给 EmbeddingModel 生成向量并写入 Qdrant。查询时由 EmbeddingModel 向量化 query，Qdrant 执行近邻搜索及 Payload 条件过滤；返回前再由 `RetrievalGate` 用 MySQL 复核（切片存在、版本可用、文档未删除、`chunk_vector.index_status=INDEXED`，且当文档已设 `active_version_id` 时只放行该活动版本），不合规的残留在结果里不会出现。当前阶段不实现 RAG Prompt/Chat 问答。

文档入库是一条异步链路：`POST /api/files/upload` 建立 FileObject → `POST /api/documents/{id}/versions` 建立版本并登记 `processing_task` → `DocumentProcessingWorker`（`@Scheduled` 轮询 + 租约）领取后依次执行 PDFBox/POI/严格 UTF-8 解析、`ChunkPlanningService` 切片（文本入 MySQL `chunk`）、embedding 写入 Qdrant 并记录 `chunk_vector` → 版本置 `COMPLETED`，此后才允许 `PUT /api/documents/{id}/active-version`。切片 ID 由版本 ID 与序号确定性派生，等于 Qdrant point ID，重复处理幂等。参数与一致性策略见 `../Workspace/decisions/ADR-015-parsing-and-chunking.md`、`ADR-016-processing-task-lease.md`（Proposed，待复核）。

## Qdrant 数据模型

- **Collection**：`knowledge_base`，逻辑上类似向量集合/索引；首次启动由 Spring AI 初始化。
- **Point**：每条 Document 对应一个 Qdrant 点。
- **Vector**：EmbeddingModel 对文本产生的浮点数组；Qdrant 使用 cosine 相似度。
- **Payload**：Document 文本及 metadata（`tenantId`、`category`）。Payload 的租户条件用于服务端过滤。

Embedding 模型把文本映射到高维向量空间，语义相近的文本通常距离更近。写入与查询必须使用同一个 embedding 模型及维度。

## 启动 Qdrant

```bash
docker compose up -d
docker compose ps
```

HTTP API：<http://localhost:6333>；Web Console：<http://localhost:6333/dashboard>；gRPC：`localhost:6334`。数据保存在 Docker volume `qdrant_data`。检查：`curl http://localhost:6333/readyz`、`curl http://localhost:6333/collections`。

## 启动应用

需要 JDK 17 和 Maven。默认使用 Ollama profile：

```powershell
ollama pull nomic-embed-text
ollama pull llama3.2
$env:JAVA_HOME='D:\Program Files\Java\jdk-17'
$env:Path="$env:JAVA_HOME\bin;$env:Path"
$env:SPRING_PROFILES_ACTIVE='ollama'
mvn spring-boot:run
```

OpenAI 可单独切换：设置 `SPRING_PROFILES_ACTIVE=openai`、`OPENAI_API_KEY`，并可用 `OPENAI_EMBEDDING_MODEL` / `OPENAI_CHAT_MODEL` 覆盖模型。API Key 仅从环境变量读取。Embedding 与 Chat 配置独立，替换其他供应商时使用其 Spring AI starter、对应 provider 配置和独立 `EMBEDDING_PROVIDER` / `CHAT_PROVIDER`，Qdrant VectorStore 无需变更。MySQL 持久化基础设施已接入：Hikari 数据源、MyBatis-Plus、17 个 Entity/Mapper、BINARY(16) UUID TypeHandler、MySQL 分页插件、事务管理和 Flyway baseline。rag schema 基线为版本 1；不启用自动建表/更新。连接通过 MYSQL_URL、MYSQL_USER、MYSQL_PASSWORD 环境变量配置。

## 接口

添加：

```bash
curl -X POST http://localhost:8080/api/vector/add -H "Content-Type: application/json" -d '{"id":"doc-1","content":"退款申请需要在购买后七天内提交。","tenantId":"tenant-a","category":"售后"}'
```

检索（租户过滤始终强制启用）：

```bash
curl -X POST http://localhost:8080/api/vector/search -H "Content-Type: application/json" -d '{"query":"如何申请退款？","tenantId":"tenant-a","topK":5}'
```

多类别和租户隔离测试：

```bash
curl -X POST localhost:8080/api/vector/add -H 'Content-Type: application/json' -d '{"id":"a-1","content":"退款七天内申请","tenantId":"tenant-a","category":"售后"}'
curl -X POST localhost:8080/api/vector/add -H 'Content-Type: application/json' -d '{"id":"a-2","content":"报销需要发票","tenantId":"tenant-a","category":"财务"}'
curl -X POST localhost:8080/api/vector/add -H 'Content-Type: application/json' -d '{"id":"b-1","content":"退款需填写表格","tenantId":"tenant-b","category":"售后"}'
curl -X POST localhost:8080/api/vector/search -H 'Content-Type: application/json' -d '{"query":"退款流程","tenantId":"tenant-a","topK":10}'
curl -X POST localhost:8080/api/vector/search -H 'Content-Type: application/json' -d '{"query":"退款流程","tenantId":"tenant-b","topK":10}'
```

两次检索结果分别只包含对应 tenantId 的数据。查询结果的 `score` 由 Qdrant 返回；metadata 中包含 tenantId/category。第一阶段不暴露任意过滤表达式，以免调用方绕过租户边界。

### 文档处理与切片

`knowledgeBaseId`、`tenantId` 目前都是请求参数（开发期输入，不是授权依据）。UUID 需是数据库中真实存在的记录。

```bash
# 1) 上传文件，得到 fileObjectId
curl -F 'knowledgeBaseId=<kb-uuid>' -F 'file=@手册.txt' http://localhost:8080/api/files/upload
# 2) 建文档 → 建版本（返回 201，状态 UPLOADED，同时登记处理任务）
curl -X POST http://localhost:8080/api/documents -H 'Content-Type: application/json' -d '{"knowledgeBaseId":"<kb-uuid>","displayName":"manual"}'
curl -X POST http://localhost:8080/api/documents/<doc-uuid>/versions -H 'Content-Type: application/json' -d '{"fileObjectId":"<file-uuid>","originalFilename":"手册.txt"}'
# 3) 轮询版本状态直到 COMPLETED，再激活
curl http://localhost:8080/api/documents/<doc-uuid>/versions
curl -X PUT http://localhost:8080/api/documents/<doc-uuid>/active-version -H 'Content-Type: application/json' -d '{"versionId":"<version-uuid>"}'
# 4) 切片目录 / 删除 / 重索引
curl 'http://localhost:8080/api/documents/<doc-uuid>/chunks?knowledgeBaseId=<kb-uuid>&page=1&size=20'
curl -X DELETE 'http://localhost:8080/api/chunks/<chunk-uuid>?knowledgeBaseId=<kb-uuid>'
curl -X POST 'http://localhost:8080/api/chunks/<chunk-uuid>/reindex?knowledgeBaseId=<kb-uuid>'
```

删除切片返回 200 与 `{id,indexRemoved,chunkRowDeleted,retainedForCitations,cleanupScheduled}`：未被历史引用时文本行随索引一起物理删除；被 `citation` 引用时只停用索引、保留正文；Qdrant 未确认删除时 `cleanupScheduled=true`，由 `DELETE_CHUNK_INDEX` 任务重试。`reindex` 只登记任务，返回 202 `{id,status:"queued"}`。

Worker 由 `app.processing.enabled` 控制，关闭后任务停留在 `QUEUED`、版本停在 `UPLOADED`（集成测试即以此手工 `drainOnce` 驱动）。轮询间隔、批量、并发、租约、重试次数与退避、切片目标长度/重叠/上限、解析文本上限均可由 `app.processing.*` 覆盖，启动时由 `ProcessingConfiguration` 校验，非法组合直接让应用启动失败。

## 检索与过滤原理

1. 文本由 EmbeddingModel 转为与 Collection 维度匹配的向量。
2. VectorStore 将向量近邻查询委托给 Qdrant，按相似度取 topK。
3. `FilterExpression` 将 `tenantId == '...'` 编译为 Qdrant Payload filter，在数据库端过滤候选结果。
4. Qdrant 返回 Document 内容、metadata 和相似度分数。

## 常见问题

- **连接失败**：确认容器健康、应用使用 `localhost:6334`（gRPC），Docker 内应用则用服务名 `qdrant`。
- **embedding 连接失败**：确认 Ollama 已启动且已拉取模型，或 OpenAI Key 有效。
- **维度不匹配**：更换 embedding 模型/维度后，使用新 Collection 名称或清空旧 Collection 后重建；不要混用不同模型的向量。
- **搜索为空**：检查写入是否成功、租户 ID 是否一致、collection 名是否一致。
- **端口冲突**：调整 compose 映射及 `QDRANT_GRPC_PORT`/`QDRANT_HOST`。
- **版本一直是 UPLOADED**：Worker 未开启或 `processing_task` 未被领取。确认 `app.processing.enabled=true`、`processing_task.status` 与 `available_at`/`lease_expires_at`；失败原因看 `document_version.errorCode/errorMessage` 和 `processing_task.error_*`。
- **检索查不到已入库的切片**：以 MySQL 为准，`GET /api/documents/{id}/chunks` 的 `indexStatus` 非 `INDEXED`、文档已逻辑删除、版本已删除/取消，或文档已设活动版本而命中的不是它，都会被 `RetrievalGate` 丢弃；Qdrant 里残留点不会回流。反过来，从未激活过版本的文档其已索引切片仍会被检索到——激活只影响「多版本之间选哪个」，不是「能不能检索」的开关。
- **删除切片后仍能在 Qdrant 看到点**：索引状态已先置 `DELETED`，检索立即停；点删除未确认时会登记 `DELETE_CHUNK_INDEX` 异步重试，属预期行为。

## 范围

### 持久化基础设施约定

- Entity 以部署的 MySQL DDL 为准；每表独立字段，不强行继承同一公共字段基类。
- UUID 主键由应用生成，统一由 `UuidCharTypeHandler`（`mybatis-plus.type-handlers-package` 全局注册）以 RFC 4122 规范化 36 位文本读写 MySQL `CHAR(36)`（ADR-014；`V3__UuidChar36` 负责从早期 `BINARY(16)` 迁移）。SHA-256 仍走 `Sha256BinaryTypeHandler` 存 `BINARY(32)`。
- 普通表 Mapper 使用 MyBatis-Plus `BaseMapper`；ChunkVector 使用复合键专用 Mapper 方法，不调用单列 `selectById`。
- 分页使用 `MyBatisPlusInterceptor`；写入/更新使用 Spring `@Transactional`。调用方 tenantId 不可信，业务 Repository 必须从认证上下文取得租户范围并在查询条件中显式约束。
- Flyway 对现有非空 schema 自动 baseline 为版本 1，`clean` 禁用；后续结构变化新增版本迁移，不使用 schema auto-update。

已完成 Qdrant VectorStore、Embedding 写入/相似度搜索、Payload tenant filter、MySQL 持久层基础设施，以及知识库/文件/文档/版本 API 与「解析 → 切片 → 索引 → 激活」处理流水线和切片管理接口。尚未实现用户/租户/知识库业务授权服务、动态租户授权、按 Embedding Profile 的多 Collection 路由与迁移、FileObject 物理清理对账、Chat/Citation 写入、评估、审计配额和认证授权。`DocumentProcessingIntegrationTest`、`ChunkPlanningServiceTest`、`DocumentParsingServiceTest` 在本机 MySQL 验证（仅 `DocumentProcessingIntegrationTest` 以 `@MockBean VectorStore` 替代 Qdrant，避免测试依赖外部服务），`QdrantVectorStoreRealIntegrationTest` 打真实 Qdrant。测试通过不等于业务链路验收：真实 Worker→Qdrant 的端到端证据（浏览器上传 → 处理 → 激活 → 检索 → 删除门禁，含 IDs 与时间戳）记录在 `../Workspace/tasks/README.md` 阶段 4「真实链路运行验证」。

