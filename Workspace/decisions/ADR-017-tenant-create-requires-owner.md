# ADR-017：创建租户必须指定首个 OWNER

## 状态

Accepted（2026-11-29，项目所有者在开发会话中确认）

## 决策背景

SYSTEM_ADMIN 创建租户接口（NEW-TEN-1）最初把 `ownerUserId` 设计为可选。而成员邀请（NEW-TEN-2）只有目标租户的 OWNER/ADMIN 才能发起，SYSTEM_ADMIN 按引导管理员设计（DR-02）不自动持有任何租户成员身份。两者叠加产生一个死循环漏洞：

- 创建租户时不填 `ownerUserId` → 租户零成员；
- 没有任何 OWNER/ADMIN → 无人能发邀请；
- 系统中不存在为无主租户补挂成员的接口 → 只能直接改数据库。

该漏洞已在本地开发环境实际产生两个无主租户（"上海科技公司"、"演示租户"），只能用 SQL 手工修复。

## 决策内容

1. NEW-TEN-1 请求体的 `ownerUserId` 改为**必填**（DTO `@NotNull`），缺失时返回 400 参数校验错误。
2. 前端新建租户表单将"用户 UUID 手填输入框"替换为**用户下拉选择**（复用 GET /api/admin/users），提交前必选校验。
3. **不新增** SYSTEM_ADMIN 专用的租户成员管理接口（备选方案见下）。
4. 存量两个无主租户用一次性 SQL 补挂 OWNER（本地开发数据修复，不属于迁移脚本，不进入 `Workspace/database/` 迁移序列）。

## 备选方案

- **保留可选 + 新增 SYSTEM_ADMIN 补挂成员接口**：可事后修复无主租户，但扩大 SYSTEM_ADMIN 的权限面（越过 OWNER/ADMIN 直接操作成员关系），需要更多授权测试与决策记录；且"先建空租户再补人"的场景没有真实需求支撑。否决。
- **仅前端改进（用户选择器 + 创建前警告）**：不改后端契约，API 层仍可绕过制造无主租户。否决。

## 决策理由

（分析补充）租户创建后必须有主是 NEW-TEN-1 既有验收不变式（"唯一 slug 且 owner 成员存在"）的自然推论；在创建入口强制满足该不变式，比事后补救机制更简单且不扩大权限面。租户建错时的兜底是已有的 SYSTEM_ADMIN 删除租户接口（NEW-TEN-1 系），删除重建即可。

## 影响及约束

- `POST /api/admin/tenants` 契约变更：`{name, slug, ownerUserId}`，ownerUserId 必填；`Workspace/requirements/V1.0-interface-and-trace.md` 的 NEW-TEN-1 行与 `Workspace/integration/frontend-backend-contract.md` 的 `admin.tenants` 行已同步。
- 集成测试需覆盖 400（缺 ownerUserId）路径，原 403/409 用例请求体需补 `ownerUserId` 以保持原断言语义。
- 前端创建租户必须先存在候选用户；账号由管理员创建下发（baseline 域 1/2），与该前置无冲突。
- 不影响 NEW-TEN-2 邀请、NEW-TEN-3 OWNER 转让与"最后 OWNER 不可移除"不变式。

## 相关决策

- ADR-001 用户与租户成员关系（成员关系模型）
- ADR-002 Spring Security 与 JWT 认证（引导管理员不持有租户身份）
- ADR-003 租户和知识库授权（成员管理仅 OWNER/ADMIN）

## 尚未解决的问题

- 无 PENDING 项。
