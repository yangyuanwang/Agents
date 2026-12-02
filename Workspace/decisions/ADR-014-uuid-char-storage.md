# ADR-014：MySQL UUID 使用 CHAR(36) 存储

- 状态：Accepted
- 日期：2026-11-26
- Supersedes：数据库物理设计中 UUID 使用 `BINARY(16)` 的实现约定

## 背景

开发时需要在 MySQL 客户端直接查看 UUID。`BINARY(16)` 在常见表格视图中会显示为不可读字符，需要额外使用 `BIN_TO_UUID` 查询。

## 决策

所有 MySQL UUID 主键和引用列统一使用 `CHAR(36) CHARACTER SET ascii COLLATE ascii_bin`，保存规范小写 RFC 4122 UUID 文本。Java 继续使用 `java.util.UUID`，由 MyBatis TypeHandler 在 UUID 与规范文本之间转换。SHA-256 仍使用 `BINARY(32)`，不受本决策影响。Qdrant Point ID 仍为同一 UUID 的标准字符串形式。

## 影响

- Flyway 增量迁移将现有 `BINARY(16)` 值转换为 UUID 文本，并重建相关主键、索引和外键；迁移保留行数据。
- UUID 索引和外键占用空间会增加；数据库客户端可直接显示 UUID。
- 数据库 UUID 查询参数使用标准 UUID 字符串，不再使用 `UUID_TO_BIN` / `BIN_TO_UUID`。
- 已部署环境应先备份，再应用迁移；不能只修改实体或单独更改某张表。
