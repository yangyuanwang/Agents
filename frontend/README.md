# RAG 知识库管理平台 · Vue 3 前端

配套后端：`../spring-ai-qdrant-rag`（Spring Boot 3.5.7 + Spring AI 1.1.0 + Qdrant）。
本前端只接入后端**已经存在**的接口，其余能力在页面上明确标记「待开发」，不使用伪造业务数据。

## 命令

```bash
cd frontend
npm install          # 安装依赖
npm run dev          # 开发服务器 http://127.0.0.1:5173
npm run build        # 类型检查(vue-tsc -b) + 生产构建，产物在 dist/
npm run build:only   # 只构建，跳过类型检查
npm run preview      # 预览 dist 产物
npm run type-check   # 单独跑 vue-tsc
```

后端不在 8080 时，改 `.env.development` 里的 `VITE_PROXY_TARGET`（开发期由 Vite 代理 `/api`、`/actuator`，避免后端未开 CORS 的跨域问题）。

## 本机开发身份上下文

当前没有登录页或正式认证。未接入认证期间，使用被 Git 忽略的 `.env.development.local` 提供已存在的租户和用户 UUID：`VITE_DEV_TENANT_ID`、`VITE_DEV_CREATED_BY`，并可设置显示名 `VITE_DEV_TENANT_LABEL`。页面不再要求操作者手工输入 UUID；修改该文件后重启 Vite。该配置仅用于本机开发，不能作为生产认证或授权。

## 已接入的真实接口（registry 中 25 项 available）

完整清单与字段说明以 `src/api/registry.ts` 为准，主要能力包括：

| 接口组 | 用途 | 使用页面 |
| --- | --- | --- |
| `POST /api/vector/add`、`POST /api/vector/search` | 单条向量写入；相似度检索（租户过滤 + MySQL 门禁） | 文档管理、切片管理、AI 对话（仅检索）、RAG 评估、Dashboard 自检 |
| `GET /actuator/health`、`GET /actuator/info` | 服务状态与耗时、构建信息 | Dashboard、顶部状态灯 |
| `/api/knowledge-bases`、`/api/files/upload`、`/api/documents/**`、`/api/chunks/**` | 知识库、文件、文档版本、切片目录/删除/重索引 | 知识库、文档、切片页面 |
| `POST /api/conversations`、`GET /api/conversations`、`GET /api/conversations/{id}`、`POST /api/chat/stream` | 服务端会话、真实 RAG 生成与 SSE（message_start/delta/citation/done/error） | AI 对话（生成模式） |

`tenantId/userId` 来自 `.env.development.local`，是开发期上下文，不是认证凭据；服务端会校验租户成员和资源归属，但不能宣称生产级租户隔离已实现。侧栏会话历史仍保存在浏览器 localStorage，服务端删除接口尚未实现。

## 页面

`/dashboard` 首页概览 · `/chat` AI 对话 · `/knowledge` 知识库管理 · `/document` 文档管理 ·
`/document/chunks` 切片管理 · `/evaluation` RAG 评估 · `/system/users` 用户管理 · `/system/tenants` 租户管理

## 待开发接口（registry 中 10 项 pending）

清单集中在 `src/api/registry.ts`，页面顶部的「待开发」标签和 Dashboard 的接口表都由它驱动。
后端补接口时：改 `registry.ts` 的 `status`，再把对应页面里 `PendingNotice` 换成真实调用。

包括服务端会话删除、评估任务与历史、统计概览、租户 CRUD、用户 CRUD。其中会话删除受 ADR-012/ADR-008 保留策略 PENDING 约束，页面当前只删除本地记录。

## 目录

```
src/api        请求封装 + 接口清单（registry.ts 是唯一事实来源）
src/components 通用组件（状态灯、待开发提示、Markdown、检索结果列表等）
src/layouts    DefaultLayout：侧边栏 + 顶部栏 + 内容区
src/router     hash 路由，meta.status 标记页面接入程度
src/stores     app / tenant / chat / system（Pinia）
src/types      后端 DTO 与预留契约的类型定义
src/utils      SSE 读取、格式化
src/views      8 个业务页面 + 404
```
