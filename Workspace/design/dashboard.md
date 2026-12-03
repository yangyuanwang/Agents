# Dashboard 统计模块设计（DASH-01/02）

状态：**设计草案，未实现。** 口径依据 DR-09；本文件补齐事件来源、聚合公式、API、缓存与页面。当前 `frontend/src/api/registry.ts` 中的 `dashboard.stats` 占位应由本设计的 `GET /api/dashboard/summary` 取代。

## 1. 目标与非目标

- 目标：当前租户范围内的 KB/文档/切片/会话数量、处理成功率/失败率、检索次数、模型调用与 Token 用量；支持 24h/7d/30d/自定义 ≤90 天；按小时/日桶；数据缺失时明确"不可用"，不返回 0 伪装。
- 非目标：不做跨租户排名、不做内容级分析、不做实时大屏、不做费用结算（配额账本另见 `quota-audit-lifecycle.md`）。
- 依赖：`retrieval_event`、`chat_usage_event`、现有 `knowledge_base`/`document`/`chunk`/`chat_session`/`processing_task`。

## 2. 事件与数据来源

### 2.1 retrieval_event（检索事件，追加式）

| 字段 | 类型建议 | 说明 |
|---|---|---|
| id | CHAR(36) PK | |
| tenant_id / knowledge_base_id | CHAR(36) NOT NULL | 冗余隔离 |
| user_id | CHAR(36) NULL | 操作者；系统任务可空 |
| request_id | VARCHAR(64) NULL | traceId/请求关联 |
| source | VARCHAR(32) NOT NULL | CHAT / EVALUATION / API |
| query_hash | CHAR(64) NULL | 只存哈希，不存问题正文 |
| top_k | INT UNSIGNED NOT NULL | |
| result_count | INT UNSIGNED NOT NULL | 门禁后返回数 |
| success | TINYINT NOT NULL | 1/0 |
| error_code | VARCHAR(64) NULL | |
| latency_ms | INT UNSIGNED NULL | |
| occurred_at | DATETIME(3) NOT NULL | UTC |

索引：`(tenant_id,occurred_at)`、`(knowledge_base_id,occurred_at)`、`(source,occurred_at)`。不存 query 原文，避免内容泄露。

### 2.2 chat_usage_event（模型调用/用量事件）

| 字段 | 类型建议 | 说明 |
|---|---|---|
| id | CHAR(36) PK | |
| tenant_id / knowledge_base_id | CHAR(36) NULL | 评估/系统任务可空 KB |
| user_id | CHAR(36) NULL | |
| generation_id / run_id | CHAR(36) NULL | 关联 Chat generation 或 Evaluation run |
| source | VARCHAR(32) NOT NULL | CHAT / EVALUATION / JUDGE |
| provider / model_name | VARCHAR(64/160) | 快照 |
| prompt_tokens / completion_tokens / total_tokens | INT UNSIGNED NULL | 供应商有 usage 则实记；缺失为 NULL |
| usage_source | VARCHAR(16) NOT NULL | PROVIDER / ESTIMATED；估算必须标记 |
| latency_ms | INT UNSIGNED NULL | |
| success | TINYINT NOT NULL | |
| error_code | VARCHAR(64) NULL | |
| occurred_at | DATETIME(3) NOT NULL | UTC |

索引：`(tenant_id,occurred_at)`、`(model_name,occurred_at)`、`(source,occurred_at)`。

写入方式：请求完成后**异步 best-effort** 写入，不阻塞用户响应；写失败只记日志与计数，Dashboard 以已落库事件为准，并在 `asOf` 说明。

## 3. 指标定义（DR-09）

| key | 口径 | 数据源 |
|---|---|---|
| kbCount | count 未删除 KB（status≠DELETED） | knowledge_base |
| documentCount | count 未删除文档 | document |
| chunkCount | count 未删除文档下、可用版本（COMPLETED）的 chunk；排除 DELETED 索引状态 | chunk + document_version |
| chatSessionCount | count 未删除会话 | chat_session |
| processingCompleted / processingFailed / processingInProgress | 区间内任务终态/进行中数量 | processing_task |
| processingSuccessRate | completed ÷ (completed+failed)，分母 0 → null | 同上 |
| processingFailureRate | failed ÷ (completed+failed)，分母 0 → null | 同上 |
| retrievalCount | 区间内 `success=1` 的检索请求数 | retrieval_event |
| retrievalFailureCount | 区间内 `success=0` 的检索请求数（单列，不混入成功率） | retrieval_event |
| chatCallCount | 区间内成功模型调用数 | chat_usage_event |
| tokenInput / tokenOutput / tokenTotal | 区间内 usage 汇总；全部缺失 → null，部分缺失 → 只汇总有值并标 sampleCount | chat_usage_event |
| tokenUsageAvailable | 是否存在任一 usage 记录；false 时前端显示不可用 | chat_usage_event |

补充规则：

- 逻辑删除立即排除；删除中的资源不计入当前数量。
- 检索"成功"指通过授权与门禁并返回响应（允许 0 条结果）；4xx/5xx 不计数。
- 处理成功率分母只含 completed+failed；RUNNING/QUEUED/CANCELLED 单列，不混入。
- 所有时间 UTC，查询区间 `[from,to)`；展示层按浏览器时区。
- 桶：`1h`/`1d`；无数据桶补 0（但 `available=false` 的指标整条 null，不补 0）。

## 4. API

`GET /api/dashboard/summary?from=&to=&bucket=1h|1d`

权限：当前租户 ACTIVE 成员（MEMBER 可看汇总，不含内容名称）；SYSTEM_ADMIN 可传 `scope=global` 只看全局聚合，不返回租户内容。

请求校验：`from<to`，跨度 ≤90 天；bucket 与跨度匹配（≤48h 默认 1h，否则 1d）；非法 400 `INVALID_RANGE`。

响应（envelope data）：

```json
{
  "tenantId": "...",
  "scope": "tenant",
  "range": {"from": "...", "to": "...", "bucket": "1d"},
  "asOf": "2026-12-03T08:00:00Z",
  "metrics": {
    "kbCount": {"value": 3, "unit": "count", "available": true},
    "documentCount": {"value": 42, "unit": "count", "available": true},
    "chunkCount": {"value": 2890, "unit": "count", "available": true},
    "chatSessionCount": {"value": 17, "unit": "count", "available": true},
    "processingSuccessRate": {"value": 0.94, "unit": "ratio", "available": true, "series": [{"ts": "...", "value": 0.9}]},
    "processingFailureRate": {"value": 0.06, "unit": "ratio", "available": true},
    "retrievalCount": {"value": 120, "unit": "count", "available": true, "series": []},
    "chatCallCount": {"value": 88, "unit": "count", "available": true},
    "tokenTotal": {"value": null, "unit": "token", "available": false, "reason": "NO_USAGE_DATA"}
  }
}
```

- `value=null` + `available=false` 只能出现在数据源缺失时（如无 usage 事件）；数量类当前值不因区间内无事件而不可用。
- 60 秒进程内缓存，key = `tenantId|scope|from|to|bucket`；返回 `asOf`。
- 缓存失效：租户内文档/会话/任务写操作后不主动清缓存，接受 ≤60s 延迟；前端显示 asOf。

## 5. 前端（DashboardView 重做）

- 顶部：时间范围（24h/7d/30d/自定义）、桶（小时/日）、刷新按钮、`asOf` 文本。
- 第一行卡片：KB、文档、切片、会话数量（当前快照）。
- 第二行：处理成功率/失败率（环形或进度条）、处理中/失败单列、检索次数、模型调用次数、Token 总量。
- 趋势图：区间内 retrievalCount、chatCallCount、processingSuccessRate 的 series；使用内联 SVG 折线，不引入新图表依赖（如后续批准可换 ECharts）。
- `available=false`：卡片显示"— / 不可用"与原因，不显示 0；整体接口 pending 时保留现有 PendingNotice。
- 错误：403 显示无权限；400 显示区间错误；网络错误显示重试。

## 6. 保留、性能与审计

- 事件保留默认 180 天（可配置），清理任务按天分批删除；Dashboard 保留期与 DR-16 不冲突（DR-16 未列 Dashboard 事件，建议单列确认）。
- 索引覆盖 `(tenant_id,occurred_at)`；90 天查询按租户走索引；数据量增大后再评估日汇总表（`metric_rollup_daily`），V1 不建。
- 不存 query/answer 正文；`details`/`error_code` 不含密钥。
- 审计：Dashboard 只读，不写审计；`scope=global` 的访问建议写安全审计（SYSTEM_ADMIN 读取全局聚合）。

## 7. 测试与验收

- 单元：成功率分母 0 → null；CANCELLED 排除；逻辑删除排除；区间边界 `[from,to)`；桶补零；缓存 60s。
- 集成：真实 MySQL 样例数据逐项复算；空租户；无 usage 数据 → available=false；跨租户 403/404；自定义 >90 天 400。
- 验收：DR-09 口径逐项一致；删除/处理中不混入成功率；不伪造 0；`asOf` 与缓存 ≤60s。
- 未决：事件保留期、是否允许 MEMBER 查看 Token 用量（本设计允许汇总、不展示明细）、是否需要导出 CSV。
