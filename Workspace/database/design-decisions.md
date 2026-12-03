# 数据库设计决策汇总

状态：**决策索引与确认记录。**
本文件记录当前数据库设计中已确认的约束及尚未解决的实现事项。具体字段、类型、键、索引和关系以
`physical-design.md` 为准；业务实体与逻辑关系以 `logical-model.md`
为准。UUID 字符存储见 ADR-014；其他 ADR 状态不由本文改变。

> 2026-12-03 更新：V1.0 业务规则、状态名、配额与保留期以 [`../requirements/V1.0-final-baseline.md`](../requirements/V1.0-final-baseline.md) 为准。本文早于定稿的 PENDING 已被该文件关闭；仅剩目标 MySQL 能力、Flyway 路径、索引/EXPLAIN 等技术验证事项。

## 1. 已确认的架构决策

### 1.1 身份、租户与权限

-   User 全局唯一；TenantMember 记录
    tenant_id/user_id/role/status；用户可加入多个租户。
-   TenantMember `(user_id,tenant_id)` 唯一。
-   Tenant 角色 OWNER/ADMIN/MEMBER；OWNER/ADMIN
    自动管理租户下知识库，MEMBER 需显式 KB 授权。
-   身份来自可信 JWT/服务端上下文，不信任前端传入 userId/tenantId。
-   每次敏感访问重新执行当前权限校验；数据库 FK 不替代动态授权。

### 1.2 认证

-   Spring Security + JWT；用户名或邮箱 + 密码。
-   Access 15 分钟、Refresh 30 天轮换；Argon2id；失败 10 次锁定 15 分钟；详见定稿 FR-AUTH。
-   密码/token 不写日志。

### 1.3 Qdrant 与 EmbeddingProfile

-   Qdrant 使用共享 Collection + Payload Filter；服务端强制 tenantId +
    knowledgeBaseId。
-   不可变 EmbeddingProfile 对应单 Collection；配置变化创建新
    Profile/Collection；同 Profile 多 Collection Generation 不支持。
-   Chunk ID 与对应 Profile Collection 中 Qdrant Point ID 相同；MySQL
    不冗余保存 point_id。
-   EmbeddingProfile 归属规则：SYSTEM 预置 + TENANT 自建；首版仅开放
    SYSTEM 创建；SYSTEM 可被多个租户 KB 引用；TENANT 仅同租户 KB
    可引用。
-   Profile 增加 scope、owner_tenant_id；密钥只保存服务端 Secret
    引用，不存明文；Collection 名称服务端生成和管理。
-   Profile SYSTEM/TENANT OR 规则的数据库约束表达方式仍
    PENDING，服务层授权检查必须执行。

### 1.4 文件与文档版本

-   首版本地文件系统 + Storage 抽象；未来可替换 MinIO/S3；API
    不暴露本地物理路径。
-   支持 PDF、DOCX、TXT、Markdown。
-   同租户 SHA-256 相同内容复用同一 FileObject/物理文件；跨租户不复用。
-   V5 起物化 `file_object.ref_count` 作为引用计数缓存；有效性仍以清理事务锁定行后复核“所有仍保留 DocumentVersion”为准，计数不得单独作为删除依据。
-   所有仍保留的 DocumentVersion（含非活动历史版本）均为有效引用。
-   上传新增引用与清理 claim 锁同一 FileObject 行；仅 AVAILABLE
    允许新增引用。
-   清理事务锁行后重新检查所有有效引用；无引用才原子切换
    DELETING；DELETING 禁止新增引用。
-   清理失败保留原 hash 唯一行，不允许同 SHA 新建绕过。
-   物理文件不存在视为删除成功；删除成功但 DB 写回失败时重试同一
    storage_key。
-   清理完成后新上传重新仲裁，不复用正在删除对象。
-   Document
    逻辑删除立即停止检索，但不会自动使仍保留的历史版本引用失效。

### 1.5 ChunkVector

-   ChunkVector 是独立实体/独立表。
-   自然联合主键 `(chunk_id,embedding_profile_id)`。
-   不保存独立 `point_id`，由 chunk_id 按统一 UUID 编码派生。
-   状态扫描索引 `(embedding_profile_id,index_status,updated_at)`。
-   `updated_at` 在索引状态或错误字段变化时更新；仅心跳/租约变化不更新。

### 1.6 DocumentVersion、Chunk、Citation

-   DocumentVersion 冗余保存创建时确定且不可独立修改的 tenant_id。
-   DocumentVersion `(document_id,id)` 唯一；Document
    `(id,active_version_id)` 通过复合 FK 指向 DocumentVersion
    `(document_id,id)`；active_version_id 可 NULL。
-   KnowledgeBaseMember tenant_id NOT NULL；两个租户复合 FK 及
    `(knowledge_base_id,user_id)` 唯一。
-   Chunk 与 DocumentVersion、Citation 与 Document/Version/Chunk
    的复合来源链约束见 `physical-design.md`。
-   Chat/Citation 不为增加 FK 而盲目添加 scope 冗余字段。
-   Citation 保留必要历史快照（标题、版本、片段、来源），不赋正文读取权；随会话保留 30 天后物理清理。源文件和 Chunk 原文访问始终重新授权。

### 1.7 任务、事务与异步

-   ProcessingTask 使用 MySQL 任务表 + Spring Worker +
    定时扫描；首版无消息中间件。
-   Task status 与 stage 分离；lease 过期可重领；幂等恢复。
-   ProcessingTask 保留 resource_type + resource_id
    多态引用；资源存在、类型和租户归属由服务层校验。
-   MySQL 与
    Qdrant/文件系统无共同事务；状态推进依赖幂等、补偿、重试和对账。
-   新版本失败时旧版本继续检索；新版本成功并校验后才切换活动版本。

### 1.8 API、安全、运维与容量

-   统一响应 code/message/data/traceId；HTTP status 正确；统一异常处理。
-   普通列表默认 20、最大 100。
-   重要管理操作审计；默认认证、服务端权限、上传限制、限流；Actuator
    收敛。
-   Docker Compose 单机部署；DEV/TEST/PROD 独立。
-   Actuator + Micrometer；后续按需 Prometheus/Grafana。
-   MySQL/文件/Qdrant 联合备份恢复校验。
-   首阶段容量目标：100 租户、1000 用户、20 路 Chat 并发、5 Worker
    并发；P95 500ms 是规划目标，不是已验证性能。

## 2. 已确认的物理关系决策

1.  KnowledgeBaseMember:
    -   `(tenant_id,knowledge_base_id)` → KnowledgeBase `(tenant_id,id)`
    -   `(tenant_id,user_id)` → TenantMember `(tenant_id,user_id)`
    -   `UNIQUE(knowledge_base_id,user_id)`
2.  Document/DocumentVersion:
    -   `UNIQUE(document_id,id)` on DocumentVersion
    -   `(id,active_version_id)` → DocumentVersion `(document_id,id)` on
        Document
    -   active_version_id nullable; 循环 FK 后置添加
3.  DocumentVersion:
    -   `(tenant_id,document_id)` → Document `(tenant_id,id)`
    -   `(tenant_id,source_file_id)` → FileObject `(tenant_id,id)`
4.  Chunk/Citation:
    -   `UNIQUE(document_version_id,id)` on Chunk
    -   Citation `(document_id,document_version_id)` → DocumentVersion
        `(document_id,id)`
    -   Citation `(document_version_id,chunk_id)` → Chunk
        `(document_version_id,id)`
    -   Citation `message_id` → ChatMessage `id`
5.  FileObject:
    -   `(tenant_id,sha256)` 唯一
    -   `ref_count` 为 V5 物化缓存；删除前仍须以所有仍保留 DocumentVersion 复核
    -   上传引用创建与清理 claim 使用同一行锁/状态仲裁

## 3. 仍然 PENDING 的事项

### 3.1 认证与授权（已关闭）

-   Access/Refresh Token 时效、轮换、撤销与登出策略已定稿，见 FR-AUTH-01..09。
-   密码哈希 Argon2id，参数由安全配置管理。
-   KB 角色 KB_ADMIN/EDITOR/VIEWER 与权限矩阵已定稿，见定稿第 2 节；SYSTEM_ADMIN 默认不读租户正文。
-   动态授权每请求执行，关键动作写审计。

### 3.2 数据库实现（仅剩技术验证）

-   MySQL 8.0.16+、Flyway、MyBatis-Plus 已确定；目标环境版本以 `flyway_schema_history` 为准。
-   UUID CHAR(36) ascii_bin 见 ADR-014；Java 使用 UUID。
-   状态枚举已按定稿第 5 节确定；字段长度、字符集、时间精度按 V1–V15 迁移统一。
-   待实测：生成列、CHECK、复合 FK、索引长度、ON DELETE/ON UPDATE 在目标 MySQL 的行为。
-   待实测：Document 活动版本循环 FK 的后置添加顺序。
-   待实测：Profile SYSTEM/TENANT 的 CHECK 表达；FileObject 清理字段、退避与租约；ChunkVector 错误字段；ProcessingTask claim SQL；ChatMessage STREAMING；配额账本唯一键。
-   FK 删除行为与索引按实际 SQL/EXPLAIN 最终验证。

### 3.3 跨系统和运行参数（已定稿）

-   Embedding 迁移：全量重嵌、冻结内容写、墓碑、数量/抽样/评估校验、7 天补差回滚、旧 Collection 7 天后清理。
-   文件清理宽限 24 小时、孤儿对账每日、最大文件 50 MiB（可配置）。
-   保留期：Chat 30 天、审计 365 天、评估 180 天、生成事件 24 小时、用量事件 90 天、配额账本 24 个月。
-   待验证：ADR-013 容量目标压测、联合备份恢复演练与对账告警。

## 4. 决策使用规则

-   本文件的已确认项不得被 Codex 重新询问或降级为 PENDING。
-   `physical-design.md` 是物理字段、关系、键和索引的唯一正文。
-   `logical-model.md` 是逻辑实体和业务关系基准。
-   ADR-001 至 ADR-017 均为 Accepted；ADR-015/016 的实施参数由 V1.0 定稿采纳；本文不替代 ADR。
-   PENDING
    只能在取得明确决策或技术验证证据后关闭；不得为了通过检查而擅自批准。
