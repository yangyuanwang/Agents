# 数据库设计文档导航

## 当前状态

- 当前基准：V4 是既有升级起点；增量迁移为 V5–V9。`schema-mysql.sql` 是累计到 V9 的当前快照（19 张业务表），仅用于新库导入并显式 baseline 9，不是可重复执行的 Flyway migration。
- 初始化/升级步骤见 [`flyway-bootstrap.md`](flyway-bootstrap.md)；历史 V3 部署记录见 [`schema-deployment-report.md`](schema-deployment-report.md)。
- 基准结构：[`schema-mysql.sql`](schema-mysql.sql)；静态核验：[`database-current-state-audit.md`](database-current-state-audit.md)。
- UUID 存储决策：[`../decisions/ADR-014-uuid-char-storage.md`](../decisions/ADR-014-uuid-char-storage.md)。
- Flyway V3 保留现有 UUID 值并重建相关索引和外键；历史部署报告记录了 V3 实施结果。当前运行环境的实际 `flyway_schema_history` 仍需按目标环境只读核验。
- V4（AUTH-01/TEN-01/ACL-01 配套）：`user` 增加账号安全列（force_password_change/failed_login_count/locked_until/system_role）、`tenant` 增加 `slug` 唯一键、`tenant_member` 增加邀请列（invited_by/invitation_token_hash/invitation_expires_at）、新增 `auth_refresh_token` 表（refresh 令牌仅存 SHA-256 哈希）。基准 SQL 已同步。
- S2 增量迁移位于 V5–V9：V5 增加并回填 `file_object.ref_count`；V6 增加任务取消审计字段；V7 新增物理删除后的唯一 `STORAGE_BYTES` 释放事实；V8 以生成列唯一约束保证每个资源至多一个 QUEUED/RUNNING 任务；V9 增加受租约保护的持久化任务进度。迁移文件已在仓库定义；目标环境是否执行以 `flyway_schema_history` 只读核验为准（本机开发库当前为 V9），不得据文档推断测试/生产已升级。
- V1.0 定稿后的 V10–V15 增量设计见 [`../design/schema-plan.md`](../design/schema-plan.md) 与 [`../requirements/V1.0-final-baseline.md`](../requirements/V1.0-final-baseline.md) 第 7 节；尚未生成或执行 DDL。
## 权威文档（只保留三个主文档）

1.  [`logical-model.md`](logical-model.md)：17 个逻辑实体、ER
    关系、业务边界及逻辑模型决策。
2.  [`physical-design.md`](physical-design.md)：17
    个实体的字段、类型建议、主键/唯一键/复合外键/索引、状态、并发与生命周期。**当前唯一物理设计正文。**
3.  [`design-decisions.md`](design-decisions.md)：已确认决策与
    技术验证事项索引；业务 PENDING 已由 V1.0 定稿关闭，不重复维护字段表。

## 历史评审资料

以下文件仅用于追溯历史讨论，不再作为当前权威设计来源；若与三个主文档冲突，以主文档为准：

-   `logical-model-review.md`
-   `physical-design-candidate.md`
-   `physical-design-review.md`
-   `field-reviews/chunk-vector-review.md`
-   `field-reviews/file-object-review.md`

历史文件可以归档到 `archive/`，但不要直接删除；归档前确认相对链接及
AGENTS.md 规范。Codex 日常设计任务不得把历史评审稿当作独立待确认事项。

## 数据边界基线

-   MySQL 保存身份/租户/知识库授权、文档版本与任务、Chunk
    完整文本、Chat/引用、审计和配额等关系型业务事实。
-   Qdrant 保存向量及检索 Payload；向量本体不写 MySQL。
-   首版本地文件系统保存原始文件，通过 Storage abstraction 访问；API
    不暴露本地物理路径。
-   Qdrant 检索由服务端强制 tenantId + knowledgeBaseId Payload Filter。
-   Document 逻辑删除提交后立即停止检索返回其 Chunk；不能等待 Qdrant
    异步删除。
-   所有敏感读取、下载、检索和管理操作均基于可信身份重新授权。

## 决策基线

-   ADR-001 至 ADR-013 保持 Accepted 状态，见
    [`../decisions/README.md`](../decisions/README.md)。
-   已确认决策与真正未决事项见
    [`design-decisions.md`](design-decisions.md)。
-   逻辑模型见 [`logical-model.md`](logical-model.md)。
-   物理字段/关系/索引唯一正文见
    [`physical-design.md`](physical-design.md)。

## 工作规则

1.  设计阶段只修改设计文档，不修改业务代码，不生成或执行
    DDL/SQL，除非收到明确授权。
2.  不重新询问 `design-decisions.md` 中已经确认的事项。
3.  不得把历史评审稿里的旧 PENDING 覆盖当前已确认决策。
4.  每次修改物理结构，同步更新
    `physical-design.md`；若改变已确认决策，必须先走 ADR/决策变更流程。
5.  DDL 草案只在物理设计验收通过后进行；DDL 草案不等于数据库实施授权。
6.  所有 FK 删除行为、索引与数据库版本能力必须在 DDL
    阶段验证，不得在当前文档阶段伪造已验证结果。

