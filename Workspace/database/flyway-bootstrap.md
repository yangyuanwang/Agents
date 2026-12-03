# Flyway 初始化与 V4–V9 接入流程

## 当前迁移基线

仓库包含 V2 SQL、V3 Java、V4 SQL 与 V5–V9 增量迁移，没有 V1 建表迁移。V4 是既有数据库升级起点；`schema-mysql.sql` 是累计到 V9 的 19 张业务表当前快照，不是 V1 migration。当前快照导入新库后应 baseline 9；既有 V4 history 则应直接执行 V5–V9。应用关闭 `baseline-on-migrate`、开启 `validate-on-migrate` 并禁用 Flyway clean。

不要编辑已经执行过的 V2、V3、V4 文件。S2 增量变更通过 V5–V9 完成。

## 已有 Flyway 历史的数据库

1. 先备份目标数据库，并只读检查 `flyway_schema_history`、当前版本和表结构。
2. 如果历史有效且当前版本为 V4，直接启动应用。启动会先 validate，再依次执行 V5–V9；没有待执行迁移时不修改业务 schema。
3. 如果历史有效且版本低于 V4（例如已有 V1 baseline），由 Flyway 顺序执行尚未应用的 V2/V3/V4/V5–V9。确认数据库确实处于对应历史版本后再启动。
4. 如果 history/checksum 验证失败，停止发布并保存错误信息。不要自动执行 repair、clean、清空历史或重建数据库。

## 新建空数据库

1. 创建一个全新的空 schema；确认其中没有业务表、数据或 `flyway_schema_history`。
2. 只对该空 schema 执行 `schema-mysql.sql` 一次。文件当前目标库名为 `rag`，若目标库使用其他名称，应先准备与该库名一致的快照副本并审阅 SQL；不要直接在已有库执行。
3. 对导入后的 schema 做元数据核验：19 张业务表、V5–V9 字段/索引/约束及 V4 账号/租户字段与当前快照一致。
4. 使用与应用相同的 JDBC URL 和凭据显式创建 Flyway baseline 9。例如安装了与后端依赖版本匹配的 Flyway CLI 时，在 PowerShell 中通过环境变量传递连接信息后运行 `flyway baseline`，并将 `FLYWAY_BASELINE_VERSION` 设为 `9`、`FLYWAY_SCHEMAS` 设为目标 schema。不要把密码写入仓库或命令历史。
5. 运行 `flyway validate` 和 `flyway info`，确认 baseline 为 9、V2–V9 未被作为待执行迁移重放；随后启动应用并再次确认。

应用不会对真正空白且尚未导入快照的 schema 自动建表。若此时启动，迁移会失败并要求先按上述流程初始化；这是为了避免把未知 schema 自动标成 V9。

## 已有 V4 schema、但没有 Flyway 历史

该状态与“新建空库”分开处理，不能仅凭表名或版本文档做 baseline。

1. 停止应用迁移；备份数据库，并只读核验完整 schema 与 V4 快照，包括列类型/默认值、主键、唯一键、普通索引、外键和 CHECK。
2. 若任何对象不匹配，停止操作并查清漂移来源；不得使用 baseline、repair 或 clean 掩盖差异。
3. 只有完整核验通过后，才对该数据库显式执行 baseline 4；保留所有业务数据。
4. 执行 validate/info，再启动应用。应用应顺序执行 V5–V9，验证结构与历史数据后版本达到 9。

已有合法 Flyway V4 history 的数据库不需要重新 baseline。

## 失败处理

MySQL DDL 可能自动提交，失败迁移不一定能事务回滚。保留失败现场和 `flyway_schema_history`，记录报错 migration 及已完成的 DDL；不要清除历史或重新初始化以绕过问题。先备份并核对实际 schema。只有确认失败迁移记录、checksum 和部分 DDL 的状态后，才按该迁移的恢复方案操作；任何结构修复优先使用经审阅的后续 V5+ 增量迁移。Flyway repair 不能用来消除 schema 漂移，也不由应用自动执行。

## 验证范围

`FlywayBootstrapIntegrationTest` 使用 `S1_FLYWAY_TEST_URL`、`S1_FLYWAY_TEST_USER`、`S1_FLYWAY_TEST_PASSWORD` 指向的 MySQL 实例，创建唯一的 `s1_01_flyway_*` 测试 schema 并仅清理本测试创建的 schema。测试覆盖当前快照 baseline 9、V4 fixture baseline 4 后应用 V5–V9、重复启动、数据保留和测试资源中的失败/恢复 V10 fixture。恢复测试先确认失败语句没有改动 schema，再显式 repair 该隔离测试库；这不表示允许用 repair 掩盖实际环境漂移。测试不连接默认 `rag` 库。未提供这些变量时，MySQL 集成测试会跳过。
