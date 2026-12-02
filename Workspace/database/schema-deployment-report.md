# MySQL Schema 部署验证报告

> 历史记录：本文描述早期 17 表 / Flyway V3 阶段的本机部署，不代表当前 V4 schema/history。当前结构以 18 表 V4 快照为准；新库初始化和 V4 既有库接入步骤见 [flyway-bootstrap.md](flyway-bootstrap.md)。本文件中的执行记录保留作历史，不据此推断任一当前环境的 Flyway 历史。

## 目标与执行环境

- 目标：本机开发 MySQL `127.0.0.1:3306`，schema `rag`。
- 服务器版本：MySQL 8.0.29；执行用户 root（凭据不写入仓库）。
- 执行前 `rag` 不存在；无既有库表或业务数据。项目 Compose 仅定义 Qdrant，不包含 MySQL。
- 使用 `schema-mysql.sql`；仅执行建库和建表语句，没有 DROP/清理/迁移。

## SQL 静态检查

- DDL 包含 17 个 CREATE TABLE，全部指定 InnoDB、utf8mb4 与 utf8mb4_0900_ai_ci。
- 包含 31 个外键，ChunkVector 使用联合主键 `(chunk_id,embedding_profile_id)`，没有独立 point_id 或 ref_count；Citation 没有 score。
- Document 活动版本 FK 由建表后的 ALTER 添加。
- MySQL 8.0.29 支持草案所用 CHECK。Citation 的保留字列 `rank` 使用反引号。

## 实际执行结果

首次执行在 `citation.rank` 处因未引用 MySQL 保留字 RANK 而停止；此前 14 张空表及活动版本循环 FK 已成功创建。修正 DDL 后，对已存在的 `rag` 仅补建 Citation、AuditLog、TenantQuota；没有删除或覆盖既有对象。最终执行成功。

## 数据库元数据验证

执行后通过 information_schema 查询：

- BASE TABLE 数：17。
- REFERENTIAL_CONSTRAINTS 数：31。
- 17 张表均有 PRIMARY KEY；ChunkVector 主键包含两列（chunk_id、embedding_profile_id）。
- 所有预期 FOREIGN KEY、UNIQUE 和普通索引均已创建；CHECK `ck_profile_scope_owner` 存在。
- Document 活动版本外键 `fk_doc_active_version` 已存在。
- 未检查业务数据行为；新库当前无业务数据。

## 尚未解决的非阻断事项

- 后续 Flyway V2 为 knowledge_base 增加 `is_deleted TINYINT NOT NULL DEFAULT 0`；部署现存开发库时只执行增量 ALTER，不重建表或删除数据。`deleted_at` 保留为逻辑删除时间。

- MySQL 8.0.29 已验证该 DDL 可执行；其他 MySQL 版本未验证。
- `rank` 使用反引号引用；应用 SQL/ORM 查询也必须引用或安全映射该列。
- Profile SYSTEM/TENANT OR 归属、FileObject 同行锁协议及动态权限依赖服务层实现，DDL 单独不能保证。
- CHECK、FK 删除动作、状态枚举及原设计中其他 PENDING 的业务实现细节仍按决策文档保留。
- 本次只验证元数据结构，不代表应用实体/Mapper 已实现或 CRUD 测试通过。

## UUID 存储变更（ADR-014）

ADR-014 已将全库 UUID 列统一改为 `CHAR(36) CHARACTER SET ascii COLLATE ascii_bin`。Flyway V3 于 2026-11-26 在本机 MySQL 8.0 开发库执行成功：53 个 UUID 列转为文本，0 个 `BINARY(16)` UUID 列残留，0 个临时转换列残留；31 个外键、17 个业务表主键及 `ck_profile_scope_owner` 均已恢复。SHA256 的 3 个 `BINARY(32)` 列保持不变。

迁移前备份位于 `C:\Users\91947\AppData\Local\Temp\rag-before-uuid-char-v3.sql`。迁移执行期间遇到两个已修复问题：MySQL JDBC 索引元数据列名差异，以及 `embedding_profile` 的 CHECK 约束阻止列转换。两次失败均在数据转换完成前/过程中触发；使用 Flyway `repair` 清理失败记录后完成迁移，没有手工编辑 `flyway_schema_history`。最终 HTTP 知识库列表返回规范 UUID 字符串，Actuator health 为 UP。
