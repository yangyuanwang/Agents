# Chat 生命周期与 SSE 续传设计（CHAT-03/S4）

状态：**设计草案，未实现。** 事件名与"先持久化再发送"依据 ADR-008/DR-11/Q-08；本文件补齐 generation/event 存储、Last-Event-ID 续传、取消、部分答案、幂等、多轮上下文与页面交互。

## 1. 目标与非目标

- 目标：会话可改名/删除；生成过程可停止；断线可在 24h 内续传且不重复；失败/取消保留真实状态；同一会话串行；同一 `clientMessageId` 幂等。
- 非目标：不做多模型并行回答、不做跨会话记忆、不做模型调用自动恢复（Q-08 明确重放不恢复已中断调用）。
- 依赖：`chat_session`/`chat_message`/`citation` 现有表；Chat Model Profile（`model-profile-migration.md`）；Prompt Profile（`kb-config-prompt-feedback.md`）。

## 2. 数据模型

### 2.1 现有表变更

`chat_message` 增加：

| 字段 | 类型建议 | 说明 |
|---|---|---|
| client_message_id | VARCHAR(64) NULL | 客户端幂等键；`UNIQUE(session_id,client_message_id)`（NULL 不冲突） |
| generation_id | CHAR(36) NULL | 关联本次生成；普通 USER 消息可空 |
| partial_content | — | 不新增列；STREAMING 期间 `content` 保存已生成部分 |

状态扩展：USER 固定 `COMPLETED`；ASSISTANT `STREAMING → COMPLETED/FAILED/CANCELLED`。现有代码只写成功消息，目标改为"开始即建 STREAMING 行，终态更新"。

`chat_session` 使用现有 `status`（ACTIVE/DELETED）+ `deleted_at`；删除采用逻辑删除，30 天后物理清理。

### 2.2 chat_generation（一次生成）

| 字段 | 类型建议 | 说明 |
|---|---|---|
| id | CHAR(36) PK | generationId |
| tenant_id / session_id / user_id | CHAR(36) NOT NULL | 隔离与归属 |
| user_message_id / assistant_message_id | CHAR(36) NOT NULL | |
| status | VARCHAR(24) NOT NULL | RUNNING / COMPLETED / FAILED / CANCELLED |
| model_profile_id | CHAR(36) NULL | 固定当时 Chat Profile |
| top_k | INT UNSIGNED NOT NULL | |
| prompt_snapshot | JSON NULL | Prompt 版本/参数快照（不含密钥） |
| cancel_requested | TINYINT NOT NULL DEFAULT 0 | |
| cancel_requested_at | DATETIME(3) NULL | |
| error_code | VARCHAR(64) NULL | |
| started_at / completed_at / expires_at | DATETIME(3) | `expires_at = started_at + 24h`（可配置） |
| active_session_id | CHAR(36) GENERATED ALWAYS AS (CASE WHEN status='RUNNING' THEN session_id ELSE NULL END) STORED | `UNIQUE(active_session_id)` 保证同会话串行 |

### 2.3 chat_generation_event（事件存储，追加式）

| 字段 | 类型建议 | 说明 |
|---|---|---|
| id | CHAR(36) PK | 行 ID |
| generation_id | CHAR(36) NOT NULL | |
| sequence_no | BIGINT UNSIGNED NOT NULL | 从 1 递增 |
| event_type | VARCHAR(24) NOT NULL | message_start / delta / citation / done / error |
| payload | JSON NOT NULL | 事件 data（camelCase） |
| created_at | DATETIME(3) NOT NULL | |
| expires_at | DATETIME(3) NOT NULL | 清理用 |

唯一键 `UNIQUE(generation_id,sequence_no)`；索引 `(expires_at)`。事件 ID 对外表示为 `"{generationId}:{sequenceNo}"`。payload 不存密钥；delta 只存文本。

## 3. 状态机

```
SESSION:  ACTIVE --DELETE--> DELETED --30d--> 物理清理
GENERATION: RUNNING --完成--> COMPLETED
             |--模型/检索/落库失败--> FAILED
             |--用户取消/超时--> CANCELLED
ASSISTANT MESSAGE: STREAMING -> COMPLETED | FAILED | CANCELLED
```

- 终态不可逆；`cancel_requested` 只是请求，最终由 Worker/流控制器置 CANCELLED。
- 同一 session 同时最多 1 个 RUNNING；第二个请求返回 `409 SESSION_BUSY`。
- 生成超时 300 秒（可配置）→ FAILED `GENERATION_TIMEOUT`；客户端断线不自动取消（见 5.4）。

## 4. API

| 方法/路径 | 权限 | 说明 |
|---|---|---|
| POST `/api/chat/stream` | 会话本人 + KB VIEWER+ | `{conversationId,message,topK,clientMessageId?,promptProfileId?}`；返回 SSE |
| GET `/api/chat/generations/{id}/events` | 会话本人 | 续传；`Last-Event-ID` 头或 `?after=`；SSE |
| POST `/api/chat/generations/{id}/cancel` | 会话本人 | 幂等；RUNNING→取消请求；终态 409 `GENERATION_NOT_CANCELLABLE` |
| PATCH `/api/conversations/{id}` | 会话本人 | `{title}`；1..255 |
| DELETE `/api/conversations/{id}` | 会话本人 | 幂等 204；逻辑删除，立即 404 |
| GET `/api/conversations` / `/{id}` | 会话本人 | 现有；只返回 ACTIVE |

SSE 事件契约（`data` JSON）：

- `message_start`：`{generationId,userMessageId,assistantMessageId,sequence,timestamp}`
- `delta`：`{text}`
- `citation`：`{rank,documentId,documentVersionId,chunkId,title,locator,score}`
- `done`：`{messageId,status:"COMPLETED",usage:{input,output,total,source},finishReason}`
- `error`：`{code,message,retryable,messageId?}`；error 后不再发 done。

每个 SSE 帧带 `id: {generationId}:{sequence}`；心跳 `: ping` 每 15 秒；`retry: 3000` 可选。

## 5. 生成与续传流程

### 5.1 请求与幂等

1. 校验会话归属、租户 ACTIVE、KB VIEWER+；会话 DELETED → 404。
2. 若带 `clientMessageId`：按 `(session_id,client_message_id)` 查 USER 消息；存在且 body 相同 → 返回该消息对应 generation 的续传流；body 不同 → 409 `IDEMPOTENCY_CONFLICT`。
3. 无幂等命中：事务创建 USER 消息（COMPLETED）、ASSISTANT 消息（STREAMING）、`chat_generation(RUNNING)`；`active_session_id` 冲突 → 409 `SESSION_BUSY`。
4. 生成任务在服务端异步执行（不依赖连接存活），事件逐条先写 `chat_generation_event` 再推送。

### 5.2 事件顺序

`message_start`（必须首发）→ 0..N `delta` / `citation`（citation 可在 delta 之间）→ 终态 `done` 或 `error`。sequence 全局单调递增，不跳号；重放按 sequence 排序。

### 5.3 续传

- 客户端带 `Last-Event-ID`（或 `?after=sequence`）请求 `GET /events`。
- 校验 generation 归属与会话 ACTIVE；事件仍保留：
  - RUNNING：重放 `sequence > after` 的事件，然后继续实时推送；
  - COMPLETED：补齐遗漏事件后发 `done`；
  - FAILED：补齐已存事件后发 `error`（含错误码）；
  - CANCELLED：补齐后发 `error(code=CANCELLED)`。
- 游标早于保留窗口（`expires_at` 已过或事件被清理）：`410 Gone`，`code=EVENT_CURSOR_EXPIRED`，`data.earliestSequence` 可选；客户端重新拉取会话详情并提示不可续传。
- 重放不重新调用模型；不重复写消息/引用。

### 5.4 断线与取消

- 客户端断开：生成继续，事件继续落库；`expires_at` 内可续传。超过 300 秒未完成 → FAILED。
- 显式取消：`cancel_requested=1`；流控制器关闭模型订阅，ASSISTANT 置 CANCELLED，发 `error(CANCELLED)`（若连接仍在）；已生成部分内容保留在 `content`，便于用户查看。
- 服务重启：RUNNING generation 由启动扫描置 FAILED `SERVER_RESTARTED`，事件保留供查看；不自动重跑（Q-08）。

### 5.5 部分答案与落库

- ASSISTANT 行创建时 `content=""`、`status=STREAMING`；每累计约 1 秒或 200 字符更新一次 `content`（检查点）。
- COMPLETED：最终内容 + citations 在同一事务写入，再发 `done`。
- FAILED/CANCELLED：保留已生成内容与错误码；不发 `done`；citations 已发出的只保留在事件表，不落正式 `citation` 表；只有 COMPLETED 才写正式引用。

### 5.6 多轮上下文（Q-07/DR-10）

- 取最近 N 条完整 USER/ASSISTANT 轮次（默认 20 条消息上限，可配置），按从新到旧累加 token，直到达到模型上下文窗口的 80%（可配置）；不拆半轮、不做摘要。
- 只纳入 `COMPLETED` 消息；FAILED/CANCELLED 不进入上下文；当前问题始终包含。
- Token 估算：优先模型 tokenizer；无 tokenizer 时按字符估算并标记 `estimated`，仅用于裁剪，不写 usage。
- Prompt Profile 版本固定并存入 `prompt_snapshot`；Chat/评估回放使用同一快照。

## 6. 前端（ChatView）

- 侧栏改为服务端会话：分页加载、搜索（后续）、重命名、删除；localStorage 只保留 UI 偏好，不再存历史正文。
- 生成中：显示"停止生成"按钮；`Esc` 可触发取消；状态行显示"正在生成/已停止/失败"。
- 断线：顶部横幅"连接中断，正在尝试续传…"；用 `Last-Event-ID` 续传；410 时提示"该回答已过期，无法续传"，重新加载会话详情。
- 引用：保持现有 citation 抽屉；失败/取消时显示已产生的引用证据（来自事件流），不伪造。
- 幂等：发送按钮生成 `clientMessageId` 并复用重试；网络失败重试不产生重复用户消息。
- 反馈：ASSISTANT 消息下 LIKE/DISLIKE（见 `kb-config-prompt-feedback.md`）。

## 7. 权限、保留与审计

- 仅会话本人可读写/删除/续传/取消；租户成员状态、KB 授权每请求重验；不存在/越权 404。
- 事件保留 24h（可配置），清理任务按 `expires_at` 分批删除；会话软删除 30 天后物理清理 session/message/citation。
- 审计：`CHAT_SESSION_DELETE`、`CHAT_GENERATION_CANCEL`；不记录消息正文/密钥。

## 8. 测试与验收

- 单元：sequence 连续；事件顺序；幂等冲突；状态机非法转移；上下文裁剪不拆轮次；token 预算。
- 集成（真实 SSE + MySQL + Ollama）：五事件顺序；断线重连续传无重复；410 超期；取消终态；服务重启 FAILED；同会话并发 409；跨租户 404；删除后 404；失败不伪造 COMPLETED。
- 验收：Q-08 的"先持久化再发送、24h 保留、Last-Event-ID 授权复核"逐项通过；部分答案/取消/失败状态与页面一致。
- 未决：失败/取消时是否落 citation 表；事件逐条写库的性能是否需批量；是否允许用户"重新生成"（新 generation，需单独设计）。
