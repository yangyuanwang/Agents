# 模型配置与 Embedding 迁移设计（MODEL-01/S3）

状态：**设计草案，未实现。** 迁移规则依据 ADR-004/007、DR-14、Q-11（冻结内容变更、A/B 删除同步、校验后原子切换、旧集合只读 7 天）。本文件补齐 Profile、路由、迁移状态机、冻结/墓碑、回滚与清理。

## 1. 现状与目标

- 现状：仅有 `embedding_profile` 表，运行期固定使用配置的单一 `knowledge_base` Collection；指向其他 Collection 的 Profile 会被 `PROFILE_COLLECTION_UNSUPPORTED` 拒绝；无 Chat Profile、无迁移 API。
- 目标：Embedding Profile 不可变、按 KB 路由到各自 Collection；Chat 模型可由租户选择获批 Profile；迁移期间冻结内容写、允许查询/删除；校验通过后原子切换；7 天内可回滚；旧集合安全清理。

## 2. 模型 Profile

### 2.1 Embedding Profile（沿用现有表，补字段）

现有 `embedding_profile` 已含 `scope/owner_tenant_id/provider/model_name/model_revision/dimensions/distance_metric/collection_name/secret_ref/config_snapshot/status`。建议补充：

| 字段 | 类型建议 | 说明 |
|---|---|---|
| status | VARCHAR(24) | `ACTIVE / DISABLED / RETIRED / PURGED`（定稿统一用 ACTIVE，不再使用 READY） |
| retired_at | DATETIME(3) NULL | 切换后进入 RETIRED 的时间 |
| purge_after | DATETIME(3) NULL | 旧集合最早可清理时间（默认切换后 7 天） |

约束：Profile 配置不可变；`collection_name` 全局唯一；`scope=SYSTEM` 时 `owner_tenant_id` 为空，`TENANT` 时非空；首版只开放 SYSTEM 创建。密钥只存 `secret_ref`，API 不返回。

### 2.2 Chat Model Profile（新表 chat_model_profile）

| 字段 | 类型建议 | 说明 |
|---|---|---|
| id | CHAR(36) PK | |
| scope / owner_tenant_id | VARCHAR(16) / CHAR(36) NULL | 同 Embedding Profile 规则 |
| provider | VARCHAR(64) NOT NULL | ollama / openai 等 |
| model_name | VARCHAR(160) NOT NULL | |
| model_revision | VARCHAR(160) NULL | 固定版本/快照 |
| context_window | INT UNSIGNED NULL | 用于多轮上下文裁剪；空则用配置默认 |
| max_output_tokens | INT UNSIGNED NULL | |
| temperature / top_p 等 | 放 `parameters JSON` | 非密钥参数快照 |
| secret_ref | VARCHAR(512) NULL | 服务端 Secret 引用 |
| status | VARCHAR(24) NOT NULL | ACTIVE / DISABLED |
| created_at / updated_at | | |

不把 Chat 参数塞进 `embedding_profile`，避免语义混杂；统一 API 用 `kind` 做门面。

### 2.3 租户默认 Chat Profile

给 `tenant` 增加 `default_chat_profile_id CHAR(36) NULL`（FK chat_model_profile，ON DELETE RESTRICT）。Chat 请求可选 `modelProfileId`；未传用租户默认；只允许本租户可见的 SYSTEM 或 TENANT Profile。首版不开放租户创建模型，只允许选择 SYSTEM ACTIVE 的 Profile。

## 3. 检索路由（按 KB 的 Profile）

- 解析：`knowledge_base.active_embedding_profile_id` → `embedding_profile.collection_name`；检索/写入/删除都使用该 Collection。
- 缓存：`ProfileRouter` 缓存 `kbId → (profileId, collectionName, dimensions)`，TTL 30–60 秒；切换后主动失效。
- Qdrant 客户端：按 Collection 复用 `QdrantVectorStore`/`VectorStore` 实例（Map + 双重检查）；不使用全局单例 Collection。
- 检索门禁：仍以 MySQL `chunk_vector.index_status=INDEXED`（对应目标 Profile）+ RetrievalGate 为准；不同 Profile 分数不混排。
- Chat：`ChatModel` 按 Profile 解析并缓存；Profile 禁用/删除时请求返回 `MODEL_PROFILE_UNAVAILABLE`。

## 4. Embedding 迁移

### 4.1 数据模型

`embedding_migration`：

| 字段 | 类型建议 | 说明 |
|---|---|---|
| id | CHAR(36) PK | |
| tenant_id / knowledge_base_id | CHAR(36) NOT NULL | |
| source_profile_id / target_profile_id | CHAR(36) NOT NULL | 同维度；目标未绑定其他 KB 也可共享 |
| status | VARCHAR(24) NOT NULL | QUEUED/COPYING/VALIDATING/SWITCHED/COMPLETED/FAILED/CANCELLED/ROLLED_BACK |
| phase | VARCHAR(32) NULL | 细阶段：EMBED_COPY / COUNT_CHECK / QUALITY_CHECK / SWITCH |
| total_chunks / copied_chunks / failed_chunks | INT UNSIGNED | 进度 |
| validation | JSON NULL | 数量/抽样/固定集结果与阈值 |
| error_code / error_message | | |
| idempotency_key | VARCHAR(128) NULL | 防重复提交 |
| active_kb_id | CHAR(36) GENERATED ALWAYS AS (CASE WHEN status IN ('QUEUED','COPYING','VALIDATING','SWITCHED') THEN knowledge_base_id ELSE NULL END) STORED | `UNIQUE(active_kb_id)` 保证单 KB 单活跃迁移 |
| created_by / created_at / started_at / completed_at / updated_at | | |

`embedding_migration_tombstone`：`id`、`migration_id`、`chunk_id`、`document_id`、`created_at`；`UNIQUE(migration_id,chunk_id)`。迁移期间删除内容时写墓碑；Worker 复制前跳过、复制后删除目标点，切换前回放。

### 4.2 冻结规则

- 冻结范围：新增文档、上传新版本、重处理、切片重索引（内容写）→ `409 KB_MIGRATION_LOCKED`。
- 允许：查看、检索、Chat（继续走 source Profile）、删除文档/切片（立即闭锁检索 + 写墓碑 + 删 source 点）。
- 冻结通过查询活跃迁移实现，无需给 KB 加锁列；迁移开始与内容写事务竞争时，以 `active_kb_id` 唯一键 + 事务内复核为准。

### 4.3 流程

1. **创建**：校验授权（定稿：租户 OWNER/ADMIN）、目标 Profile ACTIVE、维度/距离一致、无活跃迁移；事务创建 `embedding_migration(QUEUED)` + `processing_task(EMBEDDING_MIGRATION)`。
2. **COPYING**：分页读取该 KB 所有未删除文档、未删除且 `COMPLETED` 的版本下的 chunk（含历史版本，保证切换后仍可激活）；用目标 Profile 重新 embedding；写入目标 Collection；写 `chunk_vector(target, INDEXED)`（失败记 FAILED 并可重试）。
3. **删除墓碑**：复制前查墓碑跳过；删除发生时 source 点即时删除，Worker 在目标集合删除对应点；切换前再次回放全部墓碑。
4. **VALIDATING**：数量对账（目标 INDEXED 数 vs 应迁 chunk 数）；抽样向量可用性；固定评估集对比（见 `evaluation.md`，允许 `profileOverride=target`）；相对退化阈值待 Q-12。
5. **SWITCHED**：MySQL 事务更新 `knowledge_base.active_embedding_profile_id=target`，写审计；`ProfileRouter` 失效缓存；生成切流。
6. **COMPLETED**：source Profile 置 RETIRED，`retired_at=now`，`purge_after=now+7d`（可配置）；旧 Collection 只读保留。
7. **失败/取消**：FAILED/CANCELLED；目标 Collection 异步清理；KB 仍指向 source；清理任务可重试。

### 4.4 回滚（7 天内）

- 前置：source Profile 未 PURGED、KB 当前仍指向 target、无并发迁移。
- 回滚会重新冻结内容写；对比切流后变更的 chunk（`updated_at/created_at > switched_at`），将差异重新 embedding 到 source Collection，回放墓碑；数量校验后事务切回 source；target 置 RETIRED（7 天后清理）；迁移置 ROLLED_BACK。
- 回滚是"补差后切回"，不是直接改指针；不允许回到过期索引（Q-11）。

### 4.5 旧集合清理

清理任务条件：Profile `status=RETIRED` 且 `purge_after<=now`；无任何 KB 引用；无活跃迁移/回滚引用；无未完成墓碑；共享 Profile 需所有引用 KB 均已迁走。满足后删除 Qdrant Collection，清理对应 `chunk_vector` 行（或保留审计后分批删），Profile 置 PURGED。失败重试并告警，不恢复检索可见性。

## 5. API

| 方法/路径 | 权限 | 说明 |
|---|---|---|
| GET `/api/model-profiles?kind=EMBEDDING\|CHAT` | 登录用户 | 返回 ACTIVE 的 SYSTEM + 本租户 TENANT；不返回 secret |
| POST `/api/admin/model-profiles` | SYSTEM_ADMIN | 创建 SYSTEM Profile（首版只开放 SYSTEM） |
| PATCH `/api/admin/model-profiles/{id}` | SYSTEM_ADMIN | 仅状态/展示名；配置不可变 |
| PUT `/api/tenant/default-chat-profile` | 租户 OWNER/ADMIN | `{profileId}`；校验可见/ACTIVE |
| POST `/api/knowledge-bases/{id}/embedding-migrations` | 租户 OWNER/ADMIN | `{targetProfileId,idempotencyKey?}`；202 返回 migrationId |
| GET `/api/knowledge-bases/{id}/embedding-migrations?page=&size=` | KB_ADMIN+ | 历史 |
| GET `/api/knowledge-bases/{id}/embedding-migrations/{migrationId}` | KB_ADMIN+ | 进度/校验结果 |
| POST `/api/knowledge-bases/{id}/embedding-migrations/{migrationId}/cancel` | 租户 OWNER/ADMIN | 仅 QUEUED/COPYING |
| POST `/api/knowledge-bases/{id}/embedding-migrations/{migrationId}/rollback` | 租户 OWNER/ADMIN | 7 天内；重新冻结 |

错误码：`PROFILE_DIMENSION_MISMATCH`(400)、`PROFILE_COLLECTION_UNSUPPORTED`(400)、`KB_MIGRATION_LOCKED`(409)、`MIGRATION_ALREADY_ACTIVE`(409)、`MIGRATION_NOT_CANCELLABLE`(409)、`ROLLBACK_WINDOW_EXPIRED`(409)、`MODEL_PROFILE_UNAVAILABLE`(503/409)。

## 6. 前端

- 知识库页：KB 卡片显示当前 Embedding Profile（名称/模型/维度/集合），"迁移"按钮打开向导：选择目标 Profile → 显示冻结影响与预计 chunk 数 → 确认 → 进度抽屉（阶段、已复制/总数、失败数、校验指标）→ 成功后显示"7 天内可回滚"。
- 迁移中：KB 页顶部黄色横幅"迁移中：内容写入已冻结，查询与删除可用"；禁用上传/重处理/重索引按钮；删除仍可用。
- 回滚：迁移详情页按钮 + 二次确认（说明会重新冻结并补差）；显示剩余回滚天数。
- 管理页：模型 Profile 列表（SYSTEM）+ 租户默认 Chat 模型选择（OWNER/ADMIN）。
- 错误态：409 显示明确原因；403/404 不暴露其他租户。

## 7. 测试与验收

- 单元：维度校验；状态机非法转移；冻结判定；墓碑去重；回滚窗口；共享 Profile 清理守卫。
- 集成（真实 Qdrant/Ollama）：单 KB 全量迁移；迁移中新上传 409；删除写墓碑并双删；校验失败回退 source；切换后检索命中 target；7 天内回滚补差；旧集合清理不误删共享 Profile；并发迁移 409。
- 验收：Q-11 的冻结、A/B 删除同步、回滚补差、共享保护、7 日清理逐项通过；不同 Profile 分数不混排。
- 未决：迁移历史版本还是仅活动版本（本设计取所有 COMPLETED 版本，成本更高但回滚/激活安全）；评估集质量门槛（Q-12）；TENANT 自建 Profile 的开放时间。

## 8. 与现有实现的兼容

- 现有 `PROFILE_COLLECTION_UNSUPPORTED` 行为在迁移上线前保留；本设计完成后改为"多 Collection 路由"，不再拒绝合法 Profile。
- 现有 `knowledge_base.active_embedding_profile_id` 字段可直接复用；新增 `tenant.default_chat_profile_id`、`embedding_profile.retired_at/purge_after` 通过 V10+ 迁移添加，不改历史脚本。
- Chat 服务当前读取配置模型的逻辑改为"租户默认 Chat Profile → 请求指定 Profile（若有）→ 配置默认"，并缓存。
