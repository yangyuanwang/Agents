# RAG 评估模块设计（EVAL-01/02/03）

状态：**设计草案，未实现。** 业务规则依据 `V1.0-final-baseline.md` 的 FR-EVAL 与 DR-08；阈值和相对退化规则已定稿，本文补齐数据集版本、运行、判分、API、页面与验收。

## 1. 目标与非目标

- 目标：可发布不可变的测试集版本；异步执行检索/生成评估；逐用例保留证据与错误；12 项指标可复算；区分"指标为 0"和"判分不可用"。
- 非目标：不做在线 A/B 实验平台、不做人工标注工作流、不做跨租户共享数据集、不做计费。
- 依赖：Embedding/Chat Profile 快照、`VectorService.searchKnowledgeBase`、`RetrievalGate`、Prompt Profile（见 `kb-config-prompt-feedback.md`）、`processing_task` 队列。

## 2. 数据模型（表名对齐现有基线与 API）

### 2.1 evaluation_set（逻辑数据集）

| 字段 | 类型建议 | 说明 |
|---|---|---|
| id | CHAR(36) PK | UUID |
| tenant_id | CHAR(36) NOT NULL | 冗余租户，便于隔离与索引 |
| knowledge_base_id | CHAR(36) NOT NULL | **建议新增**：评估集绑定 KB（用例期望文档/切片必须在同一 KB） |
| name | VARCHAR(160) NOT NULL | 名称 |
| description | VARCHAR(1000) NULL | 说明 |
| status | VARCHAR(24) NOT NULL | ACTIVE / DELETED |
| latest_version_no | INT UNSIGNED NOT NULL DEFAULT 0 | 最新版本号缓存 |
| created_by / created_at / updated_at | 现有规范 | |
| deleted_at | DATETIME(3) NULL | 逻辑删除 |

唯一键：`UNIQUE(tenant_id, knowledge_base_id, name)`（建议，避免同名混淆）；复合 FK `(tenant_id,knowledge_base_id)` → `knowledge_base(tenant_id,id)`。

### 2.2 evaluation_set_version（不可变版本）

| 字段 | 类型建议 | 说明 |
|---|---|---|
| id | CHAR(36) PK | |
| set_id | CHAR(36) NOT NULL | FK evaluation_set |
| version_no | INT UNSIGNED NOT NULL | 从 1 递增 |
| status | VARCHAR(24) NOT NULL | DRAFT / PUBLISHED / ARCHIVED |
| case_count | INT UNSIGNED NOT NULL DEFAULT 0 | 发布时固化 |
| created_by / created_at | | |
| published_at / archived_at | DATETIME(3) NULL | |

唯一键 `UNIQUE(set_id,version_no)`；发布后禁止改 case，只能新建 DRAFT 版本。

### 2.3 evaluation_case（属于某个版本）

| 字段 | 类型建议 | 说明 |
|---|---|---|
| id | CHAR(36) PK | |
| set_version_id | CHAR(36) NOT NULL | FK |
| case_no | INT UNSIGNED NOT NULL | 版本内序号 |
| category | VARCHAR(32) NOT NULL | FACT / MULTI_CHUNK / CONDITION / PARAPHRASE / NO_ANSWER / CROSS_DOC（Q-12 六类） |
| question | VARCHAR(4000) NOT NULL | |
| reference_answer | TEXT NULL | 无答案用例为空 |
| expected_document_ids | JSON NULL | UUID 数组 |
| expected_chunk_ids | JSON NULL | UUID 数组；与文档至少一项用于 Recall |
| weight | DECIMAL(6,3) NOT NULL DEFAULT 1 | 默认等权 |
| created_at | DATETIME(3) NOT NULL | |

唯一键 `UNIQUE(set_version_id,case_no)`；`question` 1..4000 字符；`NO_ANSWER` 用例允许期望为空，但必须显式标记。

### 2.4 evaluation_run（一次执行）

| 字段 | 类型建议 | 说明 |
|---|---|---|
| id | CHAR(36) PK | |
| tenant_id / knowledge_base_id | CHAR(36) NOT NULL | 冗余隔离 |
| set_version_id | CHAR(36) NOT NULL | 固定版本 |
| status | VARCHAR(24) NOT NULL | QUEUED/RUNNING/COMPLETED/FAILED/CANCELLED |
| top_k | INT UNSIGNED NOT NULL | 1..100 |
| retrieval_config | JSON NOT NULL | 固定检索参数（score 阈值、filter 快照） |
| profile_snapshot | JSON NOT NULL | KB 当时 embedding profile + chat profile + dimensions |
| prompt_version_id | CHAR(36) NULL | 固定 Prompt 版本 |
| judge_snapshot | JSON NOT NULL | judge provider/model/revision/prompt 版本/temperature |
| metrics | JSON NULL | 聚合指标与 available/sampleCount |
| judge_status | VARCHAR(24) NULL | AVAILABLE / PARTIAL / UNAVAILABLE |
| total_cases / completed_cases / failed_cases | INT UNSIGNED | 进度 |
| error_code / error_message | VARCHAR(64/1000) | 基础设施失败原因 |
| idempotency_key | VARCHAR(128) NULL | `UNIQUE(tenant_id,idempotency_key)`；重复提交返回同一 run |
| created_by / created_at / started_at / completed_at / updated_at | | |

### 2.5 evaluation_case_result（逐用例结果）

| 字段 | 类型建议 | 说明 |
|---|---|---|
| id | CHAR(36) PK | |
| run_id / case_id | CHAR(36) NOT NULL | `UNIQUE(run_id,case_id)` |
| status | VARCHAR(24) NOT NULL | PENDING/RUNNING/COMPLETED/FAILED/UNAVAILABLE |
| retrieved | JSON NULL | topK 的 documentId/chunkId/score/rank（脱敏后） |
| answer_text | LONGTEXT NULL | 生成答案；仅检索评估时为空 |
| citations | JSON NULL | 引用快照（document/version/chunk/rank） |
| metrics | JSON NULL | 本用例 Recall/Precision/MRR/Judge 分数 |
| judge_raw | JSON NULL | 判分理由/证据，长度限制，便于复核 |
| error_code / error_message | | 单用例错误，不拖垮整次运行 |
| latency_ms / token_input / token_output | INT UNSIGNED NULL | |

`judge_raw` 可能含模型输出，只对 KB_VIEWER+ 返回，且不写日志。

## 3. 状态机

```
DRAFT --publish--> PUBLISHED --archive--> ARCHIVED
  ^                    |
  |-- 新建 DRAFT 版本 --|（已发布版本不可回退）

RUN: QUEUED -> RUNNING -> COMPLETED | FAILED | CANCELLED
CASE_RESULT: PENDING -> RUNNING -> COMPLETED | FAILED | UNAVAILABLE
```

- 已发布版本不可修改；PATCH 仅允许名称/描述，且不改已发布版本。
- 运行中取消：`cancel_requested`，Worker 在用例边界停止，未执行用例置 `CANCELLED`；已产生结果的用例保留。
- 单用例失败重试最多 2 次（Q-12）；判分不可用标记 UNAVAILABLE，不伪造 0 分。
- 同一 `set_version_id + top_k + profile_snapshot + judge_snapshot` 的重复提交可用 Idempotency-Key 去重；没有 key 时允许重复运行。

## 4. 指标与算法

### 4.1 检索指标（自动计算）

- Recall@K = 命中期望文档/切片数 ÷ 期望总数，按用例求宏平均；期望为空时该用例不参与。
- Precision@K = 命中数 ÷ K（返回不足 K 时仍除以 K，保持口径固定）。
- MRR@10 = 首个相关结果排名倒数；无命中为 0。
- 期望集合同时给 document 与 chunk 时，按 chunk 优先（更严格）；文档级命中仅用于文档期望。

### 4.2 生成/引用指标（LLM-as-judge + 规则）

| 指标 | 计算口径 |
|---|---|
| Faithfulness | 答案陈述中被引用片段支持的比例（judge 逐句判定） |
| Answer Relevance | 答案与问题的语义相关度（judge 0..1） |
| Answer Correctness | 与参考答案的一致度（judge 0..1；无参考答案时该用例不可用） |
| Citation Precision | 引用中真正支持对应陈述的比例 |
| Citation Recall | 答案中需要引用的陈述被引用覆盖的比例 |
| 无答案拒答率 | NO_ANSWER 用例中正确拒答数 ÷ NO_ANSWER 用例数 |
| 有答案误拒答率 | 可回答用例中被拒答数 ÷ 可回答用例数 |
| 响应耗时/Token | 逐用例记录，聚合均值/P95；不设硬阈值 |

### 4.3 聚合与阈值

- 每个指标输出 `{value, available, sampleCount, threshold, pass}`；`available=false` 时 `value=null`，页面显示"不可用"，绝不显示 0。
- 初始阈值取 DR-08（Recall@5≥75% 等 12 项）；阈值放配置/报告中，不写死在代码。
- 不设"至少 20 例整体通过"规则；逐项判定，允许部分指标 unavailable。
- 迁移对比：以同一评估集版本的基线 run 为参照；任一项比率指标下降超过 3 个百分点或 MRR 下降超过 0.03 视为退化，阻断迁移/发布。发布门禁只认标准 100 条版本。

## 5. 运行流程

1. `POST /api/evaluations` 校验权限、冻结版本/Profile/Prompt/judge 快照，事务内创建 `evaluation_run(QUEUED)` + `processing_task(EVALUATION_RUN)`。
2. Worker 领取任务：逐用例执行检索（复用 `VectorService.searchKnowledgeBase` + `RetrievalGate`）；需要生成时调用 ChatModel；需要判分时调用 judge。
3. 每完成一个用例写 `evaluation_case_result`，更新 run 进度；单用例异常记 FAILED/UNAVAILABLE，继续下一个。
4. 全部用例终态后计算聚合指标，写 `metrics`，run 置 COMPLETED/FAILED；释放 Token 预占并结算实际用量（见配额设计）。
5. 取消：设置 `cancel_requested`，Worker 在用例边界停止；run 置 CANCELLED。
6. Token 用量写入 `chat_usage_event`（source=EVALUATION），并进入 CHAT_TOKENS_MONTH 账本。

并发限制：同一 KB 同时只允许 1 个 RUNNING 评估（建议），避免挤占 Chat/Embedding 额度；不同 KB 可并行但受全局 Worker 并发限制。

## 6. API 契约（envelope）

| 方法/路径 | 权限 | 说明 |
|---|---|---|
| GET `/api/evaluation-sets?knowledgeBaseId=&page=&size=` | KB_VIEWER+ | 分页；只返回本租户本 KB |
| POST `/api/evaluation-sets` | KB_EDITOR+ | `{knowledgeBaseId,name,description?}`；创建 set + 首个 DRAFT 版本 |
| GET `/api/evaluation-sets/{id}` | KB_VIEWER+ | 含最新版本摘要 |
| PATCH `/api/evaluation-sets/{id}` | KB_ADMIN+ | 仅 name/description；不改已发布版本 |
| DELETE `/api/evaluation-sets/{id}` | KB_ADMIN+ | 逻辑删除；已发布版本保留供历史 run 引用 |
| GET `/api/evaluation-sets/{id}/versions` | KB_VIEWER+ | 版本列表 |
| POST `/api/evaluation-sets/{id}/versions` | KB_EDITOR+ | 从最新 PUBLISHED 复制为新 DRAFT |
| POST `/api/evaluation-sets/{id}/versions/{versionNo}/publish` | KB_ADMIN+ | 校验 ≥1 case；固化 case_count；置 PUBLISHED |
| GET `/api/evaluation-sets/{id}/versions/{versionNo}/cases?page=&size=` | KB_VIEWER+ | 用例分页 |
| POST `/api/evaluation-sets/{id}/versions/{versionNo}/cases` | KB_EDITOR+ | 单条或批量；仅 DRAFT 版本 |
| PATCH/DELETE `/api/evaluation-sets/{id}/versions/{versionNo}/cases/{caseId}` | KB_EDITOR+ | 仅 DRAFT 版本 |
| POST `/api/evaluations` | KB_EDITOR+ | `{setId,versionNo,topK,judgeProfileId?}`；`Idempotency-Key` 可选；202 返回 runId |
| GET `/api/evaluations?setId=&page=&size=` | KB_VIEWER+ | 历史列表 |
| GET `/api/evaluations/{id}` | KB_VIEWER+ | 运行摘要 + 指标 |
| GET `/api/evaluations/{id}/cases?page=&size=` | KB_VIEWER+ | 逐用例结果/证据 |
| POST `/api/evaluations/{id}/cancel` | KB_EDITOR+ | 幂等；终态返回 409 `RUN_NOT_CANCELLABLE` |

错误码建议：`EVAL_SET_NOT_FOUND`(404)、`EVAL_VERSION_IMMUTABLE`(409)、`EVAL_CASE_INVALID`(400)、`EVAL_RUN_ACTIVE`(409)、`JUDGE_UNAVAILABLE`(在结果中标记，不返回 5xx)、`RUN_NOT_CANCELLABLE`(409)。

## 7. 前端（EvaluationView 重做）

- 顶部：KB 选择 + 数据集选择 + 版本选择（PUBLISHED 默认）+ "新建数据集"按钮。
- Tab 1 用例：表格列 `# / 类别 / 问题 / 参考答案 / 期望来源 / 权重 / 操作`；DRAFT 可增删改，PUBLISHED 只读；期望来源用文档/切片选择器（调用现有文档/切片列表接口）。
- Tab 2 运行：`开始评估` 弹窗（topK、judge 模型、是否生成答案）；运行列表列 `状态 / 进度 / 指标摘要 / 创建人 / 时间 / 操作（查看/取消）`。
- 报告抽屉：12 个指标卡（含 threshold、pass、sampleCount、unavailable）；逐用例表可展开看 retrieved/answer/citation/judge 理由；"复制指标 JSON"用于复算。
- 空态/错误态：无数据集、无 PUBLISHED 版本、KB 无权限、接口 pending 分别提示；不伪造指标。
- 对比视图（建议二期）：同一 set 两次 run 的指标并排 + 相对变化。

## 8. 权限、保留与审计

- 读取：KB_VIEWER+；写入/发布/运行：KB_EDITOR+；删除：KB_ADMIN+；租户 OWNER/ADMIN 直通。
- 保留：run 与 case result 默认 180 天（DR-16）；set 逻辑删除后历史 run 仍可读，除非 run 过期。
- 审计：创建/发布/删除/运行/取消写 `audit_log`（action：`EVAL_SET_CREATE/PUBLISH/DELETE`、`EVAL_RUN_START/CANCEL`），记录 operator、tenant、kb、runId，不含问题/答案正文。
- Token 配额：运行前预占（按 case 数 × 估算），结束后按实际 usage 结算；判分不可用不扣生成 token。

## 9. 测试与验收

- 单元：Recall/Precision/MRR 人工构造排名；阈值 pass/fail；不可用不算 0；权重聚合；状态机非法转移。
- 集成：真实 MySQL；小规模真实 Qdrant/Ollama（3–5 用例）跑通检索+生成+judge；judge 不可用；取消；幂等；跨租户 404/403；发布后不可改。
- 验收：Q-12 的 100 样本模板可导入；12 项指标逐项可复算；不设 20 例整体门槛；迁移对比可输出相对变化；180 天清理任务可重试。
- 已定稿：相对退化阈值见 4.3；评估集不跨 KB 复用；judge provider 作为部署配置，租户不可自定义。技术待验证：judge 成本与可用性。
