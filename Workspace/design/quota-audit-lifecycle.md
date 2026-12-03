# 配额、审计与数据生命周期设计（T12）

状态：**设计草案，未实现。** 对应 DR-15、DR-16 与定稿 `FR-QUOTA-*`。额度和保留期已由 `V1.0-final-baseline.md` 定稿；本文固定键、语义、并发与账本模型，若与定稿冲突以定稿为准。

## 1. 现有基础

- `tenant_quota` 已存在：`tenant_id, quota_key, limit_value, used_value, period_start, period_end, updated_at`，唯一键 `(tenant_id, quota_key)`。
- `audit_log` 已存在：`tenant_id, actor_user_id, action, resource_type, resource_id, trace_id, outcome, details JSON, created_at`。
- 问题：`used_value` 是原位计数，无法审计、无法处理并发预留、无法表达月度周期与回滚。本设计改为"配置 + 用量 + 追加账本"三层。

## 2. 配额键与默认额度（已定稿）

| quota_key | 周期 | 含义 | 计量点 | 超限行为 |
|---|---|---|---|---|
| `KB_COUNT` | LIFETIME | 租户未删除知识库数 | KB 创建/逻辑删除 | 409 `QUOTA_EXCEEDED` |
| `DOCUMENT_COUNT` | LIFETIME | 租户未删除文档数 | 文档创建/删除 | 409 |
| `STORAGE_BYTES` | LIFETIME | 租户文件对象去重后字节数 | 上传/物理清理 | 413 |
| `MAX_FILE_BYTES` | LIFETIME | 单文件大小上限 | 上传前校验 | 413 `FILE_TOO_LARGE` |
| `EMBEDDING_TOKENS_MONTH` | 月度(UTC) | 当月 embedding token 用量 | 切片/查询/迁移 | 429/503 `QUOTA_EXCEEDED` |
| `CHAT_TOKENS_MONTH` | 月度(UTC) | 当月 Chat 输入+输出 token | 每次生成 | 429 `QUOTA_EXCEEDED` |

- 默认额度（可配置）：KB 50、文档 20,000、存储 50 GiB、单文件 50 MiB、Embedding 5,000 万 token/月、Chat 2,000 万 token/月。
- 月度周期键 `period_key = YYYY-MM`（UTC）；LIFETIME 用 `LIFETIME`。
- `MAX_FILE_BYTES` 是单次阈值，不进入累计账本，只做校验；其余五项走账本。
- 限值来源：`tenant_quota.limit_value`；为空表示不限。80%/90% 告警通知租户 OWNER/ADMIN，并按周期+阈值去重。
- `tenant_quota.used_value` 建议**弃用为只读快照或恒 0**，避免与 `tenant_usage` 双写；迁移时以账本重算回填一次。

## 3. 数据模型

`tenant_quota`（沿用，配置层）：
- 保留 `tenant_id/quota_key/limit_value/period_start/period_end`；`period_start/end` 仅对月度键有展示意义。
- 唯一键不变；调整限值写审计。

`tenant_quota_template` / `tenant_quota_template_version` / `tenant_quota_template_item`：
- 模板：`id, name, description, is_default, current_version_no, created_at, updated_at`。
- 版本：`id, template_id, version_no, status(DRAFT/PUBLISHED/ARCHIVED), note, created_by, created_at, published_at`；唯一 `(template_id, version_no)`，已发布版本不可原地修改。
- 明细：`template_version_id, quota_key, limit_value`，唯一 `(template_version_id, quota_key)`。
- 租户创建时按模板当前发布版本生成 `tenant_quota` 行，并记录 `tenant.quota_template_version_id`；之后调整模板生成新版本，不回刷存量租户（需显式操作）。

`tenant_usage`（用量层）：
| 字段 | 类型建议 | 说明 |
|---|---|---|
| id | CHAR(36) PK | |
| tenant_id | CHAR(36) NOT NULL | |
| quota_key | VARCHAR(64) NOT NULL | 六键之一（MAX_FILE_BYTES 除外） |
| period_key | VARCHAR(16) NOT NULL | `LIFETIME` 或 `YYYY-MM` |
| used_value / reserved_value | BIGINT UNSIGNED NOT NULL DEFAULT 0 | 已用/预留 |
| updated_at | DATETIME(3) NOT NULL | |
- 唯一 `(tenant_id, quota_key, period_key)`；`used_value+reserved_value <= limit` 由事务保证。

`tenant_usage_ledger`（追加账本）：
| 字段 | 类型建议 | 说明 |
|---|---|---|
| id | CHAR(36) PK | |
| tenant_id / quota_key / period_key | | |
| entry_type | VARCHAR(16) NOT NULL | RESERVE / SETTLE / RELEASE / ADJUST / EXPIRE |
| amount | BIGINT NOT NULL | 语义随类型：RESERVE 为正；SETTLE 为实际用量；RELEASE/EXPIRE 为释放量；ADJUST 可正可负 |
| reference_type / reference_id | VARCHAR(32) / CHAR(36) NULL | 如 CHAT_GENERATION、EMBEDDING_TASK、FILE_OBJECT、KB、DOCUMENT |
| idempotency_key | VARCHAR(128) NOT NULL | 唯一；`{referenceType}:{referenceId}:{entryType}` 或调用方传入 |
| expires_at | DATETIME(3) NULL | 仅 RESERVE，过期由清理任务释放 |
| created_by | CHAR(36) NULL | 手工 ADJUST 时记录管理员 |
| note | VARCHAR(500) NULL | |
| created_at | DATETIME(3) NOT NULL | |
- 唯一 `idempotency_key`；建议 `UNIQUE(reference_type, reference_id, quota_key, entry_type)` 保证同一引用的结算/释放只发生一次。
- 账本只追加，不更新不删除（合规保留期内）；重算只做派生。

`tenant_quota_alert`：
- `id, tenant_id, quota_key, period_key, threshold TINYINT (80/90), triggered_at, consumed_value, limit_value`；唯一 `(tenant_id, quota_key, period_key, threshold)`。
- 达到阈值写行并推送（站内/邮件可选）；同一周期同一阈值只触发一次；降到阈值以下再升回不重复触发，除非管理员重置。

## 4. 预留/结算流程（并发安全）

统一入口 `QuotaService.reserve/settle/release/adjust`：

1. 确定 `period_key`（LIFETIME 或当前 UTC 月）。
2. 事务内按固定顺序处理涉及的键（按 `quota_key` 字典序）并 `SELECT ... FOR UPDATE` 对应 `tenant_usage`；不存在则插入（依赖唯一键 + 重试一次）。
3. 校验 `limit_value IS NULL` 或 `used + reserved + amount <= limit`；不满足抛 `QUOTA_EXCEEDED`（含键、limit、current）。
4. 插入 RESERVE 账本（幂等键冲突视为已预留，直接返回）；`reserved_value += amount`。
5. 业务成功后 SETTLE：`reserved -= reservedAmount`，`used += actual`，插入 SETTLE；差额即释放。
6. 业务失败 RELEASE：`reserved -= amount`，插入 RELEASE。
7. 过期：扫描 `expires_at < now()` 的 RESERVE 且无对应 SETTLE/RELEASE，按幂等键插 EXPIRE 并释放；建议 Chat 30 分钟、Embedding 2 小时、迁移任务按分片 1 小时。
8. 删除类减量走 ADJUST(-n)，不得把 used 减到负；与业务删除同事务或由补偿任务重算。

各键计量：
- KB/DOCUMENT：创建前 RESERVE 1，创建成功 SETTLE 1，失败 RELEASE；删除 ADJUST -1。
- STORAGE：上传前 RESERVE 声明大小；去重命中不新增；落盘后按实际 `byte_size` SETTLE；物理清理 ADJUST -size。
- EMBEDDING：批次估算 token RESERVE，Provider 返回后 SETTLE 实际；无返回按失败 RELEASE。
- CHAT：请求前按 `max_output_tokens + 估算输入` RESERVE，流结束 SETTLE 实际；客户端断开但服务端继续生成时仍结算；失败释放差额。
- 超限时：Chat 返回 429 + 明确键与重置时间；文档处理任务置 FAILED `QUOTA_EXCEEDED`，不静默丢任务；查询类 embedding 超限可降级为"仅关键词/拒绝检索"由产品确认。

## 5. 审计

### 5.1 动作字典（建议）

- 认证：`auth.login`、`auth.login_failed`、`auth.logout`、`auth.refresh_reuse`、`auth.password_change`。
- 租户：`tenant.create/update/disable/enable`、`tenant_member.invite/role_change/remove/accept`。
- 知识库：`kb.create/update/delete`、`kb_member.change`、`kb.settings_update`、`kb.embedding_migration.start/cancel/switch/rollback`。
- 文档：`document.upload`、`document.delete`、`document.version_activate`、`document.reprocess`、`chunk.delete`、`chunk.reindex`、`processing.cancel`。
- Chat：`chat.cancel`、`chat.feedback`（可选，按量采样）。
- 评估：`evaluation_set.create/publish/archive`、`evaluation.run.start/cancel`。
- 模型：`model_profile.create/update`、`tenant.default_chat_profile_update`。
- 配额：`quota.update`、`quota.adjust`、`quota.template_update`。
- 提示词：`prompt_profile.create/publish/archive`。

字段约定：`outcome` 为 `SUCCESS/FAILURE/DENIED`；`details` 只放变更前后摘要、目标 ID、原因码；**不放密码、Token、文件内容、检索原文、密钥**。失败/拒绝也记录（登录失败、越权 403、404 非泄露场景只记资源类型不记存在性）。

### 5.2 查询与保留

- 查询：`GET /api/admin/audit-logs?tenantId=&actorId=&action=&resourceType=&from=&to=&outcome=&page=`（SYSTEM_ADMIN）；租户侧 `GET /api/tenant/audit-logs` 仅本租户且受限动作（OWNER/ADMIN）。
- 默认保留 365 天（DR-16 可配置，合规要求可覆盖）；清理任务按 `created_at` 分批删除，单批上限、低峰执行、记录清理审计（`audit.cleanup` 自身也要留痕，元审计保留更久）。
- 索引沿用 `(tenant_id,created_at)`、`(action,created_at)`；新增 `(actor_user_id,created_at)` 可选。

## 6. API（T12）

| 方法/路径 | 权限 | 说明 |
|---|---|---|
| GET `/api/tenant/quotas` | 租户 OWNER/ADMIN | 六键 + limit/used/reserved/period；只读，不提供自助申请 |
| GET `/api/tenant/usage?key=&from=&to=` | 租户 OWNER/ADMIN | 用量趋势（账本聚合） |
| GET `/api/admin/quota-templates` | SYSTEM_ADMIN | 模板列表 |
| POST/PUT `/api/admin/quota-templates` | SYSTEM_ADMIN | 创建/修改模板 |
| GET `/api/admin/tenants/{id}/quotas` | SYSTEM_ADMIN | 指定租户 |
| PUT `/api/admin/tenants/{id}/quotas/{key}` | SYSTEM_ADMIN | 调限并写审计 |
| GET `/api/admin/tenants/{id}/usage` | SYSTEM_ADMIN | 用量 |
| GET `/api/admin/audit-logs` | SYSTEM_ADMIN | 审计查询 |
| GET `/api/tenant/audit-logs` | 租户 OWNER/ADMIN | 本租户审计 |

统一 `{code,message,data,traceId}`；分页默认 20/最大 100；时间 UTC；错误码 `QUOTA_EXCEEDED`(409/429 按场景)、`QUOTA_KEY_UNKNOWN`、`QUOTA_LIMIT_INVALID`。

## 7. 数据生命周期与清理任务

| 数据 | 默认保留 | 处理 |
|---|---|---|
| Chat 会话/消息 | 30 天（Q-06 建议） | 到期逻辑删除 → 分批物理清理；citation 随消息 |
| Chat 生成事件 | 24 小时 | 到期删除，SSE 断线重放窗口同步失效 |
| 评估运行/结果 | 180 天 | 到期归档/删除；评估集与版本保留 |
| 审计日志 | 365 天 | 分批删除，元审计保留更久 |
| 旧 Embedding Collection | 切换后 7 天 | `purge_after` 到期且无引用后删除 |
| 过期预留 | 30 分钟–2 小时 | EXPIRE 释放 reserved |
| 孤儿文件 | 引用为 0 且已请求删除 | 延迟 24 小时物理删除，保留 `file_storage_release_fact` |

所有清理任务：分页/批上限、`SKIP LOCKED` 或按主键游标、失败重试告警、指标（删除量/失败量/延迟）、不与在线业务争锁；不清理未到期数据；保留期配置变更只影响未来。

租户停用（对应此前页面场景）：`tenant.status=DISABLED` 立即拒绝登录与业务 API（403/401），保留数据与配额，不触发删除；重新启用恢复；停用写审计。SYSTEM_ADMIN 可逻辑删除租户（`DELETED`+`deleted_at`），同样保留数据；物理删除与恢复不在首版范围。

## 8. 前端

- 租户设置"配额与用量"：六键卡片显示 limit/used/reserved/进度条；80%/90% 黄色/红色；月度键显示重置时间；无权限时只读。
- 管理端：租户列表 → 详情抽屉"配额"Tab，可调限；模板管理；审计日志筛选（动作、时间、结果、操作者），详情展示 diff 但不展示敏感值。
- 达到上限：上传/Chat/创建 KB 的就地错误提示包含键名、当前/上限、可操作建议（联系管理员/等待重置）。

## 9. 测试与验收

- 单元：预留/结算/释放幂等；并发同键不死锁；`used+reserved` 不越限；月度切换；ADJUST 不为负。
- 集成：并发创建 KB 只成功 limit 个；上传去重不重复计量；Chat 中断仍结算；预留过期释放；80/90 告警只一次；审计记录成功/失败/拒绝；清理任务不删未到期数据；旧集合共享引用时不清理。
- 已定稿：默认额度见第 2 节；租户不可自助调限；检索 embedding 超限直接 429，不做关键词降级；审计导出不在 V1 范围；保留期见 `FR-LIFE-02`。

## 10. 迁移与兼容

- V10+ 新增 `tenant_usage`、`tenant_usage_ledger`、`tenant_quota_template(_item)`、`tenant_quota_alert`；`tenant_quota` 保留，`used_value` 弃用。
- 上线任务：按现有 `tenant_quota.used_value` 与业务表重算一次写 ADJUST 初始化账本，之后只走账本；重算脚本需可重复执行且带 dry-run。
- 未授权前不执行任何 DDL/数据重算。
