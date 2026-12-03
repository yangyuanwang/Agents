# Schema 变更汇总（V10+ 建议）

状态：**设计草案，未执行任何 DDL。** 本文件把 `Workspace/design/` 各篇的新增表/字段汇总为可评审的 DDL 草图。所有版本号均为建议，实施前必须：

1. 读取 `flyway_schema_history` 确认当前 head（快照止于 V9，但实际库可能更高）。
2. 确认历史脚本 V2–V9 不修改，只追加新版本。
3. 在克隆库演练并通过业务回归后再上线；上线前备份。

## 0. 约定

- 表/列命名、`CHAR(36) ascii_bin` UUID、`DATETIME(3)` UTC、`utf8mb4_0900_ai_ci`、InnoDB 与现有快照一致。
- 状态列用 `VARCHAR(24)` + 应用枚举 + 注释；不新增跨表 CHECK 约束以外的复杂约束。
- 外键默认 `ON DELETE RESTRICT ON UPDATE RESTRICT`；高频事件表是否建 FK 需性能评估（草图按现有风格保留租户/KB FK，消息/生成事件可只建索引）。
- 新增可空列不设默认值，避免大表重建；需要默认值时由应用层处理。
- 生成列仅用于唯一性守卫（活跃任务/迁移），MySQL 8.0.16+ 支持。

## 1. 分组建议

| 版本（建议） | 主题 | 内容 |
|---|---|---|
| V10 | 模型与提示词基础 | `chat_model_profile`、`prompt_profile`、`prompt_profile_version`、`knowledge_base` 设置列、`metadata_field_schema`、`tenant.default_chat_profile_id` |
| V11 | Chat 生命周期 | `chat_message` 增列、`chat_generation`、`chat_generation_event`、`message_feedback` |
| V12 | 评估 | `evaluation_set`、`evaluation_set_version`、`evaluation_case`、`evaluation_run`、`evaluation_case_result` |
| V13 | 运行事件 | `retrieval_event`、`chat_usage_event`、`audit_log` 可选索引 |
| V14 | 配额 | `tenant_quota_template`、`tenant_quota_template_version`、`tenant_quota_template_item`、`tenant_usage`、`tenant_usage_ledger`、`tenant_quota_alert`；`tenant` 增加模板版本绑定 |
| V15 | Embedding 迁移 | `embedding_profile` 增列、`embedding_migration`、`embedding_migration_tombstone` |

依赖顺序：V10 的 prompt/chat profile 必须早于 V11（`chat_generation` 引用）与 KB 默认提示词；V12 依赖 V10（prompt/profile）；V15 依赖 V10（Chat Profile 无关，但 `embedding_profile` 已存在）。可按团队节奏合并相邻版本，但不能颠倒依赖。

## 2. V10 模型与提示词

```sql
-- 系统提示词模板；tenant_id 为空表示 SYSTEM
CREATE TABLE prompt_profile (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
  owner_key VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin GENERATED ALWAYS AS (IFNULL(tenant_id,_ascii'SYSTEM')) STORED,
  name VARCHAR(160) NOT NULL, description VARCHAR(500) NULL,
  scenario VARCHAR(16) NOT NULL,              -- CHAT / EVALUATION
  status VARCHAR(24) NOT NULL,                -- ACTIVE / ARCHIVED
  latest_version_no INT UNSIGNED NOT NULL DEFAULT 0,
  created_by CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  created_at DATETIME(3) NOT NULL, updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY(id), UNIQUE KEY uq_prompt_owner_name(owner_key,name),
  CONSTRAINT fk_prompt_tenant FOREIGN KEY(tenant_id) REFERENCES tenant(id),
  CONSTRAINT fk_prompt_creator FOREIGN KEY(created_by) REFERENCES `user`(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE prompt_profile_version (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  prompt_profile_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  version_no INT UNSIGNED NOT NULL,
  status VARCHAR(24) NOT NULL,                -- DRAFT / PUBLISHED / ARCHIVED
  system_prompt TEXT NOT NULL,
  variables JSON NOT NULL,
  change_note VARCHAR(500) NULL,
  created_by CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  created_at DATETIME(3) NOT NULL,
  published_by CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
  published_at DATETIME(3) NULL,
  PRIMARY KEY(id), UNIQUE KEY uq_ppv_profile_version(prompt_profile_id,version_no),
  KEY ix_ppv_profile_status(prompt_profile_id,status),
  CONSTRAINT fk_ppv_profile FOREIGN KEY(prompt_profile_id) REFERENCES prompt_profile(id),
  CONSTRAINT fk_ppv_creator FOREIGN KEY(created_by) REFERENCES `user`(id),
  CONSTRAINT fk_ppv_publisher FOREIGN KEY(published_by) REFERENCES `user`(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE chat_model_profile (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  scope VARCHAR(16) NOT NULL, owner_tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
  owner_key VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin GENERATED ALWAYS AS (IFNULL(owner_tenant_id,_ascii'SYSTEM')) STORED,
  provider VARCHAR(64) NOT NULL, model_name VARCHAR(160) NOT NULL, model_revision VARCHAR(160) NULL,
  context_window INT UNSIGNED NULL, max_output_tokens INT UNSIGNED NULL,
  parameters JSON NULL, secret_ref VARCHAR(512) NULL,
  status VARCHAR(24) NOT NULL,                -- ACTIVE / DISABLED
  created_at DATETIME(3) NOT NULL, updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY(id), UNIQUE KEY uq_cmp_owner_model(owner_key,provider,model_name),
  CONSTRAINT fk_cmp_owner FOREIGN KEY(owner_tenant_id) REFERENCES tenant(id),
  CONSTRAINT ck_cmp_scope CHECK ((scope='SYSTEM' AND owner_tenant_id IS NULL)
                              OR (scope='TENANT' AND owner_tenant_id IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

ALTER TABLE tenant
  ADD COLUMN default_chat_profile_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
  ADD CONSTRAINT fk_tenant_default_chat FOREIGN KEY(default_chat_profile_id) REFERENCES chat_model_profile(id);

ALTER TABLE knowledge_base
  ADD COLUMN retrieval_top_k INT UNSIGNED NULL,
  ADD COLUMN retrieval_score_threshold DECIMAL(5,4) NULL,
  ADD COLUMN max_context_tokens INT UNSIGNED NULL,
  ADD COLUMN default_prompt_profile_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
  ADD CONSTRAINT fk_kb_prompt FOREIGN KEY(default_prompt_profile_id) REFERENCES prompt_profile(id);

CREATE TABLE metadata_field_schema (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  knowledge_base_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  field_key VARCHAR(64) NOT NULL, display_name VARCHAR(100) NOT NULL,
  value_type VARCHAR(16) NOT NULL, enum_values JSON NULL,
  allowed_operators JSON NOT NULL, is_filterable TINYINT NOT NULL DEFAULT 1,
  created_at DATETIME(3) NOT NULL, updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY(id), UNIQUE KEY uq_mfs_kb_field(knowledge_base_id,field_key),
  KEY ix_mfs_tenant_kb(tenant_id,knowledge_base_id),
  CONSTRAINT fk_mfs_kb_tenant FOREIGN KEY(tenant_id,knowledge_base_id) REFERENCES knowledge_base(tenant_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
```

注：`knowledge_base` 设置列保持 NULL，应用层回退全局默认，避免给存量行回填造成大表更新；V1 不存 KB 级切片参数，固定 ADR-015 的 1200/150/4000；`embedding_migration_lock` 不落列。

## 3. V11 Chat 生命周期

```sql
ALTER TABLE chat_message
  ADD COLUMN client_message_id VARCHAR(64) NULL,
  ADD COLUMN generation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
  ADD UNIQUE KEY uq_message_session_client(session_id,client_message_id),
  ADD KEY ix_message_generation(generation_id);

CREATE TABLE chat_generation (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  session_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  user_message_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
  assistant_message_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
  status VARCHAR(24) NOT NULL,                -- RUNNING / CANCEL_REQUESTED / COMPLETED / FAILED / CANCELLED
  active_session_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin
    GENERATED ALWAYS AS (CASE WHEN status IN ('RUNNING','CANCEL_REQUESTED') THEN session_id ELSE NULL END) STORED,
  model_profile_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
  prompt_version_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
  prompt_snapshot JSON NULL, top_k INT UNSIGNED NULL,
  cancel_requested_by CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
  cancel_requested_at DATETIME(3) NULL, error_code VARCHAR(64) NULL,
  expires_at DATETIME(3) NOT NULL,            -- 默认创建后 24h，事件同步过期
  created_at DATETIME(3) NOT NULL, started_at DATETIME(3) NULL, completed_at DATETIME(3) NULL,
  PRIMARY KEY(id), UNIQUE KEY uq_gen_active_session(active_session_id),
  KEY ix_gen_session_created(session_id,created_at), KEY ix_gen_expires(expires_at),
  CONSTRAINT fk_gen_tenant FOREIGN KEY(tenant_id) REFERENCES tenant(id),
  CONSTRAINT fk_gen_session FOREIGN KEY(session_id) REFERENCES chat_session(id),
  CONSTRAINT fk_gen_user FOREIGN KEY(user_id) REFERENCES `user`(id),
  CONSTRAINT fk_gen_user_message FOREIGN KEY(user_message_id) REFERENCES chat_message(id),
  CONSTRAINT fk_gen_assistant_message FOREIGN KEY(assistant_message_id) REFERENCES chat_message(id),
  CONSTRAINT fk_gen_model_profile FOREIGN KEY(model_profile_id) REFERENCES chat_model_profile(id),
  CONSTRAINT fk_gen_prompt_version FOREIGN KEY(prompt_version_id) REFERENCES prompt_profile_version(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

ALTER TABLE chat_message
  ADD CONSTRAINT fk_message_generation FOREIGN KEY(generation_id) REFERENCES chat_generation(id);

CREATE TABLE chat_generation_event (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  generation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  sequence_no INT UNSIGNED NOT NULL,
  event_type VARCHAR(24) NOT NULL,            -- message_start / delta / citation / done / error
  payload JSON NOT NULL,
  created_at DATETIME(3) NOT NULL, expires_at DATETIME(3) NOT NULL,
  PRIMARY KEY(id), UNIQUE KEY uq_cge_gen_seq(generation_id,sequence_no),
  KEY ix_cge_expires(expires_at),
  CONSTRAINT fk_cge_generation FOREIGN KEY(generation_id) REFERENCES chat_generation(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE message_feedback (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  message_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  rating VARCHAR(8) NOT NULL, reason_code VARCHAR(32) NULL, comment VARCHAR(500) NULL,
  created_at DATETIME(3) NOT NULL, updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY(id), UNIQUE KEY uq_feedback_message_user(message_id,user_id),
  KEY ix_feedback_tenant_created(tenant_id,created_at),
  CONSTRAINT fk_feedback_message FOREIGN KEY(message_id) REFERENCES chat_message(id),
  CONSTRAINT fk_feedback_user FOREIGN KEY(user_id) REFERENCES `user`(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
```

循环外键说明：`chat_generation` 与 `chat_message` 互相引用，插入顺序为：先插 assistant 消息（`generation_id` 为空）→ 插 generation（`assistant_message_id` 指向该消息）→ 更新消息 `generation_id`。两者均允许 NULL，避免死锁式插入失败。

## 4. V12 评估

```sql
CREATE TABLE evaluation_set (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  knowledge_base_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  name VARCHAR(160) NOT NULL, description VARCHAR(500) NULL,
  status VARCHAR(24) NOT NULL, latest_version_no INT UNSIGNED NOT NULL DEFAULT 0,
  created_by CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  created_at DATETIME(3) NOT NULL, updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY(id), UNIQUE KEY uq_eval_set_kb_name(knowledge_base_id,name),
  CONSTRAINT fk_eval_set_kb FOREIGN KEY(tenant_id,knowledge_base_id) REFERENCES knowledge_base(tenant_id,id),
  CONSTRAINT fk_eval_set_creator FOREIGN KEY(created_by) REFERENCES `user`(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE evaluation_set_version (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  evaluation_set_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  version_no INT UNSIGNED NOT NULL, status VARCHAR(24) NOT NULL, case_count INT UNSIGNED NOT NULL DEFAULT 0,
  created_by CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, created_at DATETIME(3) NOT NULL,
  published_at DATETIME(3) NULL,
  PRIMARY KEY(id), UNIQUE KEY uq_eval_version(evaluation_set_id,version_no),
  CONSTRAINT fk_eval_version_set FOREIGN KEY(evaluation_set_id) REFERENCES evaluation_set(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE evaluation_case (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  evaluation_set_version_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  case_no INT UNSIGNED NOT NULL, category VARCHAR(24) NOT NULL,
  question TEXT NOT NULL, reference_answer TEXT NULL,
  expected_document_ids JSON NULL, expected_chunk_ids JSON NULL,
  weight DECIMAL(5,2) NOT NULL DEFAULT 1.00, created_at DATETIME(3) NOT NULL,
  PRIMARY KEY(id), UNIQUE KEY uq_eval_case_no(evaluation_set_version_id,case_no),
  CONSTRAINT fk_eval_case_version FOREIGN KEY(evaluation_set_version_id) REFERENCES evaluation_set_version(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE evaluation_run (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  knowledge_base_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  evaluation_set_version_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  status VARCHAR(24) NOT NULL,
  active_kb_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin
    GENERATED ALWAYS AS (CASE WHEN status='RUNNING' THEN knowledge_base_id ELSE NULL END) STORED,
  top_k INT UNSIGNED NOT NULL, retrieval_config JSON NULL,
  embedding_profile_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
  prompt_version_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
  judge_snapshot JSON NULL, judge_status VARCHAR(24) NULL, metrics JSON NULL,
  idempotency_key VARCHAR(128) NULL, error_code VARCHAR(64) NULL, error_message VARCHAR(1000) NULL,
  created_by CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  created_at DATETIME(3) NOT NULL, started_at DATETIME(3) NULL, completed_at DATETIME(3) NULL,
  PRIMARY KEY(id), UNIQUE KEY uq_eval_run_active_kb(active_kb_id),
  UNIQUE KEY uq_eval_run_idem(tenant_id,idempotency_key),
  KEY ix_eval_run_kb_created(knowledge_base_id,created_at),
  CONSTRAINT fk_eval_run_kb FOREIGN KEY(tenant_id,knowledge_base_id) REFERENCES knowledge_base(tenant_id,id),
  CONSTRAINT fk_eval_run_version FOREIGN KEY(evaluation_set_version_id) REFERENCES evaluation_set_version(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE evaluation_case_result (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  evaluation_run_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  evaluation_case_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  status VARCHAR(24) NOT NULL, retrieved JSON NULL, answer LONGTEXT NULL, citations JSON NULL,
  metrics JSON NULL, judge_raw JSON NULL, latency_ms INT UNSIGNED NULL,
  token_input INT UNSIGNED NULL, token_output INT UNSIGNED NULL, created_at DATETIME(3) NOT NULL,
  PRIMARY KEY(id), UNIQUE KEY uq_eval_result(run_id,evaluation_case_id),
  CONSTRAINT fk_eval_result_run FOREIGN KEY(evaluation_run_id) REFERENCES evaluation_run(id),
  CONSTRAINT fk_eval_result_case FOREIGN KEY(evaluation_case_id) REFERENCES evaluation_case(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
```

说明：`evaluation_run.active_kb_id` 保证单 KB 仅一个 RUNNING；若产品允许并行运行，改为 `UNIQUE(active_kb_id, status)` 或去掉该守卫，需在实现前确认。`evaluation_case` 的预期 ID 用 JSON 存放，不加跨表外键，避免评估集因文档删除而不可用（结果中标记 UNAVAILABLE）。

## 5. V13 运行事件

```sql
CREATE TABLE retrieval_event (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  knowledge_base_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
  request_id VARCHAR(64) NOT NULL, source VARCHAR(16) NOT NULL,  -- SEARCH / CHAT / EVALUATION
  query_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  top_k INT UNSIGNED NOT NULL, result_count INT UNSIGNED NOT NULL,
  success TINYINT NOT NULL, error_code VARCHAR(64) NULL, latency_ms INT UNSIGNED NOT NULL,
  occurred_at DATETIME(3) NOT NULL,
  PRIMARY KEY(id), KEY ix_retrieval_tenant_time(tenant_id,occurred_at),
  KEY ix_retrieval_kb_time(knowledge_base_id,occurred_at), KEY ix_retrieval_time(occurred_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE chat_usage_event (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  generation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
  source VARCHAR(16) NOT NULL, provider VARCHAR(64) NOT NULL, model_name VARCHAR(160) NOT NULL,
  token_input INT UNSIGNED NULL, token_output INT UNSIGNED NULL,
  usage_source VARCHAR(16) NOT NULL,           -- PROVIDER / ESTIMATED
  success TINYINT NOT NULL, latency_ms INT UNSIGNED NOT NULL, occurred_at DATETIME(3) NOT NULL,
  PRIMARY KEY(id), KEY ix_chat_usage_tenant_time(tenant_id,occurred_at),
  KEY ix_chat_usage_gen(generation_id), KEY ix_chat_usage_time(occurred_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

ALTER TABLE audit_log ADD KEY ix_audit_actor_created(actor_user_id,created_at);
```

事件表不建 KB/用户外键：写入频率高、查询只按时间/KB 聚合，避免外键检查与删除阻塞；租户隔离由应用保证并在查询强制 `tenant_id`。

## 6. V14 配额

```sql
CREATE TABLE tenant_quota_template (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  name VARCHAR(100) NOT NULL, description VARCHAR(500) NULL,
  is_default TINYINT NOT NULL DEFAULT 0, current_version_no INT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL, updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY(id), UNIQUE KEY uq_quota_template_name(name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE tenant_quota_template_version (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  template_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  version_no INT UNSIGNED NOT NULL, status VARCHAR(16) NOT NULL, -- DRAFT/PUBLISHED/ARCHIVED
  note VARCHAR(500) NULL, created_by CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
  created_at DATETIME(3) NOT NULL, published_at DATETIME(3) NULL,
  PRIMARY KEY(id), UNIQUE KEY uq_quota_template_version(template_id,version_no),
  CONSTRAINT fk_quota_version_template FOREIGN KEY(template_id) REFERENCES tenant_quota_template(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE tenant_quota_template_item (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  template_version_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  quota_key VARCHAR(64) NOT NULL, limit_value BIGINT UNSIGNED NOT NULL,
  PRIMARY KEY(id), UNIQUE KEY uq_quota_item(template_version_id,quota_key),
  CONSTRAINT fk_quota_item_version FOREIGN KEY(template_version_id) REFERENCES tenant_quota_template_version(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

ALTER TABLE tenant
  ADD COLUMN quota_template_version_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
  ADD KEY ix_tenant_quota_template_version(quota_template_version_id),
  ADD CONSTRAINT fk_tenant_quota_template_version FOREIGN KEY(quota_template_version_id)
      REFERENCES tenant_quota_template_version(id);

CREATE TABLE tenant_usage (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  quota_key VARCHAR(64) NOT NULL, period_key VARCHAR(16) NOT NULL,
  used_value BIGINT UNSIGNED NOT NULL DEFAULT 0, reserved_value BIGINT UNSIGNED NOT NULL DEFAULT 0,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY(id), UNIQUE KEY uq_usage_tenant_key_period(tenant_id,quota_key,period_key),
  CONSTRAINT fk_usage_tenant FOREIGN KEY(tenant_id) REFERENCES tenant(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE tenant_usage_ledger (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  quota_key VARCHAR(64) NOT NULL, period_key VARCHAR(16) NOT NULL,
  entry_type VARCHAR(16) NOT NULL, amount BIGINT NOT NULL,
  reference_type VARCHAR(32) NULL, reference_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
  idempotency_key VARCHAR(128) NOT NULL, expires_at DATETIME(3) NULL,
  created_by CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL, note VARCHAR(500) NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY(id), UNIQUE KEY uq_ledger_idempotency(idempotency_key),
  UNIQUE KEY uq_ledger_reference(reference_type,reference_id,quota_key,entry_type),
  KEY ix_ledger_tenant_time(tenant_id,created_at), KEY ix_ledger_expires(entry_type,expires_at),
  CONSTRAINT fk_ledger_tenant FOREIGN KEY(tenant_id) REFERENCES tenant(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE tenant_quota_alert (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  quota_key VARCHAR(64) NOT NULL, period_key VARCHAR(16) NOT NULL,
  threshold TINYINT UNSIGNED NOT NULL, consumed_value BIGINT UNSIGNED NOT NULL,
  limit_value BIGINT UNSIGNED NOT NULL, triggered_at DATETIME(3) NOT NULL,
  PRIMARY KEY(id), UNIQUE KEY uq_alert_tenant_key_period_threshold(tenant_id,quota_key,period_key,threshold),
  CONSTRAINT fk_alert_tenant FOREIGN KEY(tenant_id) REFERENCES tenant(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
```

`tenant_quota` 保留为限值配置；`used_value` 不再写入，迁移完成后可另起版本删除（需产品确认，不在 V14 删除）。模板版本发布后不可原地修改；调整限额生成新版本并更新 `tenant_quota_template.current_version_no`，租户通过 `tenant.quota_template_version_id` 绑定实际应用版本。`uq_ledger_reference` 允许多个 NULL 引用（MySQL 唯一索引对 NULL 不生效），仅对具名引用生效。

## 7. V15 Embedding 迁移

```sql
ALTER TABLE embedding_profile
  ADD COLUMN retired_at DATETIME(3) NULL,
  ADD COLUMN purge_after DATETIME(3) NULL,
  ADD KEY ix_profile_status_purge(status,purge_after);

CREATE TABLE embedding_migration (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  knowledge_base_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  source_profile_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  target_profile_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  status VARCHAR(24) NOT NULL, phase VARCHAR(32) NULL,
  active_kb_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin
    GENERATED ALWAYS AS (CASE WHEN status IN ('QUEUED','COPYING','VALIDATING','SWITCHED') THEN knowledge_base_id ELSE NULL END) STORED,
  total_chunks INT UNSIGNED NOT NULL DEFAULT 0, copied_chunks INT UNSIGNED NOT NULL DEFAULT 0,
  failed_chunks INT UNSIGNED NOT NULL DEFAULT 0, validation JSON NULL,
  idempotency_key VARCHAR(128) NULL, error_code VARCHAR(64) NULL, error_message VARCHAR(1000) NULL,
  created_by CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  created_at DATETIME(3) NOT NULL, started_at DATETIME(3) NULL,
  switched_at DATETIME(3) NULL, completed_at DATETIME(3) NULL, updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY(id), UNIQUE KEY uq_migration_active_kb(active_kb_id),
  UNIQUE KEY uq_migration_idem(tenant_id,idempotency_key),
  KEY ix_migration_kb_created(knowledge_base_id,created_at),
  CONSTRAINT fk_migration_kb FOREIGN KEY(tenant_id,knowledge_base_id) REFERENCES knowledge_base(tenant_id,id),
  CONSTRAINT fk_migration_source FOREIGN KEY(source_profile_id) REFERENCES embedding_profile(id),
  CONSTRAINT fk_migration_target FOREIGN KEY(target_profile_id) REFERENCES embedding_profile(id),
  CONSTRAINT fk_migration_creator FOREIGN KEY(created_by) REFERENCES `user`(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE embedding_migration_tombstone (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  migration_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  chunk_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  document_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY(id), UNIQUE KEY uq_tombstone_migration_chunk(migration_id,chunk_id),
  CONSTRAINT fk_tombstone_migration FOREIGN KEY(migration_id) REFERENCES embedding_migration(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
```

`embedding_profile.status` 的既有取值需先核对后再扩展枚举（当前只有 VARCHAR 注释，无 CHECK 约束）；不在此脚本改状态值。`chunk_vector` 已有 `(chunk_id, embedding_profile_id)` 复合主键，可直接承载目标 Profile 的索引状态，无需改表。

## 8. 数据回填与兼容

- `chat_message.client_message_id/generation_id`：历史行为 NULL，不回填；新请求由前端生成 `clientMessageId`。
- `knowledge_base` 设置列：NULL 表示用全局默认；无需回填。
- `tenant_quota.used_value`：实施时跑一次可重复的账本初始化（dry-run + 分批），之后只读弃用。
- `prompt_profile`：内置系统模板随迁移插入（固定 UUID 或按名称幂等 upsert），避免租户首次使用无默认。
- `chat_model_profile`：按现有配置生成一条 SYSTEM ACTIVE 记录，Chat 服务切换前保持配置兜底。
- Flyway 只前滚：本文件不提供自动回滚；回滚以备份/克隆恢复或新版本反向迁移处理。

## 9. 验证清单

- `flyway_schema_history` head 核对；V10+ 脚本在空库（快照 V9 + baseline 9）与克隆库各跑一次。
- 外键顺序/循环引用插入顺序演练（chat generation/message）。
- 生成列唯一键在并发插入下只允许一条活跃记录（Chat 每会话、评估每 KB、迁移每 KB）。
- 大表 ALTER（`chat_message`、`audit_log`、`knowledge_base`）执行计划与锁时长评估；必要时用 `ALGORITHM=INPLACE, LOCK=NONE` 并安排窗口。
- 事件表按日分区/归档策略未纳入首版，量级超预期时再评估（不在本设计内擅自分区）。
