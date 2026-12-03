# 待确认决策建议（历史建议稿）

状态：**历史建议稿。** 2026-12-03 起，以下建议的有效结论已被 [`../requirements/V1.0-final-baseline.md`](../requirements/V1.0-final-baseline.md) 采纳或替代；本文仅保留推导过程，不再作为待确认清单。与定稿冲突处，以定稿为准。

## 0. 汇总

| 编号 | 建议一句话 | 是否阻塞开发 |
|---|---|---|
| Q-01 | Refresh 维持用户级设备族，不因租户切换跨租户撤销 | 不阻塞 P1；影响认证收尾 |
| Q-02 | 仅租户 OWNER/ADMIN 创建 KB | 不阻塞，当前实现即如此 |
| Q-03 | KB_ADMIN 不得授予/撤销 KB_ADMIN | 不阻塞，需补一条权限校验 |
| Q-04 | 逻辑删除即时闭锁检索，Citation 留快照，物理清理异步 | 阻塞生命周期实现 |
| Q-06 | 会话软删除 30 天后物理清理 | 阻塞会话删除接口文案 |
| Q-08 | 超期游标返回 410 + EVENT_CURSOR_EXPIRED | 不阻塞，补错误码即可 |
| Q-11 | 冻结内容变更 + 删除墓碑，不做在线增量双写 | 阻塞迁移实现 |
| Q-12 | 相对退化先报告不判失败，阈值待基线确定 | 不阻塞运行，阻塞"质量验收" |
| Q-13 | 数值与预警由产品填模板，设计不设死值 | 阻塞配额上线，不阻塞表/API |
| DR-16 | 30/365/180/7 天可配置，合规核查后生效 | 阻塞清理任务默认值 |
| ADR-015/016 | 给出复核用例与验收口径 | 已定稿并转 Accepted，不阻塞开发 |
| 供应商 | adapter 化；V1 默认 Ollama，OpenAI 可切换 | 不阻塞 |
| R/F | 无原文，继续待核对 | 不阻塞 |
| ADR-003 | 文档状态与 DR-06/07 实现不同步，建议修订说明 | 不阻塞 |

## 1. Q-01 多租户用户 Refresh 会话撤销范围

**现状**：Refresh Token 为用户级、不绑定 tenant；登录/刷新不隐式切租户；停用租户仅拒绝该租户上下文访问。

**行业通用做法**：Refresh Token 代表"设备会话"，不是"租户会话"；租户切换只换发 access token。风险控制靠：设备族撤销、改密全撤销、用户禁用全撤销、重用检测撤销整族。

**建议**：维持现状并明确为规则——切换租户不撤销其他租户会话；停用某租户不撤销用户级 refresh（用户仍可进入其他 ACTIVE 租户）；刷新时必须能解析出一个 ACTIVE 租户上下文，否则拒绝且不消耗令牌。只有用户禁用、改密、主动登出全部设备、refresh 重用才撤销。

**确认后更新**：`decision-register` Q-01 行；`V1.0-interface-and-trace` AUTH-02 的"多租户会话撤销范围待决"改为已定；ADR-002 PENDING 说明。

## 2. Q-02 MEMBER 创建知识库

**行业通用做法**：工作区成员默认不能创建共享资源；创建权属于工作区 OWNER/ADMIN，或由管理员显式授予"创建者"角色。

**建议**：仅租户 OWNER/ADMIN 可创建 KB；MEMBER 只能通过 KnowledgeBaseMember 授权访问已有 KB。与当前 `KnowledgeBaseController` 的实现一致，建议直接固化，不再引入 MEMBER 创建权。

**确认后更新**：Q-02 行；`V1.0-baseline` 域 3/7 的表述。

## 3. Q-03 KB_ADMIN 授予同级角色

**行业通用做法**：防提权原则——管理者不能授予等于或高于自己的角色；同级授权仅由更高层（租户 OWNER/ADMIN）执行。

**建议**：KB_ADMIN 可以授予/撤销 EDITOR/VIEWER，不能授予/撤销 KB_ADMIN；KB_ADMIN 的授予与撤销只由租户 OWNER/ADMIN 执行；不能移除最后一个 KB_ADMIN（若 KB 仍存在）。`AccessControlService` 增加 `assertCanGrantKbRole(actorRole, targetRole)`。

**确认后更新**：Q-03 行；KB 成员接口权限说明；补测试：KB_ADMIN 授同级 403。

## 4. Q-04 删除 Document/向量/会话/Citation 的级联与保留

**行业通用做法**：业务资源逻辑删除 → 立即从检索/读取路径消失 → 异步幂等物理清理；审计与引用快照按合规保留；"删除原文"不等于"删除历史引用展示"。

**建议**：
- Document 逻辑删除：`status=DELETED` + `deleted_at`，检索门禁立即拒绝；关联 Qdrant 点、Chunk、DocumentVersion 由清理任务分批处理。
- DocumentVersion：文档删除后先保留行（Citation 复合外键需要），待引用清理/保留期后再物理删除；`retired_at` 记录退役时间。
- Chunk：被 Citation 引用的保留正文；未被引用且文档删除的可物理删除。
- ChatSession：用户删除 → `DELETED`，消息/引用立即不可访问；30 天后物理清理。
- Citation：保留标题/摘录/定位快照；快照不赋予原文下载权，每次读取重验授权。
- 所有清理走 `cleanup_task`/现有 `processing_task` 模式，可重试、可对账、失败告警。

**确认后更新**：Q-04 行；`database/logical-model.md` 删除章节；生命周期任务卡。

## 5. Q-06 会话删除保留期

**建议**：软删除 30 天（DR-16 可配置），期间仅保留给审计/排障，普通接口一律 404；到期物理删除 session/message/citation。删除接口幂等：已删除再删返回 204。

**确认后更新**：Q-06 行；`chat-lifecycle-and-sse.md` 的保留策略；清理任务默认值。

## 6. Q-08 事件游标超出 24 小时保留窗口

**行业通用做法**：SSE `Last-Event-ID` 只能重放仍保留的事件；超出保留期返回明确的"不可续传"信号，客户端重新拉取完整会话。

**建议**：`GET /api/chat/generations/{id}/events` 在游标早于保留窗口时返回 `410 Gone`，body `{"code":"EVENT_CURSOR_EXPIRED","message":"事件已超出保留窗口","data":{"earliestSequence":N}}`；客户端提示"该回答已过期，无法续传"，改为重新加载会话详情。已完成生成且游标仍有效时，补齐遗漏事件后发 `done`。

**确认后更新**：Q-08 行；DR-11 接口语义；SSE 事件表设计。

## 7. Q-09 文档任务取消边界（已确认 A，补设计口径）

**建议**：
- `QUEUED`：直接置 `CANCELLED`，不执行。
- `RUNNING`：写 `cancel_requested=1`，Worker 在阶段边界检查并停止；已写入的 Chunk/向量按幂等清理，不产生新活动版本。
- 取消不是删除：Document/Version 保持原状态；旧活动版本继续可检索。
- 取消接口幂等；已完成/失败任务取消返回 409 或 200（按现有约定选 409 + `TASK_NOT_CANCELLABLE`）。

## 8. Q-10 处理配置快照完整性

**建议**：`document_version.processing_config` 在创建版本时固化：解析器版本、切片目标/重叠/上限、embedding profile id、模型名/维度、任务参数版本。运行期只读快照，不回查当前配置；补齐字段后旧版本仍按原配置复现。

## 9. Q-11 Profile 迁移增量同步

**已确认（DR-14/Q-11 A）**：新 Collection 全量重嵌、冻结文档内容变更、验证后原子切换、旧 Collection 只读 7 天。

**建议落地**：
- 迁移期间冻结 KB 的"内容写"：新增文档、上传新版本、重处理、切片重索引返回 `409 KB_MIGRATION_LOCKED`；查询/RAG/Chat 继续走旧 Profile。
- 允许删除：删除请求立即闭锁检索，同时写 `embedding_migration_tombstone`；迁移 Worker 对 A/B 两个 Collection 同步删除；切换后回滚前先补差。
- 不做在线增量双写：全量复制 + 冻结窗口 + 墓碑补偿即可满足 V1；增量水位/双写留到后续版本。
- 校验：数量对账（chunk 数 vs 目标 Collection 点数）+ 固定评估集（Q-12）+ 抽样相似度；质量阈值配置化。
- 切换：MySQL 事务更新 `knowledge_base.active_embedding_profile_id` 并写审计；旧 Profile 进入 `RETIRED`，7 天内可回滚。
- 旧集合清理：仅当无 KB 引用、无回滚窗口、无未完成清理任务时删除；共享 Profile 不能被单 KB 迁移误删。

**确认后更新**：Q-11 行；`model-profile-migration.md`；迁移任务卡验收。

## 10. Q-12 迁移相对退化阈值与否决指标

**行业通用做法**：模型/索引迁移先做绝对门槛 + 相对基线对比；相对退化阈值需要至少一个稳定基线周期，初期用"报告 + 人工评审"，避免拍脑袋硬卡。

**建议**：V1 先实现"可配置的相对退化报告"：对 Recall@5/10、MRR@10、Faithfulness、Answer Correctness、Citation Precision/Recall 逐项比较；默认仅告警，不自动阻断切换；负责人可配置某些指标为一票否决。阈值待首个基线版本产生后确定，禁止在代码中写死。

**确认后更新**：Q-12 行；评估报告页增加"相对基线"列。

## 11. Q-13 六类配额数值与预警

**已确认**：六类资源独立限制；超限只拒绝对应新增；预占/结算/释放；Token 自然月；模板 + 租户覆盖；80%/90% 为建议比例。

**建议**：
- 逻辑键固定为 `KB_COUNT`、`DOCUMENT_COUNT`、`STORAGE_BYTES`、`MAX_FILE_BYTES`、`EMBEDDING_TOKENS_MONTH`、`CHAT_TOKENS_MONTH`（与 Q-13 原文六类的对应关系需在确认时逐项核对）。
- 模板数值不设默认：系统初始化模板由产品填写；未配置时"默认拒绝新增"或"仅告警"必须显式选择，不能静默放行。
- 80%/90% 预警默认开启，通知 OWNER/ADMIN，按 `(tenant, quotaKey, period, threshold)` 去重。
- `MAX_FILE_BYTES` 单文件校验，不进累计用量；`STORAGE_BYTES` 物理删除成功才释放；`KB_COUNT`/`DOCUMENT_COUNT` 逻辑删除即释放。

**确认后更新**：DR-15 数值列；配额模板初始化脚本/管理页。

## 12. DR-16 保留策略与合规

**建议**：Chat 30 天、Audit 365 天、Evaluation 180 天、旧 Collection 7 天作为**可配置默认值**；代码只读配置，不硬编码。上线前完成数据所在地/行业合规核查；如合规要求更长/更短，改配置并记录决策，不改代码。

## 13. ADR-015/016 复核口径

**建议**：不改变 Proposed 状态，先补验收计划：
- ADR-015：用 10–20 份代表性中文工业 PDF/DOCX，检查阅读顺序、表格顺序、切片边界、Recall@5/10；参数可配置，压测报告出来后再决定是否 Accept。
- ADR-016：并发领取、租约过期、Worker 崩溃、Qdrant 不可用、重复投递、删除竞争六类故障注入；确认 at-least-once + 幂等语义。
- 验收报告写入 `Workspace/development/` 或路线图任务卡，不直接改 ADR 正文。

## 14. Embedding/LLM 供应商选型

**建议**：保留 `provider` 抽象（Ollama/OpenAI 现有配置），不在业务代码写死模型名；Embedding Profile 固化 provider/model/dimensions，Chat Profile 固化 provider/model/参数。V1 本地开发默认 Ollama；生产选型按成本、并发、数据合规单独决策。供应商密钥只存服务端 Secret 引用。

## 15. R/F 编号与 ADR-003 文档状态

- R01-R33/F01-F43：没有权威原文，继续"待核对"；任何实现不得声称满足这些编号。F43-A 已单独确认，继续按 S2-02 执行。
- ADR-003：产品边界已由 DR-06/DR-07 批准并实现；建议在 ADR-003 增加"实现说明"引用 DR-06/07，避免读者把"矩阵 PENDING"误解为未授权。ADR 状态本身不改为 Proposed/Accepted 之外的新状态。

## 16. 确认方式建议

对每项给出"同意 / 修改 / 暂缓"三选一即可；同意后由文档维护任务统一更新决策登记与相关 ADR 说明，再进入对应模块开发。未确认项在本设计包中始终标注"本包建议"，不得被代码或测试当作已批准规则。
