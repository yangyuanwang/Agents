# 知识库配置、检索过滤、提示词与反馈设计

状态：**设计草案，未实现。** 覆盖路线图中"知识库设置/检索参数/元数据过滤"、Prompt 版本化和消息反馈。均为增量设计，不改变已确认架构边界。

## 1. 知识库检索设置

### 1.1 数据

给 `knowledge_base` 增加配置列（或独立 `knowledge_base_setting` 表；列更简单，首版取列）：

| 字段 | 类型建议 | 默认 | 说明 |
|---|---|---|---|
| retrieval_top_k | INT UNSIGNED | 5 | 1–20，超过按 20 |
| retrieval_score_threshold | DECIMAL(5,4) NULL | NULL | 0–1；空表示不过滤 |
| max_context_tokens | INT UNSIGNED NULL | NULL | 拼 prompt 的上下文上限；空用全局默认 |
| ~~chunk_size / chunk_overlap~~ | — | 不开放 | V1 固定 ADR-015 的 1200/150/4000，不允许 KB 覆盖；后续版本再评估 |
| default_prompt_profile_id | CHAR(36) NULL | NULL | 指向已发布版本；空用系统默认 |
| embedding_migration_lock | — | — | 不新增列，由活跃迁移推导（见 model-profile-migration.md） |

修改检索设置只影响后续请求，不回溯已有切片。切片参数在 V1 不可通过 KB 设置修改；变更处理参数要求上传新版本。

### 1.2 API

- `GET /api/knowledge-bases/{id}/settings`（KB_VIEWER+）
- `PATCH /api/knowledge-bases/{id}/settings`（KB_ADMIN+；字段可选，局部更新）
- 校验：topK 1–20、threshold 0–1、prompt 必须是本租户可见的 PUBLISHED 版本；V1 不接受 chunk_size/overlap 字段。
- 迁移冻结期间允许改设置（不影响内容），但 chunk 参数变更在冻结期拒绝，避免误导。

### 1.3 前端

知识库详情"设置"Tab：检索参数（滑杆/数字）、默认提示词选择；不展示切片参数编辑（V1 固定），保存后就地提示；无权限只读。

## 2. 元数据字段与检索过滤

### 2.1 字段定义 metadata_field_schema

| 字段 | 类型建议 | 说明 |
|---|---|---|
| id | CHAR(36) PK | |
| tenant_id / knowledge_base_id | CHAR(36) NOT NULL | 租户隔离 |
| field_key | VARCHAR(64) NOT NULL | `^[a-z][a-z0-9_]{1,63}$`，保留字禁用（tenantId/knowledgeBaseId/documentId/profileId 等） |
| display_name | VARCHAR(100) NOT NULL | |
| value_type | VARCHAR(16) NOT NULL | STRING / NUMBER / DATE / BOOLEAN / ENUM |
| enum_values | JSON NULL | ENUM 必填，最多 100 个 |
| allowed_operators | JSON NOT NULL | 如 `["eq","in","range","exists"]`，按类型限制 |
| is_filterable | TINYINT NOT NULL DEFAULT 1 | 仅 filterable 可进过滤 |
| created_at / updated_at | | |
- 唯一 `(knowledge_base_id, field_key)`；定义变更不重写历史 `chunk.metadata`；删除字段定义只停止新过滤，不删数据。

### 2.2 过滤请求

`POST /api/vector/search` 增加可选 `filters`（与现有 `knowledgeBaseId/query/topK` 兼容）：

```json
{
  "knowledgeBaseId": "...",
  "query": "...",
  "topK": 8,
  "filters": {
    "op": "and",
    "conditions": [
      {"field": "doc_type", "op": "eq", "value": "manual"},
      {"field": "year", "op": "range", "gte": 2020, "lte": 2024}
    ]
  }
}
```

规则：
- 只允许 `metadata_field_schema.is_filterable=1` 的字段与 `allowed_operators` 内的操作符；未知字段/操作符 400 `FILTER_FIELD_UNKNOWN` / `FILTER_OPERATOR_UNSUPPORTED`。
- 值类型必须匹配；`in` 最多 100 值；`and` 最多 10 条件、嵌套最多 2 层；`or` 同层最多 10。
- 服务端**始终注入** `tenantId`、`knowledgeBaseId`、`profileId` 条件，客户端不可覆盖/删除；保留字段出现在 filters 中直接 400。
- 过滤在 Qdrant payload filter 执行；结果仍经 RetrievalGate 以 `chunk_vector.index_status=INDEXED` 校验。
- 迁移期间过滤按当前 active Profile 路由，无需调用方感知。
- 审计：检索不逐条审计原文；仅记录失败/越权。

### 2.3 管理 API 与前端

- `GET/POST/PATCH/DELETE /api/knowledge-bases/{id}/metadata-fields`（KB_ADMIN+；删除仅停止可过滤）。
- 前端：设置 Tab 内"元数据字段"表格，新增字段选类型/枚举/操作符；检索面板按字段动态渲染筛选器（ENUM 下拉、DATE 日期范围、NUMBER 数值区间）。

## 3. 提示词模板

### 3.1 数据

`prompt_profile`：`id, tenant_id NULL, name, description, scenario(CHAT/EVALUATION), status(ACTIVE/ARCHIVED), latest_version_no, created_by, created_at, updated_at`；唯一 `(tenant_id,name)`（系统模板 `tenant_id NULL`）。

`prompt_profile_version`：
| 字段 | 类型建议 | 说明 |
|---|---|---|
| id | CHAR(36) PK | |
| prompt_profile_id | CHAR(36) NOT NULL | |
| version_no | INT UNSIGNED NOT NULL | 唯一 `(profile_id,version_no)` |
| status | VARCHAR(24) NOT NULL | DRAFT / PUBLISHED / ARCHIVED |
| system_prompt | TEXT NOT NULL | 模板文本 |
| variables | JSON NOT NULL | 声明的变量及默认值，如 `["context","question","history"]` |
| change_note | VARCHAR(500) NULL | |
| published_by / published_at | | |
| created_by / created_at | | |

规则：
- 已发布版本不可修改；修改 = 新建 DRAFT 版本。
- 发布时校验：模板变量必须在允许集合内（`context/question/history/kb_name/current_date`），未知变量拒绝；`context` 与 `question` 必含；长度上限 32KB。
- 同一 Profile 同时只有一个 PUBLISHED；发布新版本自动 ARCHIVED 旧版本。
- 系统内置模板 `tenant_id NULL`，任何租户只读。
- 渲染用严格替换（不用模板引擎 eval）；缺失变量用空串并记录。
- 快照：Chat 生成时保存渲染后的 system prompt 与 profile/version ID（`chat_generation.prompt_snapshot`/`prompt_version_id`）；评估保存版本 ID；保证历史可复现。

### 3.2 API

| 方法/路径 | 权限 | 说明 |
|---|---|---|
| GET `/api/prompt-profiles?scenario=` | 登录用户 | 系统 + 本租户 |
| POST `/api/prompt-profiles` | 租户 OWNER/ADMIN | 创建 Profile 与 DRAFT v1 |
| GET `/api/prompt-profiles/{id}` | 本租户 | 含版本列表 |
| POST `/api/prompt-profiles/{id}/versions` | 租户 OWNER/ADMIN | 基于某版本新建 DRAFT |
| PATCH `/api/prompt-profiles/{id}/versions/{no}` | 租户 OWNER/ADMIN | 仅 DRAFT |
| POST `/api/prompt-profiles/{id}/versions/{no}/publish` | 租户 OWNER/ADMIN | 发布 |
| POST `/api/prompt-profiles/{id}/archive` | 租户 OWNER/ADMIN | 归档；KB 引用时 409 |
| DELETE `/api/prompt-profiles/{id}` | 租户 OWNER/ADMIN | 仅无引用且非系统 |

错误码：`PROMPT_VERSION_IMMUTABLE`(409)、`PROMPT_VARIABLE_UNKNOWN`(400)、`PROMPT_IN_USE`(409)。

### 3.3 前端

设置 → "提示词"页：Profile 列表、版本时间线、DRAFT 编辑器（只读展示可用变量）、发布确认、被 KB 引用提示；Chat 可在会话设置中选择本 KB 允许的提示词（只列 PUBLISHED）。

## 4. 消息反馈

### 4.1 数据

`message_feedback`：
| 字段 | 类型建议 | 说明 |
|---|---|---|
| id | CHAR(36) PK | |
| tenant_id | CHAR(36) NOT NULL | |
| message_id | CHAR(36) NOT NULL | 仅 assistant 消息 |
| user_id | CHAR(36) NOT NULL | 反馈人 |
| rating | VARCHAR(8) NOT NULL | LIKE / DISLIKE |
| reason_code | VARCHAR(32) NULL | DISLIKE 可选：NOT_RELEVANT / WRONG / INCOMPLETE / CITATION_WRONG / OTHER |
| comment | VARCHAR(500) NULL | 不强制；不写入日志 |
| created_at / updated_at | | |
- 唯一 `(message_id, user_id)`；同一用户重复提交为更新（PUT 幂等）。
- 权限：仅会话所有者、且消息属于该会话、角色为 ASSISTANT；否则 404（不泄露）。
- 保留：随 Chat 30 天生命周期；统计只聚合不导出原文。

### 4.2 API

- `PUT /api/chat/messages/{messageId}/feedback`：`{rating, reasonCode?, comment?}`；upsert。
- `DELETE /api/chat/messages/{messageId}/feedback`：撤回。
- `GET /api/chat/messages/{messageId}/feedback`：当前用户自己的反馈。
- `GET /api/chat/feedback/stats?knowledgeBaseId=&from=&to=`（KB_ADMIN+）：LIKE/DISLIKE 数与按 reason 分布，不返回用户身份。
- 管理端可按 KB/时间看趋势；不自动用于训练；后续可"将 DISLIKE 样本加入评估集"（人工确认）。

### 4.3 前端

助手消息下方拇指图标；点击 DISLIKE 弹原因单选 + 可选备注；已选状态可撤回；提交失败恢复原状态；统计页简单表格 + 百分比，不引入图表库。

## 5. 与现有接口/代码的衔接

- 现有 `POST /api/vector/search` 请求体保持兼容，`filters` 为可选新增；前端 registry 中 `vector.search` 的 DTO 增补字段。
- Chat 服务当前从配置拼接 prompt；改为"KB 默认提示词（PUBLISHED）→ 系统默认"，渲染快照写入 `chat_generation`；SSE 契约不变。
- 评估运行使用 `prompt_version_id` 快照（见 evaluation.md），保证同一运行内一致。
- 设置/字段/提示词/反馈均走统一 envelope、UTC、分页 20/100、403/404 规则。
- 迁移冻结不影响设置读取、检索过滤、反馈提交。

## 6. 测试与验收

- 单元：过滤器白名单/类型/嵌套上限；保留字段覆盖被拒；prompt 变量校验；发布不可变；反馈 upsert 唯一。
- 集成（真实 Qdrant）：eq/in/range 过滤命中正确且租户/KB 条件不可绕过；迁移期间过滤仍走 active Profile；提示词发布后新会话使用新版本、历史快照不变；反馈只能本人/本会话；统计与原始数据一致。
- 未决：是否需要 rerank/混合检索（当前技术栈未引入，不设计为既有能力）；元数据抽取来源（上传表单/解析器）；提示词变量集合是否开放更多；反馈是否进入评估集自动化。
