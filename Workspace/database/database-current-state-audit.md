# 数据库当前状态只读审计

- 审计日期：2026-11-30
- 审计对象：Agent 项目关系型数据库源码、迁移、映射及相关测试
- 审计模式：只读静态核对；未执行测试、未运行应用、未执行 SQL/DDL。

## 1. 范围、依据与核验限制

本报告以当前迁移和源码为实现依据，以 `Workspace/database/schema-mysql.sql` 为当前结构快照，并对照 `physical-design.md`、`logical-model.md`、数据库决策索引和相关测试源码。旧的 `ddl-draft.sql`、`ddl-validation-report.md` 只作为历史资料，不作为当前结构依据。

主要检查文件：

- `spring-ai-qdrant-rag/src/main/resources/db/migration/` 与 `spring-ai-qdrant-rag/src/main/java/db/migration/`
- `Workspace/database/schema-mysql.sql`、`logical-model.md`、`physical-design.md`、`design-decisions.md`、`README.md`、`schema-deployment-report.md`
- `spring-ai-qdrant-rag/src/main/java/com/example/rag/persistence/{entity,mapper,typehandler}/`、`application.yml`
- `spring-ai-qdrant-rag/src/test/java/` 下数据库/持久化相关测试源码

**运行库限制：** `application.yml` 默认指向本机 `localhost:3306/rag`。本次只向 `127.0.0.1:3306` 发起了不带密码的只读版本与元数据查询；MySQL 返回 `Access denied ... (using password: NO)`。没有读取或尝试获取密码，没有连接生产库，也没有进一步尝试认证。因此，本报告能确认仓库描述的目标/快照结构，不能声称本机当前实际 schema history、字段元数据、服务器版本或字符集已经在线验证。

## 2. 核心发现

1. 当前源码包含 Flyway **V2 SQL、V3 Java、V4 SQL**；没有 V1 文件。后端测试源码断言 Flyway 当前版本为 4、业务表数为 18。
2. 当前 `schema-mysql.sql` 是包含 V2/V3/V4 结果的**最终状态快照**：18 张业务表、33 个外键（含后置添加的活动版本外键）、1 个 CHECK 约束。它不是能直接与 V2/V4 再次执行的 pre-migration 初始 schema。
3. 早期 `schema-deployment-report.md` 记录的是 17 表/V3 阶段，现已明确标为历史材料；README 已同步到 V4/18 表，并新增 V4 初始化/接入流程说明。
4. 18 张表均有 Entity 和 Mapper。字段名/类型总体与 DDL 对应；明确的映射缺口是 `processing_task.checkpoint`：DDL 为 JSON，但 `ProcessingTaskEntity` 没有该字段，Mapper/业务代码也未读写它。
5. UUID 统一使用 `CHAR(36) ascii_bin`，SHA-256 使用 `BINARY(32)`；自定义 UUID 与 SHA 类型处理器存在，并有相应测试源码。四个 JSON 列映射为 Java `String`，没有独立 JSON TypeHandler。
6. FileObject 同租户去重唯一键、DocumentVersion 租户列和组合外键、ChunkVector 联合主键、Chat/Citation 来源约束均已进入 DDL。AuditLog、TenantQuota 也有表/Entity/Mapper，但当前业务源码未调用其 Mapper。
7. Flyway 缺少明确的新库初始化路径：没有创建初始 17 表的 V1 migration；`schema-mysql.sql` 已包含后续迁移的结构。当前设置对已有非空库采用 baseline version 1 后继续迁移，但全新空 schema 的初始化方式没有在现有迁移文件中闭合。
8. 未发现重复版本号；发现版本历史/部署文档滞后和初始化路径不明确。V1/V5 应如何安排需在最终设计和部署策略中决定，本审计不生成 DDL。

## 3. Flyway 迁移现状

### 3.1 迁移文件及变化

| 版本 | 文件 | 创建表 | 修改表/字段 | 删除表/字段 | 约束/索引变化 |
|---|---|---|---|---|---|
| V1 | 无 migration 文件 | — | — | — | 配置 `baseline-version: 1`，为已有非空 schema 建基线使用；没有初始建表 migration |
| V2 | `src/main/resources/db/migration/V2__knowledge_base_logical_delete.sql` | — | `knowledge_base.is_deleted TINYINT NOT NULL DEFAULT 0` | — | 无；注释说明保留既有 `deleted_at` |
| V3 | `src/main/java/db/migration/V3__UuidChar36.java`（Java migration） | — | 扫描已有表中的 `BINARY(16)` UUID 列，以 shadow 列 `__uuid36_*` 转换为 `CHAR(36) CHARACTER SET ascii COLLATE ascii_bin`；转换过程重建 UUID 相关主键、唯一/普通索引和外键。历史部署报告记载转换 53 列；当前 V4 后快照含 57 个 UUID CHAR(36) 列，新增的 4 列来自 V4 | — | 临时移除 `embedding_profile.ck_profile_scope_owner` 后恢复；脚本还重建硬编码索引/FK清单。没有独立 V3 SQL 文件 |
| V4 | `src/main/resources/db/migration/V4__auth_tenant_baseline.sql` | `auth_refresh_token` | `user` 增 `force_password_change`、`failed_login_count`、`locked_until`、`system_role`；`tenant` 增 `slug`；`tenant_member` 增 `invited_by`、`invitation_token_hash`、`invitation_expires_at` | — | `tenant.slug` 唯一键 `uq_tenant_slug`；`tenant_member.invited_by` 外键 `fk_tm_invited_by`；refresh token 主键、token hash 唯一键、user/status 与 family 索引、user 外键 |

V4 新表 `auth_refresh_token` 含 `id`、`user_id`、`family_id`、`token_hash`、`status`、`expires_at`、`created_at`、`last_used_at`、`revoked_at`。明文 refresh token 不存库，字段/索引定义见 V4 SQL 与 `schema-mysql.sql`。

### 3.2 重复、缺失及迁移/快照一致性

- 在 `src/main/resources/db/migration/` 和 `src/main/java/db/migration/` 中，各版本唯一：V2、V3、V4 无重复版本；V3 是 Flyway Java migration，不是漏掉的 SQL migration。
- 没有 V1 初始建表文件。`baseline-on-migrate: true`、`baseline-version: 1` 可供已有非空 schema 从版本 1 起迁移；但新空库没有 V1 建表步骤，V2 会先要求 `knowledge_base` 已存在。源配置/迁移未说明如何由空库走到该前置状态。
- `schema-mysql.sql` 已包含 `knowledge_base.is_deleted`、V4 新列和 `auth_refresh_token`。把该快照导入一个无 Flyway 历史的库后再让应用 baseline 到 1 并执行 V2/V4，会遇到重复加列/建表；因此它不能同时充当“最终结构快照”和“版本 1 前置 schema”。这是迁移初始化流程缺口，不等于已经确认要新增某个具体 migration。
- 源码的 `PersistenceInfrastructureIntegrationTest` 与 `Sha256BinaryMySqlIntegrationTest` 断言当前 Flyway 版本是 `4`，并断言 18 张业务表；它们提供测试预期证据，不是本次在线读取到的本机 `flyway_schema_history`。
- `Workspace/database/README.md` 顶部和 `schema-deployment-report.md` 描述“17 表/V3”；`schema-mysql.sql`、V4 迁移与测试已演进为 18 表/V4。`ddl-validation-report.md` 仍评审 17 表、31 外键、旧 UUID 设计，不能当作现行结构证明。

### 3.3 Flyway 配置与启动策略

依据 `spring-ai-qdrant-rag/src/main/resources/application.yml` 与 `pom.xml`：

- `spring.flyway.enabled: true`
- `baseline-on-migrate: true`、`baseline-version: 1`
- `validate-on-migrate: true`，`clean-disabled: true`
- 未显式配置 `locations`；Flyway 默认 classpath migration 位置包含 resources 中的 V2/V4 SQL，V3 类位于 `db.migration` 包。
- MySQL URL 默认 host/schema 为 `localhost:3306/rag`，用户名来自 `${MYSQL_USER:root}`；本报告不复述或读取密码配置。
- `pom.xml` 引入 `flyway-core` 与 `flyway-mysql`；Spring 应用启动时自动运行 Flyway。

## 4. 数据库版本、字符集与表数量

### 4.1 当前可确认范围

- `Workspace/database/schema-mysql.sql` 建立的 schema 默认字符集/排序规则为 `utf8mb4 / utf8mb4_0900_ai_ci`，所有业务表定义为 InnoDB 并采用同一默认字符集/排序规则。
- UUID 字段为 `CHAR(36) CHARACTER SET ascii COLLATE ascii_bin`；3 个摘要字段为 `BINARY(32)`：`file_object.sha256`、`document_version.source_sha256`、`chunk.content_sha256`。
- 快照 DDL 注释标记 MySQL 8.0.16+，并记载本地 MySQL 8.0.29 测试；`KnowledgeBaseMapperIntegrationTest` 源码断言版本以 `8.0.29` 开头。
- 源 DDL 共 **18 张业务表**；应用运行时另由 Flyway 创建 `flyway_schema_history`，不计入 18 张业务表。
- 以 DDL 静态统计：18 个 PK、24 个次级唯一键、20 个普通次级索引、33 个 FK、1 个 CHECK。33 个 FK 中 32 个在 `CREATE TABLE` 中，`fk_doc_active_version` 由后置 `ALTER TABLE` 添加。

### 4.2 未能确认范围

本机只读连接因无密码认证失败，未读到服务器实际版本、`rag` schema default charset/collation、已部署表/字段/索引/FK 或 Flyway 历史。上面的版本和字符集是项目快照/历史部署记录/测试断言，不应误报为本次实时元数据查询结果。

## 5. 当前 DDL 全表清单与字段/约束摘要

以下逐表摘要从 `Workspace/database/schema-mysql.sql` 静态解析；字段列出 SQL 类型、NULL 与默认值，随后列出主键、唯一键、普通索引、外键和 CHECK。此处描述仓库基准快照，不代表已在线确认的开发库。

### `user`

- 字段（13）：
  - **`id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`username`**：`VARCHAR(100) NULL`
  - **`email`**：`VARCHAR(254) NULL`
  - **`password_hash`**：`VARCHAR(255) NOT NULL`
  - **`display_name`**：`VARCHAR(150) NOT NULL`
  - **`status`**：`VARCHAR(24) NOT NULL`
  - **`force_password_change`**：`TINYINT NOT NULL DEFAULT 0`
  - **`failed_login_count`**：`INT NOT NULL DEFAULT 0`
  - **`locked_until`**：`DATETIME(3) NULL`
  - **`system_role`**：`VARCHAR(24) NULL`
  - **`created_at`**：`DATETIME(3) NOT NULL`
  - **`updated_at`**：`DATETIME(3) NOT NULL`
  - **`deleted_at`**：`DATETIME(3) NULL`
- 主键：`PRIMARY KEY(id)`
- 唯一键：`UNIQUE KEY uq_user_username(username)`；`UNIQUE KEY uq_user_email(email)`
- 普通索引：无次级普通索引
- 外键：无
- CHECK：无
- 表选项：`InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

### `tenant`

- 字段（7）：
  - **`id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`name`**：`VARCHAR(160) NOT NULL`
  - **`slug`**：`VARCHAR(100) NULL`
  - **`status`**：`VARCHAR(24) NOT NULL`
  - **`created_at`**：`DATETIME(3) NOT NULL`
  - **`updated_at`**：`DATETIME(3) NOT NULL`
  - **`deleted_at`**：`DATETIME(3) NULL`
- 主键：`PRIMARY KEY(id)`
- 唯一键：`UNIQUE KEY uq_tenant_slug(slug)`
- 普通索引：无次级普通索引
- 外键：无
- CHECK：无
- 表选项：`InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

### `tenant_member`

- 字段（11）：
  - **`id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`tenant_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`user_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`role`**：`VARCHAR(16) NOT NULL`
  - **`status`**：`VARCHAR(24) NOT NULL`
  - **`invited_by`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL`
  - **`invitation_token_hash`**：`CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL`
  - **`invitation_expires_at`**：`DATETIME(3) NULL`
  - **`joined_at`**：`DATETIME(3) NULL`
  - **`created_at`**：`DATETIME(3) NOT NULL`
  - **`updated_at`**：`DATETIME(3) NOT NULL`
- 主键：`PRIMARY KEY(id)`
- 唯一键：`UNIQUE KEY uq_tm_user_tenant(user_id,tenant_id)`；`UNIQUE KEY uq_tm_tenant_user(tenant_id,user_id)`
- 普通索引：`KEY ix_tm_user_status(user_id,status)`；`KEY ix_tm_tenant_status_role(tenant_id,status,role)`
- 外键：`CONSTRAINT fk_tm_tenant FOREIGN KEY(tenant_id) REFERENCES tenant(id) ON DELETE RESTRICT ON UPDATE RESTRICT`；``CONSTRAINT fk_tm_user FOREIGN KEY(user_id) REFERENCES `user`(id) ON DELETE RESTRICT ON UPDATE RESTRICT``；``CONSTRAINT fk_tm_invited_by FOREIGN KEY(invited_by) REFERENCES `user`(id) ON DELETE RESTRICT ON UPDATE RESTRICT``
- CHECK：无
- 表选项：`InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

### `auth_refresh_token`

- 字段（9）：
  - **`id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`user_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`family_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`token_hash`**：`CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`status`**：`VARCHAR(24) NOT NULL`
  - **`expires_at`**：`DATETIME(3) NOT NULL`
  - **`created_at`**：`DATETIME(3) NOT NULL`
  - **`last_used_at`**：`DATETIME(3) NULL`
  - **`revoked_at`**：`DATETIME(3) NULL`
- 主键：`PRIMARY KEY(id)`
- 唯一键：`UNIQUE KEY uq_art_token_hash(token_hash)`
- 普通索引：`KEY ix_art_user_status(user_id,status)`；`KEY ix_art_family(family_id)`
- 外键：``CONSTRAINT fk_art_user FOREIGN KEY(user_id) REFERENCES `user`(id) ON DELETE RESTRICT ON UPDATE RESTRICT``
- CHECK：无
- 表选项：`InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

### `embedding_profile`

- 字段（14）：
  - **`id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`scope`**：`VARCHAR(16) NOT NULL`
  - **`owner_tenant_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL`
  - **`provider`**：`VARCHAR(64) NOT NULL`
  - **`model_name`**：`VARCHAR(160) NOT NULL`
  - **`model_revision`**：`VARCHAR(160) NULL`
  - **`dimensions`**：`INT UNSIGNED NOT NULL`
  - **`distance_metric`**：`VARCHAR(24) NOT NULL`
  - **`collection_name`**：`VARCHAR(255) NOT NULL`
  - **`secret_ref`**：`VARCHAR(512) NULL`
  - **`config_snapshot`**：`JSON NULL`
  - **`status`**：`VARCHAR(24) NOT NULL`
  - **`created_at`**：`DATETIME(3) NOT NULL`
  - **`updated_at`**：`DATETIME(3) NOT NULL`
- 主键：`PRIMARY KEY(id)`
- 唯一键：`UNIQUE KEY uq_profile_collection(collection_name)`；`UNIQUE KEY uq_profile_scope_owner_id(scope,owner_tenant_id,id)`
- 普通索引：`KEY ix_profile_owner(owner_tenant_id)`
- 外键：`CONSTRAINT fk_profile_owner FOREIGN KEY(owner_tenant_id) REFERENCES tenant(id) ON DELETE RESTRICT ON UPDATE RESTRICT`
- CHECK：`CONSTRAINT ck_profile_scope_owner CHECK ((scope='SYSTEM' AND owner_tenant_id IS NULL) OR (scope='TENANT' AND owner_tenant_id IS NOT NULL))`
- 表选项：`InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

### `knowledge_base`

- 字段（11）：
  - **`id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`tenant_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`name`**：`VARCHAR(160) NOT NULL`
  - **`description`**：`VARCHAR(1000) NULL`
  - **`active_embedding_profile_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL`
  - **`status`**：`VARCHAR(24) NOT NULL`
  - **`created_by`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`created_at`**：`DATETIME(3) NOT NULL`
  - **`updated_at`**：`DATETIME(3) NOT NULL`
  - **`is_deleted`**：`TINYINT NOT NULL DEFAULT 0`
  - **`deleted_at`**：`DATETIME(3) NULL`
- 主键：`PRIMARY KEY(id)`
- 唯一键：`UNIQUE KEY uq_kb_tenant_id(tenant_id,id)`；`UNIQUE KEY uq_kb_tenant_name(tenant_id,name)`
- 普通索引：`KEY ix_kb_tenant_status_updated(tenant_id,status,updated_at)`
- 外键：`CONSTRAINT fk_kb_tenant FOREIGN KEY(tenant_id) REFERENCES tenant(id) ON DELETE RESTRICT ON UPDATE RESTRICT`；``CONSTRAINT fk_kb_creator FOREIGN KEY(created_by) REFERENCES `user`(id) ON DELETE RESTRICT ON UPDATE RESTRICT``；`CONSTRAINT fk_kb_profile FOREIGN KEY(active_embedding_profile_id) REFERENCES embedding_profile(id) ON DELETE RESTRICT ON UPDATE RESTRICT`
- CHECK：无
- 表选项：`InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

### `knowledge_base_member`

- 字段（9）：
  - **`id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`tenant_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`knowledge_base_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`user_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`role`**：`VARCHAR(32) NOT NULL`
  - **`status`**：`VARCHAR(24) NOT NULL`
  - **`created_by`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`created_at`**：`DATETIME(3) NOT NULL`
  - **`updated_at`**：`DATETIME(3) NOT NULL`
- 主键：`PRIMARY KEY(id)`
- 唯一键：`UNIQUE KEY uq_kbm_kb_user(knowledge_base_id,user_id)`
- 普通索引：`KEY ix_kbm_tenant_user(tenant_id,user_id)`；`KEY ix_kbm_user_status_kb(user_id,status,knowledge_base_id)`
- 外键：`CONSTRAINT fk_kbm_kb_tenant FOREIGN KEY(tenant_id,knowledge_base_id) REFERENCES knowledge_base(tenant_id,id) ON DELETE RESTRICT ON UPDATE RESTRICT`；`CONSTRAINT fk_kbm_tm FOREIGN KEY(tenant_id,user_id) REFERENCES tenant_member(tenant_id,user_id) ON DELETE RESTRICT ON UPDATE RESTRICT`；``CONSTRAINT fk_kbm_creator FOREIGN KEY(created_by) REFERENCES `user`(id) ON DELETE RESTRICT ON UPDATE RESTRICT``
- CHECK：无
- 表选项：`InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

### `file_object`

- 字段（11）：
  - **`id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`tenant_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`storage_key`**：`VARCHAR(512) NOT NULL`
  - **`sha256`**：`BINARY(32) NOT NULL`
  - **`byte_size`**：`BIGINT UNSIGNED NOT NULL`
  - **`media_type`**：`VARCHAR(127) NOT NULL`
  - **`storage_status`**：`VARCHAR(24) NOT NULL`
  - **`created_at`**：`DATETIME(3) NOT NULL`
  - **`updated_at`**：`DATETIME(3) NOT NULL`
  - **`delete_requested_at`**：`DATETIME(3) NULL`
  - **`deleted_at`**：`DATETIME(3) NULL`
- 主键：`PRIMARY KEY(id)`
- 唯一键：`UNIQUE KEY uq_file_tenant_id(tenant_id,id)`；`UNIQUE KEY uq_file_tenant_sha(tenant_id,sha256)`；`UNIQUE KEY uq_file_storage_key(storage_key)`
- 普通索引：`KEY ix_file_cleanup(storage_status,updated_at)`
- 外键：`CONSTRAINT fk_file_tenant FOREIGN KEY(tenant_id) REFERENCES tenant(id) ON DELETE RESTRICT ON UPDATE RESTRICT`
- CHECK：无
- 表选项：`InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

### `document`

- 字段（10）：
  - **`id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`tenant_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`knowledge_base_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`display_name`**：`VARCHAR(255) NOT NULL`
  - **`status`**：`VARCHAR(24) NOT NULL`
  - **`active_version_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL`
  - **`created_by`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`created_at`**：`DATETIME(3) NOT NULL`
  - **`updated_at`**：`DATETIME(3) NOT NULL`
  - **`deleted_at`**：`DATETIME(3) NULL`
- 主键：`PRIMARY KEY(id)`
- 唯一键：`UNIQUE KEY uq_doc_tenant_id(tenant_id,id)`；`UNIQUE KEY uq_doc_kb_id(knowledge_base_id,id)`
- 普通索引：`KEY ix_doc_kb_status_created(knowledge_base_id,status,created_at)`；`KEY ix_doc_tenant_status_deleted(tenant_id,status,deleted_at)`
- 外键：`CONSTRAINT fk_doc_kb_tenant FOREIGN KEY(tenant_id,knowledge_base_id) REFERENCES knowledge_base(tenant_id,id) ON DELETE RESTRICT ON UPDATE RESTRICT`；``CONSTRAINT fk_doc_creator FOREIGN KEY(created_by) REFERENCES `user`(id) ON DELETE RESTRICT ON UPDATE RESTRICT``；`CONSTRAINT fk_doc_active_version FOREIGN KEY(id,active_version_id) REFERENCES document_version(document_id,id) ON DELETE RESTRICT ON UPDATE RESTRICT`
- CHECK：无
- 表选项：`InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

### `document_version`

- 字段（17）：
  - **`id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`document_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`version_no`**：`INT UNSIGNED NOT NULL`
  - **`tenant_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`source_file_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`source_sha256`**：`BINARY(32) NOT NULL`
  - **`media_type`**：`VARCHAR(127) NOT NULL`
  - **`byte_size`**：`BIGINT UNSIGNED NOT NULL`
  - **`original_filename`**：`VARCHAR(255) NULL`
  - **`status`**：`VARCHAR(24) NOT NULL`
  - **`processing_config`**：`JSON NULL`
  - **`error_code`**：`VARCHAR(64) NULL`
  - **`error_message`**：`VARCHAR(1000) NULL`
  - **`created_by`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`created_at`**：`DATETIME(3) NOT NULL`
  - **`activated_at`**：`DATETIME(3) NULL`
  - **`retired_at`**：`DATETIME(3) NULL`
- 主键：`PRIMARY KEY(id)`
- 唯一键：`UNIQUE KEY uq_dv_doc_version(document_id,version_no)`；`UNIQUE KEY uq_dv_doc_id(document_id,id)`；`UNIQUE KEY uq_dv_tenant_id(tenant_id,id)`
- 普通索引：`KEY ix_dv_doc_status_created(document_id,status,created_at)`
- 外键：`CONSTRAINT fk_dv_doc_tenant FOREIGN KEY(tenant_id,document_id) REFERENCES document(tenant_id,id) ON DELETE RESTRICT ON UPDATE RESTRICT`；`CONSTRAINT fk_dv_file_tenant FOREIGN KEY(tenant_id,source_file_id) REFERENCES file_object(tenant_id,id) ON DELETE RESTRICT ON UPDATE RESTRICT`；``CONSTRAINT fk_dv_creator FOREIGN KEY(created_by) REFERENCES `user`(id) ON DELETE RESTRICT ON UPDATE RESTRICT``
- CHECK：无
- 表选项：`InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

### `processing_task`

- 字段（22）：
  - **`id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`tenant_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`resource_type`**：`VARCHAR(32) NOT NULL`
  - **`resource_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`task_type`**：`VARCHAR(32) NOT NULL`
  - **`status`**：`VARCHAR(24) NOT NULL`
  - **`stage`**：`VARCHAR(32) NULL`
  - **`priority`**：`SMALLINT NOT NULL DEFAULT 0`
  - **`available_at`**：`DATETIME(3) NOT NULL`
  - **`lease_owner`**：`VARCHAR(128) NULL`
  - **`lease_expires_at`**：`DATETIME(3) NULL`
  - **`heartbeat_at`**：`DATETIME(3) NULL`
  - **`attempt_count`**：`INT UNSIGNED NOT NULL DEFAULT 0`
  - **`max_attempts`**：`INT UNSIGNED NULL`
  - **`checkpoint`**：`JSON NULL`
  - **`error_code`**：`VARCHAR(64) NULL`
  - **`error_message`**：`VARCHAR(1000) NULL`
  - **`created_by`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL`
  - **`created_at`**：`DATETIME(3) NOT NULL`
  - **`started_at`**：`DATETIME(3) NULL`
  - **`completed_at`**：`DATETIME(3) NULL`
  - **`updated_at`**：`DATETIME(3) NOT NULL`
- 主键：`PRIMARY KEY(id)`
- 唯一键：无次级唯一键
- 普通索引：`KEY ix_task_claim(status,available_at,lease_expires_at,priority)`；`KEY ix_task_tenant_status_created(tenant_id,status,created_at)`
- 外键：`CONSTRAINT fk_task_tenant FOREIGN KEY(tenant_id) REFERENCES tenant(id) ON DELETE RESTRICT ON UPDATE RESTRICT`；``CONSTRAINT fk_task_creator FOREIGN KEY(created_by) REFERENCES `user`(id) ON DELETE RESTRICT ON UPDATE RESTRICT``
- CHECK：无
- 表选项：`InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

### `chunk`

- 字段（8）：
  - **`id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`document_version_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`chunk_index`**：`INT UNSIGNED NOT NULL`
  - **`content`**：`LONGTEXT NOT NULL`
  - **`content_sha256`**：`BINARY(32) NULL`
  - **`token_count`**：`INT UNSIGNED NULL`
  - **`metadata`**：`JSON NULL`
  - **`created_at`**：`DATETIME(3) NOT NULL`
- 主键：`PRIMARY KEY(id)`
- 唯一键：`UNIQUE KEY uq_chunk_version_index(document_version_id,chunk_index)`；`UNIQUE KEY uq_chunk_version_id(document_version_id,id)`
- 普通索引：无次级普通索引
- 外键：`CONSTRAINT fk_chunk_version FOREIGN KEY(document_version_id) REFERENCES document_version(id) ON DELETE RESTRICT ON UPDATE RESTRICT`
- CHECK：无
- 表选项：`InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

### `chunk_vector`

- 字段（7）：
  - **`chunk_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`embedding_profile_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`index_status`**：`VARCHAR(24) NOT NULL`
  - **`last_indexed_at`**：`DATETIME(3) NULL`
  - **`last_error_code`**：`VARCHAR(64) NULL`
  - **`created_at`**：`DATETIME(3) NOT NULL`
  - **`updated_at`**：`DATETIME(3) NOT NULL`
- 主键：`PRIMARY KEY(chunk_id,embedding_profile_id)`
- 唯一键：无次级唯一键
- 普通索引：`KEY ix_cv_profile_status_updated(embedding_profile_id,index_status,updated_at)`
- 外键：`CONSTRAINT fk_cv_chunk FOREIGN KEY(chunk_id) REFERENCES chunk(id) ON DELETE RESTRICT ON UPDATE RESTRICT`；`CONSTRAINT fk_cv_profile FOREIGN KEY(embedding_profile_id) REFERENCES embedding_profile(id) ON DELETE RESTRICT ON UPDATE RESTRICT`
- CHECK：无
- 表选项：`InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

### `chat_session`

- 字段（9）：
  - **`id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`tenant_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`user_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`knowledge_base_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`title`**：`VARCHAR(255) NULL`
  - **`status`**：`VARCHAR(24) NOT NULL`
  - **`created_at`**：`DATETIME(3) NOT NULL`
  - **`updated_at`**：`DATETIME(3) NOT NULL`
  - **`deleted_at`**：`DATETIME(3) NULL`
- 主键：`PRIMARY KEY(id)`
- 唯一键：无次级唯一键
- 普通索引：`KEY ix_session_tenant_user_updated(tenant_id,user_id,updated_at)`
- 外键：`CONSTRAINT fk_session_tenant FOREIGN KEY(tenant_id) REFERENCES tenant(id) ON DELETE RESTRICT ON UPDATE RESTRICT`；``CONSTRAINT fk_session_user FOREIGN KEY(user_id) REFERENCES `user`(id) ON DELETE RESTRICT ON UPDATE RESTRICT``；`CONSTRAINT fk_session_kb_tenant FOREIGN KEY(tenant_id,knowledge_base_id) REFERENCES knowledge_base(tenant_id,id) ON DELETE RESTRICT ON UPDATE RESTRICT`
- CHECK：无
- 表选项：`InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

### `chat_message`

- 字段（12）：
  - **`id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`session_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`sequence_no`**：`BIGINT UNSIGNED NOT NULL`
  - **`role`**：`VARCHAR(16) NOT NULL`
  - **`content`**：`LONGTEXT NOT NULL`
  - **`status`**：`VARCHAR(24) NOT NULL`
  - **`model_name`**：`VARCHAR(160) NULL`
  - **`token_input`**：`INT UNSIGNED NULL`
  - **`token_output`**：`INT UNSIGNED NULL`
  - **`error_code`**：`VARCHAR(64) NULL`
  - **`created_at`**：`DATETIME(3) NOT NULL`
  - **`completed_at`**：`DATETIME(3) NULL`
- 主键：`PRIMARY KEY(id)`
- 唯一键：`UNIQUE KEY uq_message_session_sequence(session_id,sequence_no)`
- 普通索引：无次级普通索引
- 外键：`CONSTRAINT fk_message_session FOREIGN KEY(session_id) REFERENCES chat_session(id) ON DELETE RESTRICT ON UPDATE RESTRICT`
- CHECK：无
- 表选项：`InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

### `citation`

- 字段（10）：
  - **`id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`message_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`rank`**：`SMALLINT UNSIGNED NOT NULL`
  - **`document_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`document_version_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`chunk_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`document_title_snapshot`**：`VARCHAR(255) NULL`
  - **`excerpt_snapshot`**：`TEXT NULL`
  - **`source_locator`**：`VARCHAR(512) NULL`
  - **`created_at`**：`DATETIME(3) NOT NULL`
- 主键：`PRIMARY KEY(id)`
- 唯一键：``UNIQUE KEY uq_citation_message_rank(message_id,`rank`)``
- 普通索引：`KEY ix_citation_doc_version(document_id,document_version_id)`；`KEY ix_citation_version_chunk(document_version_id,chunk_id)`
- 外键：`CONSTRAINT fk_citation_message FOREIGN KEY(message_id) REFERENCES chat_message(id) ON DELETE RESTRICT ON UPDATE RESTRICT`；`CONSTRAINT fk_citation_document_version FOREIGN KEY(document_id,document_version_id) REFERENCES document_version(document_id,id) ON DELETE RESTRICT ON UPDATE RESTRICT`；`CONSTRAINT fk_citation_version_chunk FOREIGN KEY(document_version_id,chunk_id) REFERENCES chunk(document_version_id,id) ON DELETE RESTRICT ON UPDATE RESTRICT`
- CHECK：无
- 表选项：`InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

### `audit_log`

- 字段（10）：
  - **`id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`tenant_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL`
  - **`actor_user_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL`
  - **`action`**：`VARCHAR(64) NOT NULL`
  - **`resource_type`**：`VARCHAR(32) NULL`
  - **`resource_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL`
  - **`trace_id`**：`VARCHAR(64) NULL`
  - **`outcome`**：`VARCHAR(16) NOT NULL`
  - **`details`**：`JSON NULL`
  - **`created_at`**：`DATETIME(3) NOT NULL`
- 主键：`PRIMARY KEY(id)`
- 唯一键：无次级唯一键
- 普通索引：`KEY ix_audit_tenant_created(tenant_id,created_at)`；`KEY ix_audit_action_created(action,created_at)`
- 外键：`CONSTRAINT fk_audit_tenant FOREIGN KEY(tenant_id) REFERENCES tenant(id) ON DELETE RESTRICT ON UPDATE RESTRICT`；``CONSTRAINT fk_audit_actor FOREIGN KEY(actor_user_id) REFERENCES `user`(id) ON DELETE RESTRICT ON UPDATE RESTRICT``
- CHECK：无
- 表选项：`InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

### `tenant_quota`

- 字段（8）：
  - **`id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`tenant_id`**：`CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL`
  - **`quota_key`**：`VARCHAR(64) NOT NULL`
  - **`limit_value`**：`BIGINT UNSIGNED NOT NULL`
  - **`used_value`**：`BIGINT UNSIGNED NOT NULL DEFAULT 0`
  - **`period_start`**：`DATETIME(3) NULL`
  - **`period_end`**：`DATETIME(3) NULL`
  - **`updated_at`**：`DATETIME(3) NOT NULL`
- 主键：`PRIMARY KEY(id)`
- 唯一键：`UNIQUE KEY uq_quota_tenant_key(tenant_id,quota_key)`
- 普通索引：无次级普通索引
- 外键：`CONSTRAINT fk_quota_tenant FOREIGN KEY(tenant_id) REFERENCES tenant(id) ON DELETE RESTRICT ON UPDATE RESTRICT`
- CHECK：无
- 表选项：`InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`


## 6. Entity / Mapper / TypeHandler 与 DDL 一致性

### 6.1 Entity 与 Mapper 逐表核对

Entity 与 Mapper 源码各 18 个，与 DDL 的 18 张业务表一一对应；非 `chunk_vector` 表使用 MyBatis-Plus `BaseMapper`，`chunk_vector` 因复合主键使用显式 SQL Mapper。除表内所列差异外，Entity 字段名称、主键类型及常规 SQL 类型均与 DDL 对应。

| 表 | Entity | Mapper | 检查结果 |
|---|---|---|---|
| `user` | `UserEntity` | `UserMapper` | DDL 字段均映射 |
| `tenant` | `TenantEntity` | `TenantMapper` | DDL 字段均映射 |
| `tenant_member` | `TenantMemberEntity` | `TenantMemberMapper` | DDL 字段均映射 |
| `auth_refresh_token` | `AuthRefreshTokenEntity` | `AuthRefreshTokenMapper` | DDL 字段均映射 |
| `embedding_profile` | `EmbeddingProfileEntity` | `EmbeddingProfileMapper` | 字段均映射；JSON 使用 `String` |
| `knowledge_base` | `KnowledgeBaseEntity` | `KnowledgeBaseMapper` | 字段均映射；`is_deleted` 通过 `@TableLogic` 映射并由删除服务同步更新 `deleted_at` |
| `knowledge_base_member` | `KnowledgeBaseMemberEntity` | `KnowledgeBaseMemberMapper` | DDL 字段均映射 |
| `file_object` | `FileObjectEntity` | `FileObjectMapper` | DDL 字段均映射；SHA 使用专用 TypeHandler |
| `document` | `DocumentEntity` | `DocumentMapper` | DDL 字段均映射 |
| `document_version` | `DocumentVersionEntity` | `DocumentVersionMapper` | DDL 字段均映射；SHA 使用专用 TypeHandler |
| `processing_task` | `ProcessingTaskEntity` | `ProcessingTaskMapper` | **DDL 的 `checkpoint JSON` 无 Entity 属性；其他列映射** |
| `chunk` | `ChunkEntity` | `ChunkMapper` | DDL 字段均映射；JSON metadata 为 `String`，SHA 使用专用 TypeHandler |
| `chunk_vector` | `ChunkVectorEntity` / `ChunkVectorKey` | `ChunkVectorMapper` | 7 个列均映射；自然主键由显式 SQL 以 `(chunk_id,embedding_profile_id)` 处理 |
| `chat_session` | `ChatSessionEntity` | `ChatSessionMapper` | DDL 字段均映射 |
| `chat_message` | `ChatMessageEntity` | `ChatMessageMapper` | DDL 字段均映射 |
| `citation` | `CitationEntity` | `CitationMapper` | DDL 字段均映射；`rank` 映射中加反引号，处理 MySQL 保留字 |
| `audit_log` | `AuditLogEntity` | `AuditLogMapper` | DDL 字段均映射；JSON details 为 `String` |
| `tenant_quota` | `TenantQuotaEntity` | `TenantQuotaMapper` | DDL 字段均映射 |

### 6.2 UUID、SHA-256、JSON 及数值类型

- **UUID：** `UuidCharTypeHandler` 使用 `UUID.toString()` 写入、`UUID.fromString()` 读取；标注 `@MappedTypes(UUID.class)` 和 JDBC `VARCHAR`。`application.yml` 配置 `mybatis-plus.type-handlers-package` 扫描 handler。DDL 的 CHAR(36) ascii_bin 与该 handler 的编码一致。`UuidCharTypeHandlerTest` 覆盖字符串绑定/反读；MySQL Mapper 测试覆盖 UUID CRUD。
- **SHA-256：** `Sha256BinaryTypeHandler` 读写原始 32 字节并验证长度；用在 FileObject、DocumentVersion、Chunk 三列 BINARY(32)。`Sha256BinaryMySqlIntegrationTest` 源码覆盖含高位字节的数据往返和区分查询。
- **JSON：** `embedding_profile.config_snapshot`、`document_version.processing_config`、`chunk.metadata`、`processing_task.checkpoint`、`audit_log.details` 在 DDL 中为 MySQL JSON。前三个实体字段及 AuditLog 字段用 Java `String` 映射，没有 JSON 专用序列化 TypeHandler；数据库仍会对写入值执行 JSON 类型约束。`processing_task.checkpoint` 还缺 Entity 字段，所以应用通用 Entity CRUD 不覆盖该值。
- **无符号数值：** `INT UNSIGNED` 对应 Java `Integer` 的若干字段（版本号、切片 token 数、任务 attempts、消息 token 数）；`BIGINT UNSIGNED` 对应 Java `Long`（文件大小、配额值）。Java 有符号类型的上界低于 MySQL unsigned 上界；当前文件大小配置远低于该边界，但配额极值和数据上界没有在源码中统一约束，应在字段最终设计时显式确认。

### 6.3 Mapper 实际使用范围

`AuditLogMapper`、`TenantQuotaMapper` 当前只有继承的通用 Mapper；主业务源码没有引用这两个 Mapper，也没有审计写入/配额计量 Service/API。表结构和 Java 映射存在，不等同于审计、配额业务已落地。其余 Mapper 在知识库、文件/文档、处理、向量状态、Chat、身份/租户业务代码中存在实际调用。

## 7. 重点业务与数据结构差异

### 7.1 FileObject 去重及引用

- DDL 使用 `UNIQUE(tenant_id,sha256)`，另有 `UNIQUE(tenant_id,id)` 供复合外键、`UNIQUE(storage_key)`，且不含 `ref_count`。
- FileObject 租户 SHA 复用：`FileObjectService.upload` 按租户/hash 查询并锁定已有行；`AVAILABLE` 时复用；并发首次上传由数据库唯一键仲裁。跨租户使用相同字节会创建独立对象。
- 引用通过 `document_version(tenant_id,source_file_id)` 组合 FK 指向 `file_object(tenant_id,id)`，不是 FileObject 上的独立引用表。清理服务检查所有 DocumentVersion 引用，不因 Document 已逻辑删除而忽略历史版本。
- FileObject 没有原始文件名列；当前结构将 `original_filename` 保存于 DocumentVersion，符合 `physical-design.md` 的“原文件名归 Document/Version”说明。旧 `logical-model.md` 的候选表定义曾列 `original_name`、`created_by`，与当前物理设计/DDL 不同，不能把旧候选当成已批准缺列。
- **重传待复核：** 文件清理完成后服务把原行置 `DELETED`，不删除 FileObject 行；唯一 hash 仍被占用，upload 对同租户相同 SHA 返回冲突。`physical-design.md`/`design-decisions.md` 要求清理完成后重新仲裁上传，但没有明确 tombstone 是否可复用。需确认期望行为，再决定只需服务逻辑重用既有行，还是需新结构迁移；本审计不选择方案。
- **事务边界差异：** `cleanupClaimed` 是 `@Transactional` 方法，在锁住 FileObject 行并检查引用后调用本地文件删除，再更新 DB。物理设计要求避免长事务中执行文件系统 I/O；当前实现与该约束有差异，应在后续一致性复核中处理。

### 7.2 DocumentVersion

当前 DDL 有 `tenant_id`、`source_file_id`、`source_sha256` 和 `UNIQUE(document_id,id)`；组合 FK 保证版本所属文档、租户和文件对象一致，另有创建者外键。Entity 映射同列；`DocumentService.createVersion` 从 Document/锁定的 FileObject 复制 tenant、hash 等数据并填充 `original_filename`。该部分与 `physical-design.md` 已确认的租户冗余字段及来源文件关系一致。

### 7.3 ProcessingTask

- DDL 任务列包含资源多态键 `resource_type/resource_id`、`task_type`、`status`/`stage`、调度 `priority/available_at`、租约 `lease_owner/lease_expires_at/heartbeat_at`、`attempt_count/max_attempts`、`checkpoint` JSON、错误摘要、创建者与生命周期时间； claim 和租户状态查询索引存在。
- Entity 少 `checkpoint`；无 `document_version_id` 直接列，文档版本任务用已确认的多态资源键表达。没有独立 `idempotency_key`，数据库不对每资源开放任务做唯一约束；代码通过先查 QUEUED/RUNNING 再插入做到应用层复用。
- 应用使用 QUEUED/RUNNING/SUCCEEDED/FAILED；失败重试回到 QUEUED，靠 `available_at` 退避。数据库没有 CHECK 限制状态/阶段值。
- 目前没有取消 API/Worker 流程，也没有专门的取消请求时间、取消原因字段；VARCHAR 状态列本身不等于取消行为已实现。取消字段是否需要仍应按已批准状态机定稿。

### 7.4 ChunkVector

`chunk_vector` 以 `(chunk_id,embedding_profile_id)` 为联合 PK，记录 `index_status`、索引时间、错误码及 created/updated 时间；索引为 `(embedding_profile_id,index_status,updated_at)`。实体字段一致，Mapper 用复合键 SQL。表无冗余 `point_id`，符合当前已确认由 chunk UUID 作为对应 Profile Collection Point ID 的决策。索引状态值未由 CHECK/ENUM 限制。

### 7.5 ChatSession、ChatMessage、Citation

- ChatSession 保存 tenant/user/KB、title、status、created/updated/deleted 时间；FK 保证 KB 与 tenant 组合一致并分别引用用户/租户，但动态成员关系仍靠服务鉴权。
- ChatMessage 保存 session、sequence、role、content、status、model、token 计数、error 和创建/完成时间；`UNIQUE(session_id,sequence_no)` 防止同一会话序号重复。
- Citation 保存消息、rank、文档/版本/切片引用及标题/摘录/定位快照；来源 FK 保证 document-version-chunk 链条一致，`UNIQUE(message_id,rank)` 保证一个消息内 rank 唯一。DDL 没有 tenant_id 或 score；当前物理设计没有确认要加这两列。检索分数用于 SSE citation 事件，不在 Citation 表/详情中持久化。
- 三类实体/Mapper 字段与 DDL 对应。现有功能尚未实现服务端会话删除、SSE 续传/去重/取消或部分回答保存；这些不是当前缺少的普通 schema 列，可否通过现有 status/sequence 实现或需新实体属于后续 Chat 生命周期决策。

### 7.6 AuditLog、TenantQuota

两表均在 DDL、Entity、Mapper 中完整存在。AuditLog 包含操作者、动作、资源、trace、结果、JSON details 和时间；TenantQuota 包含 quota key、limit/used 和周期。当前没有生产代码写 AuditLog 或读取/扣减 TenantQuota；没有证据证明配额额度/单位/周期已进入运行数据流。它们是结构预留，不代表相关业务功能已实现。

## 8. 与逻辑模型、决策和文档的差异

| 项目 | 当前实现/物理设计 | 差异和状态 |
|---|---|---|
| 实体数量 | DDL/Entity/Mapper/当前物理设计 18 张表，含 `auth_refresh_token` | `logical-model.md` 仍写 17 个逻辑实体且将 Refresh Token 表列为 PENDING；V4 已把它落为表。逻辑模型与物理设计版本不同步 |
| 数据库/迁移基线 | V2–V4，测试预期 version 4 | database README/deployment report 仍报 17 表、V3；属于文档陈旧 |
| 初始建库 | 无 V1 create migration；snapshot 为迁移后结构 | 新空库的初始化路径未闭合；需选择基线初始化约定，不能把已含 V2/V4 内容的快照再当 V1 |
| FileObject 文件名 | 当前 DDL/Entity 将文件名保存于 DocumentVersion | 与旧逻辑模型 `FileObject.original_name` 候选不同；当前物理设计明确原文件名属于 Version |
| FileObject created_by | 当前 DDL/Entity 无此列；Version 有 `created_by` | 旧逻辑模型候选包含；物理设计是否要求文件对象层保存独立上传者未作为当前字段要求，应明确是否仍需 |
| FileObject 引用计数 | 无 `ref_count`；版本引用通过组合 FK；物理决策确认不物化 | 与旧逻辑模型“ref_count 是否物化 PENDING”的历史表述不同；以较新的已确认决策为准 |
| ProcessingTask idempotency | DDL 无幂等键，实体无幂等字段；应用先查开放任务 | 旧逻辑模型列过 `idempotency_key` 唯一键候选；当前物理设计沿用多态任务模型，需确认数据库级幂等是否需要，不能把候选标成已确认 |
| ProcessingTask checkpoint | DDL JSON 存在 | 当前 Entity/业务逻辑未映射/使用；是明确的 DDL-to-code 映射缺口 |
| Citation score | 当前无 score 列；SSE 输出检索分数 | 历史 DDL 评审已明确不因旧草案添加 score；未发现需加列的已批准需求 |
| Audit/Quota 使用 | 表、实体和 Mapper 已建 | 服务层写审计、用量计量/扣减尚未落地；是功能差距，不自动等于 schema 缺列 |

依据文件：`logical-model.md` 对候选实体/字段的表述；`physical-design.md` 和 `design-decisions.md` 的更新决策；`schema-mysql.sql`、V2/V3/V4 源文件、Entity/Mapper/Service 源码。候选/PENDING 与已实现结构已在此分开表述。

## 9. 差异归类：缺失、冗余、不一致约束

### 9.1 明确映射缺失

- `processing_task.checkpoint JSON` 是当前 DDL 列，但 Entity 无属性，业务代码未读写。这是 DDL 有而 Java 无的直接差异。若要使用，优先补齐 Entity/Mapper 映射；仅此差异不要求 DB migration。
- 运行库元数据缺失：本次未认证连接本地 MySQL，无法判断部署库是否与快照字段一致、V4 是否在该库执行。

### 9.2 可能冗余或需业务约束支撑

- `tenant_member` 同时有 `(user_id,tenant_id)` 与 `(tenant_id,user_id)` 两个 UNIQUE 索引，唯一性语义相同、列顺序相反；可支持不同前缀查询，但两者是否都需保持应以实际查询计划为依据。
- `knowledge_base` 同时有 `is_deleted` 与 `deleted_at`。当前 Entity 用 `@TableLogic` 管 `is_deleted`，删除 Service 同时更新 `deleted_at`；无 DB CHECK/触发器保证两者始终一致。
- `tenant.slug` 可 NULL 且唯一；服务层必须保证新租户有 slug。MySQL UNIQUE 允许多行 NULL。
- 多个状态字段均为 VARCHAR，没有 DB CHECK 限定枚举；合法值/转移靠服务层实现和测试。
- unsigned 整数对 Java signed 类型存在上界差异，配额和其他字段的最大业务值尚未确认。

### 9.3 约束由服务层而非 DDL 保证

- Profile 的 SYSTEM/TENANT 归属可由 `ck_profile_scope_owner` 校验，但 KB 对 Profile 的跨租户引用规则不由单列 `fk_kb_profile` 保证。
- ChatSession 用户是否为 TenantMember、是否有 KB 权限依赖动态授权；外键只能保证引用目标存在和 KB 属于 tenant。
- ProcessingTask 的 `resource_type/resource_id` 多态目标无资源级 FK；依赖服务检查资源类型、租户和状态。
- FileObject 新建引用/清理依赖同一行锁和状态仲裁；普通 FK/唯一键不能单独保证完整跨文件系统一致性。

## 10. 后续迁移/结构调整需求（不含 DDL）

本次审计**没有发现可直接按已确认业务决策写成的新 V5 字段/表**。当前已有的核心业务结构与较新的物理设计大体相符。需在 V1.0 最终设计/实现排期中明确以下事项，再决定是否有结构 migration：

1. **初始化/基线方案（发布前必需）：** 明确空库从何处创建初始 schema、Flyway 应从哪个 version 起步，以及当前完整快照用于“导入+baseline”还是只作结构参考。避免无 V1 时从空库直接执行 V2，也避免在已含 V2/V4 列/表的快照上重复执行 V2/V4。这里列的是所需迁移/部署内容，不生成 SQL。
2. **Checkpoint 使用决策：** 如任务需要持久化可恢复进度，只需补 Entity 和读写逻辑，因为 JSON 列已存在；若决定不使用则明确标为预留/移除候选，是否删除列须单独批准。
3. **FileObject 删除后同 hash 重传语义：** 当前代码拒绝重传已 DELETED hash 行。确定 tombstone 是否可复用后，评估服务逻辑即可满足还是需要调整唯一键/保留结构；不预设迁移形式。
4. **Task 幂等与取消字段：** 先定任务状态机、并发去重要求和取消持久化语义。当前没有数据库唯一幂等键和专用取消时间/原因字段；旧 logical-model 中相应字段属于候选，不得直接升级为 confirmed migration。
5. **FileObject 创建者、Citation tenant/score、AuditLog/Quota 功能：** 当前物理设计/决策未要求新增这些列或表。只有决策确认业务确需后，再形成增量迁移。
6. **应用初始化与文档追平：** S1-01 已将 schema 快照明确为 V4，并记录新库导入、已有 V4 baseline 和已有 Flyway history 三种路径；文档修正不产生数据库 migration。

不建议为 Entity 映射缺口、API 功能缺失或旧文档差异直接新增数据库 migration。已执行迁移不应修改；如最终决策改变结构，应新增后续版本迁移并同步 `schema-mysql.sql` 与 `physical-design.md`。

## 11. 数据库集成测试源码覆盖

已有测试覆盖仍按源码静态梳理；S1-01 另运行了 Flyway bootstrap 与 API trace/error 定向测试。Flyway 测试只创建并清理唯一的 `s1_01_flyway_*` 隔离 schema，未连接默认 `rag` 库。

| 测试文件 | 数据库相关覆盖（从源码读取） |
|---|---|
| `persistence/PersistenceInfrastructureIntegrationTest.java` | 断言 18 张业务表、Flyway 版本 4、V2 `is_deleted` 默认值、V4 refresh token 表；User Mapper UUID CRUD、Citation/ChunkVector Mapper 基础装载 |
| `persistence/KnowledgeBaseMapperIntegrationTest.java` | 真实 MySQL 版本/库名断言；User/Tenant/KB Mapper CRUD、CHAR UUID 往返、事务回滚 |
| `persistence/UuidCharTypeHandlerTest.java` | UUID handler 字符绑定与读取（单元测试） |
| `persistence/Sha256BinaryMySqlIntegrationTest.java` | 三类 SHA 字段 BINARY(32) 往返、高位字节、摘要查询与列长度 |
| `FileObjectIntegrationTest.java` | 同租户 hash 去重、并发首次上传、跨租户隔离、DocumentVersion 引用、清理 claim/重试 |
| `FileObjectDatabaseFailureCompensationIntegrationTest.java` | 文件已发布后 DB insert/事务失败时回滚和文件补偿 |
| `DocumentVersionIntegrationTest.java` | 版本 CRUD、同文档版本编号、并发创建、活动版本约束、跨租户保护 |
| `DocumentProcessingIntegrationTest.java` | MySQL 任务/切片/索引状态、重试与门禁；Qdrant VectorStore 被替身替代 |
| `ChatRagIntegrationTest.java` | 会话/消息/Citation 持久化、来源链和检索门禁；另测真实 RAG 接口场景 |
| `KnowledgeBaseAssociationRetentionIntegrationTest.java` | KB 逻辑删除字段与相关 FK 依赖行保留 |
| `KnowledgeBaseApiIntegrationTest.java`、`KbMemberApiIntegrationTest.java`、`TenantManagementApiIntegrationTest.java`、`AuthIntegrationTest.java` | 真实 MySQL 上用户/租户/成员/授权/refresh-token 等业务流程和关系约束 |

覆盖缺口：没有发现专门断言 `processing_task.checkpoint` 的 Entity 往返、AuditLog 写入、TenantQuota 的额度扣减/周期/并发行为。S1-01 新增的隔离测试覆盖 V4 快照导入、显式 baseline=4、无历史库安全拒绝、重复启动及数据保留；它验证快照初始化，不重放 V2/V3/V4。

## 12. 尚无法从源码或本次只读审计确认

- 本轮只读查询确认本机 MySQL Server 为 8.0.29；未读取默认 `rag` schema 的历史或业务数据，也未执行其迁移。
- 当前开发库 `flyway_schema_history` 的实际记录与 V4 是否已在该实例成功执行；测试源码断言 version 4 不能代替本次运行元数据。
- 生产环境结构/版本；本次明确没有连接生产。
- JSON String 字段运行时对 MySQL JSON 的完整序列化/反序列化路径及错误处理，特别是尚未映射的 checkpoint。
- 各表运行时真实行数、空值分布、重复数据、索引选择性、实际 EXPLAIN/锁等待。
- 用户/租户软删与硬删、状态枚举、配额单位/周期/超限策略、审计保留期限等尚处于业务决策或实现未闭环的事项。
- 目标开发库与生产库的实际 `flyway_schema_history` 仍待只读核验；本轮未在目标库执行 V2/V3/V4，也未验证 V3 Java migration 在其他服务器上的兼容性。

## 13. 结论

当前仓库所描述的 V4 目标结构为 **18 张业务表**，UUID CHAR(36)、三个 SHA-256 BINARY(32)、33 个 FK 与一个 Profile CHECK。S1-01 已关闭新库路径和 V4 历史接入的实现缺口：自动 baseline 已关闭，快照导入后显式 baseline=4，并通过隔离 MySQL 验证结构摘要、Flyway history、失败拒绝/恢复及重复启动。目标开发/生产库的真实 history 尚未核验。其他 checkpoint 映射及 FileObject 生命周期问题仍按各自任务处理。

本报告的原始审计阶段未执行 SQL 或测试；后续 S1-01 验证仅在隔离 `s1_01_flyway_*` schema 上导入快照并运行 Flyway。未连接生产数据库、未连接默认 `rag` 库、未运行正式迁移或生成业务 DDL，也未输出数据库密码。目标运行库的实际 history 仍待只读核验。
