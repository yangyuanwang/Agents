# Agents 项目工作空间

`Workspace/` 是 `Agents/` 根目录下前后端工程的统一知识库，不是独立应用。当前工程包括 Vue 前端 `frontend/` 和 Spring Boot 后端 `spring-ai-qdrant-rag/`。实现现状以源码和配置为准。

## 文档导航

- [`requirements/V1.0-final-baseline.md`](requirements/V1.0-final-baseline.md)：**V1.0 需求定稿（唯一权威）**：范围、权限、FR、状态机、接口、迁移、验收及矛盾裁定。
- [`requirements/README.md`](requirements/README.md)：当前实现事实、已验证边界和历史需求导航。
- [`design/README.md`](design/README.md)：V1.0 补充设计包（技术草案）：评估、Dashboard、Chat 生命周期/SSE、模型迁移、配额/审计/生命周期、KB 配置/提示词/反馈及 V10+ Schema 草案；业务结论以定稿为准，均未实现、未执行 DDL。
- [`architecture/README.md`](architecture/README.md)：架构、接口、RAG 流程和安全现状。
- [`architecture/consistency-analysis.md`](architecture/consistency-analysis.md)：13 项决策的一致性分析、冲突和 PENDING 清单。
- [`database/README.md`](database/README.md)：MySQL/Qdrant 现状及待确认的业务关系。
- [`development/README.md`](development/README.md)、[`development/tech-stack.md`](development/tech-stack.md)：开发约定与技术栈基线。
- [`integration/frontend-backend-contract.md`](integration/frontend-backend-contract.md)：前端工程规范与前后端接口契约；后续所有业务接口开发必须遵循，涵盖 registry 状态、DTO 转换、统一请求响应、SSE 与真实接口验证。
- [`decisions/README.md`](decisions/README.md)：ADR-001 至 ADR-013 索引和决策记录约定。
- [`tasks/README.md`](tasks/README.md)：建议开发阶段与优先级任务。

协作规则见根目录 [`AGENTS.md`](../AGENTS.md)。每项任务先读根规则与本文件，再按需选择相关文档。

## 当前概况

- 前端 Vue 管理界面包含 Dashboard、对话、知识库、文档/切片、评估、用户和租户页面；页面存在不等于后端已支持。
- 后端 Spring Boot 3.5.7 + Spring AI 1.1.0，已实现向量检索、知识库/文件/文档/版本/切片管理、同步与异步文档处理、Chat/RAG 会话与 SSE 流，以及 Actuator health/info。
- Qdrant 由 Docker Compose 提供，HTTP 6333、gRPC 6334，命名卷持久化。
- MySQL `rag` 已由 Flyway 建立业务表，并通过 MyBatis-Plus Mapper 接入；结构以 `database/` 文档和迁移为准。
- Chat 已实现会话创建/列表/详情、消息与 citation 持久化、真实 RAG 检索和 `message_start/delta/citation/done/error` SSE。侧栏历史仍为 localStorage，服务端会话删除及部分 ADR-008 PENDING 规则未实现。
- 登录、refresh/logout、用户/租户管理和后端授权已实现并由 S1-02/S1-03 隔离测试覆盖；普通租户 API 的 tenant 上下文来自 JWT 并逐请求检查租户/成员/资源范围，SYSTEM_ADMIN 不默认读取租户内容。Q-01 多租户 Refresh 会话、Q-02/03/04 精确语义及配额/保留/评估门槛均已在 `requirements/V1.0-final-baseline.md` 定稿；评估、配额及其他阶段能力仍待实现。

## 维护原则

区分已实现、已规划、待确认。数据库结构变化同步更新结构基准和迁移说明；API、业务流程及架构变化同步更新相关文档。未经授权不执行数据库初始化或清理。
