# V1.0 补充设计包（草案）

状态：**技术设计草案。不表示功能已实现，也不授权建表、执行迁移或开始编码。**

**业务结论已定稿：** [`../requirements/V1.0-final-baseline.md`](../requirements/V1.0-final-baseline.md) 是 V1.0 范围、权限、状态、接口和验收的唯一需求权威。本设计包中的“待确认/建议默认值”仅表示技术复核或实现细节，与定稿冲突时以定稿为准；不再存在等待产品拍板的 Q/DR 事项。

本目录用于补齐定稿中尚未形成字段级/接口级/页面级设计的部分。设计以当前真实代码、19 张业务表和 Accepted ADR 为基线；对定稿已给出结论的业务规则，直接按定稿实现，不得回退为“待确认”。

## 1. 状态图例

| 标记 | 含义 |
|---|---|
| 已确认 | 已由 Accepted ADR、DR 决策或 `database/design-decisions.md` 明确，可直接作为实现约束 |
| 本包建议 | 本设计按行业通用模式补出的方案，需负责人确认后才能转为正式决策 |
| 待确认 | 仍缺少产品/合规/压测输入，设计只给出接口与占位，不填假值 |
| 未实现 | 当前代码不存在，本文只描述目标设计 |

## 2. 文档导航

| 文档 | 内容 |
|---|---|
| [`decision-proposals.md`](decision-proposals.md) | Q-01/02/03/04/06/08/11/12/13、DR-16、ADR-015/016、供应商选型等待确认项的行业通用建议与影响 |
| [`evaluation.md`](evaluation.md) | RAG 评估：数据集版本、用例、运行、12 项指标、judge、快照、API、状态机、前端、验收 |
| [`dashboard.md`](dashboard.md) | Dashboard：检索/模型用量事件、聚合口径、时间桶、unavailable、缓存、API、前端、验收 |
| [`chat-lifecycle-and-sse.md`](chat-lifecycle-and-sse.md) | 会话删除、generation/event 持久化、Last-Event-ID 续传、取消、部分答案、幂等、多轮上下文、前端 |
| [`model-profile-migration.md`](model-profile-migration.md) | Chat/Embedding Profile、按 KB 路由、多 Collection、迁移状态机、冻结与墓碑、校验/回滚、旧集合清理 |
| [`quota-audit-lifecycle.md`](quota-audit-lifecycle.md) | 六类配额、模板/Usage/Ledger、预占结算释放、并发锁序、预警、审计、保留清理任务 |
| [`kb-config-prompt-feedback.md`](kb-config-prompt-feedback.md) | KB 检索配置、受控 Metadata Filter schema、Prompt Profile 不可变版本、消息 LIKE/DISLIKE 反馈 |
| [`schema-plan.md`](schema-plan.md) | 新增/变更表汇总、索引与唯一键、DDL 草案、Flyway V10+ 分组（仅设计，不执行） |

## 3. 统一设计约束（沿用现有基线）

- 后端 Spring Boot 3.5.7 + Spring AI 1.1.0 + MyBatis-Plus + Flyway + MySQL 8.0.16+；前端 Vue 3.5 + Element Plus 2；不引入新框架。
- 新增业务接口统一 ADR-010 envelope `{code,message,data,traceId}`；分页默认 20、最大 100；错误用大写业务码。
- 身份只来自 JWT Principal；tenantId 不作为请求参数；每次访问经 `AccessControlService` 重新校验租户/KB 授权；不存在/越权按现有约定返回 404/403。
- 主键 `CHAR(36) ascii_bin` UUID；时间 `DATETIME(3)` UTC；状态用 `VARCHAR` + 应用枚举；JSON 只存快照/扩展，不藏授权或高频过滤字段。
- 高并发/账务/事件类表采用追加式（append-only）+ 幂等键 + 唯一约束 + 定期对账；计数类表采用事务内条件更新 + 行锁。
- 所有异步任务（评估、迁移、清理、预占超时释放）使用 MySQL 任务/状态表 + 轮询 Worker，复用 ADR-009 模式，不引入 MQ。
- 前端不造数：接口未实现时继续用现有 pending 面板；新增页面同样区分真实数据、空数据、不可用（null）三种状态。

## 4. 待确认决策摘要

| 编号 | 待确认问题 | 建议结论（详见 decision-proposals） |
|---|---|---|
| Q-01 | 多租户用户 Refresh 会话撤销范围 | Refresh 保持用户级、设备族撤销；不因切换租户撤销其他租户会话；停用租户只拒绝以该租户为上下文的访问 |
| Q-02 | MEMBER 是否可创建 KB | 仅租户 OWNER/ADMIN 创建 KB；MEMBER 只能经 KB 授权使用 |
| Q-03 | KB_ADMIN 能否授同级角色 | 不能；KB_ADMIN 只能授 EDITOR/VIEWER，KB_ADMIN 由 OWNER/ADMIN 授予 |
| Q-04 | Document/向量/会话/Citation 删除级联 | 逻辑删除即时闭锁检索；Citation 保留快照；物理清理异步、可重试、按类型保留期 |
| Q-06 | 会话删除保留期 | 软删除 30 天后物理清理（DR-16），删除后立即不可访问 |
| Q-08 | SSE 游标超出 24h 的响应 | `410 Gone` + `EVENT_CURSOR_EXPIRED`，客户端重取会话 |
| Q-11 | Profile 迁移增量同步 | 按 DR-14 冻结内容变更 + 删除墓碑同步 A/B；不做在线增量双写 |
| Q-12 | 迁移相对退化阈值/否决项 | 已定稿：同一集合任一项下降 >3 个百分点或 MRR >0.03 阻断；发布门禁只认标准 100 条集 |
| Q-13 | 六类配额数值/预警 | 已定稿：KB 50、文档 20,000、存储 50 GiB、单文件 50 MiB、Embedding 5,000 万/月、Chat 2,000 万/月；80/90 告警 |
| DR-16 | Chat/Audit/Evaluation/旧集合保留期 | 已定稿：30/365/180/7 天；生成事件 24h、用量 90 天、账本 24 个月 |
| ADR-015/016 | 解析切片与任务租约参数 | 已同步为 Accepted；参数为 V1.0 初始基线 |
| 供应商 | Embedding/LLM 选择 | 已定稿：默认 Ollama（`nomic-embed-text` + `llama3.2`），OpenAI 可选 Profile |
| R/F 编号 | R01-R33/F01-F43 映射 | 已废止，改用 FR ID；R/F 仅历史追溯 |
| 系统管理员/KB 矩阵 | ADR-003 矩阵与 DR-06/07 | 已定稿并补充 ADR-003；SYSTEM_ADMIN 默认不读租户正文 |

## 5. 已解决的文档不一致（2026-12-03）

以下历史不同步已处理，不再是待办：

1. `database/design-decisions.md` 的 `ref_count` 已改为 V5 物化缓存语义。
2. 认证时效/密码哈希已更新为 DR-03 与 AUTH-01 的 15 分钟/30 天、Argon2id。
3. `requirements/README.md` 已明确 ChunkVector 为独立表。
4. `architecture/consistency-analysis.md` 已加历史快照说明，C1–C5 实现选择已定稿。
5. `database/README.md` 已改为以目标环境 `flyway_schema_history` 为准，本机开发库 V9。

## 6. 建议实施顺序

1. **前置**：按定稿修订接口/字段时，先做目标 MySQL、Flyway、Qdrant 多 Collection 的技术验证。
2. **S3 模型迁移**：`model-profile-migration.md` + `schema-plan.md` 中 Profile/迁移表。
3. **S4 Chat 生命周期**：`chat-lifecycle-and-sse.md`（依赖 SSE 事件表与 Chat 模型 Profile）。
4. **S6 评估与 Dashboard**：`evaluation.md`、`dashboard.md`（评估依赖 Profile 快照；Dashboard 依赖检索/用量事件）。
5. **S5 配额/审计**：`quota-audit-lifecycle.md`（依赖 Usage/Ledger 与审计写入点）。
6. **增量能力**：`kb-config-prompt-feedback.md` 可在 S4/S6 期间并行。

任务验收以 [`V1.0-final-baseline.md`](../requirements/V1.0-final-baseline.md) 和第 [`V1.0-implementation-roadmap.md`](../requirements/V1.0-implementation-roadmap.md) 的阶段划分为准；若设计细节冲突，以定稿为准。
