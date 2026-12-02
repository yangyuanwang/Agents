import { request, requestEnvelope } from './http'
import type { Membership, AuthUser, AdminUserView, TenantAdminView, MemberView, KbMemberView } from '@/types/domain'

/** 统一 envelope（ADR-010）：{code,message,data,traceId}。 */
export interface Envelope<T> {
  code: string
  message: string
  data: T
  traceId?: string
}

export interface LoginPayload {
  identifier: string
  password: string
}

/** NEW-AUTH-1：access/refresh 同时在 body 与 HttpOnly Cookie 下发；body 仅供内存保存。 */
export interface AuthPayload {
  accessToken: string
  expiresIn: number
  refreshToken: string
  user: AuthUser
}

export interface SwitchTenantPayload {
  tenantId: string
  accessToken: string
  expiresIn: number
}

export interface UserPage {
  items: AdminUserView[]
  total: number
  page: number
  size: number
}

export interface TenantAdminPage {
  items: TenantAdminView[]
  total: number
  page: number
  size: number
}

// ---------------------------------------------------------------- 认证（AUTH-01）

/** POST /api/auth/login。 */
export function login(payload: LoginPayload): Promise<AuthPayload> {
  return requestEnvelope<AuthPayload>({ method: 'post', url: '/auth/login', data: payload, silent: true })
}

/** POST /api/auth/refresh：Cookie 或 body 中的 refresh 令牌轮换。 */
export function refresh(refreshToken?: string): Promise<AuthPayload> {
  return requestEnvelope<AuthPayload>({
    method: 'post',
    url: '/auth/refresh',
    data: { refreshToken: refreshToken ?? '' },
    silent: true
  })
}

/** POST /api/auth/logout：撤销当前设备族。 */
export function logout(refreshToken?: string): Promise<boolean> {
  return requestEnvelope<boolean>({ method: 'post', url: '/auth/logout', data: { refreshToken: refreshToken ?? '' }, silent: true })
}

/** GET /api/auth/me：当前用户 + 租户成员关系。 */
export function fetchMe(): Promise<{ user: AuthUser; memberships: Membership[] }> {
  return requestEnvelope<{ user: AuthUser; memberships: Membership[] }>({ method: 'get', url: '/auth/me', silent: true })
}

/** POST /api/auth/change-password：成功 204 并撤销全部 refresh。 */
export function changePassword(currentPassword: string, newPassword: string): Promise<void> {
  return request<void>({ method: 'post', url: '/auth/change-password', data: { currentPassword, newPassword }, silent: true })
}

// ---------------------------------------------------------------- 租户（TEN-01）

/** GET /api/tenants：当前用户的成员租户。 */
export function listMyTenants(): Promise<Membership[]> {
  return requestEnvelope<Membership[]>({ method: 'get', url: '/tenants', silent: true })
}

/** POST /api/tenants/{id}/switch：换发含新 tid 的 access token。 */
export function switchTenant(tenantId: string): Promise<SwitchTenantPayload> {
  return requestEnvelope<SwitchTenantPayload>({ method: 'post', url: `/tenants/${tenantId}/switch`, silent: true })
}

/** GET /api/tenants/{id}/members：OWNER/ADMIN 管理面。 */
export function listMembers(tenantId: string): Promise<MemberView[]> {
  return requestEnvelope<MemberView[]>({ method: 'get', url: `/tenants/${tenantId}/members`, silent: true })
}

/** POST /api/tenants/{id}/members：邀请（一次性令牌仅本次返回）。 */
export function inviteMember(
  tenantId: string,
  payload: { email: string; role: string }
): Promise<{ member: MemberView; invitationToken: string; expiresAt: string | null }> {
  return requestEnvelope({ method: 'post', url: `/tenants/${tenantId}/members`, data: payload, silent: true })
}

/** PATCH /api/tenants/{id}/members/{userId}。 */
export function updateMemberRole(tenantId: string, userId: string, role: string): Promise<MemberView> {
  return requestEnvelope<MemberView>({ method: 'patch', url: `/tenants/${tenantId}/members/${userId}`, data: { role }, silent: true })
}

/** DELETE /api/tenants/{id}/members/{userId}。 */
export function removeMember(tenantId: string, userId: string): Promise<void> {
  return request<void>({ method: 'delete', url: `/tenants/${tenantId}/members/${userId}`, silent: true })
}

/** POST /api/tenants/{id}/owner-transfer。 */
export function transferOwnership(tenantId: string, newOwnerUserId: string): Promise<boolean> {
  return requestEnvelope<boolean>({ method: 'post', url: `/tenants/${tenantId}/owner-transfer`, data: { newOwnerUserId }, silent: true })
}

// ---------------------------------------------------------------- SYSTEM_ADMIN 管理面

/** GET /api/admin/users（SYSTEM_ADMIN）。 */
export function adminListUsers(params?: { page?: number; size?: number }): Promise<UserPage> {
  return requestEnvelope<UserPage>({ method: 'get', url: '/admin/users', params: { page: 1, size: 20, ...params }, silent: true })
}

/** POST /api/admin/users：返回用户视图 + 一次性初始密码。 */
export function adminCreateUser(payload: {
  username?: string
  email?: string
  displayName: string
}): Promise<{ user: AdminUserView; oneTimePassword: string }> {
  return requestEnvelope({ method: 'post', url: '/admin/users', data: payload, silent: true })
}

/** POST /api/admin/users/{id}/reset-password（DR-04）。 */
export function adminResetPassword(id: string): Promise<{ oneTimePassword: string }> {
  return requestEnvelope<{ oneTimePassword: string }>({ method: 'post', url: `/admin/users/${id}/reset-password`, silent: true })
}

/** PATCH /api/admin/users/{id}。 */
export function adminUpdateUser(id: string, payload: { displayName?: string; status?: string }): Promise<AdminUserView> {
  return requestEnvelope<AdminUserView>({ method: 'patch', url: `/admin/users/${id}`, data: payload, silent: true })
}

/** DELETE /api/admin/users/{id}（用户须先完成 OWNER 转让）。 */
export function adminDeleteUser(id: string): Promise<void> {
  return request<void>({ method: 'delete', url: `/admin/users/${id}`, silent: true })
}

/** POST /api/admin/tenants（SYSTEM_ADMIN）。ownerUserId 必填（ADR-017：不允许产生无主租户）。 */
export function adminCreateTenant(payload: { name: string; slug: string; ownerUserId: string }): Promise<TenantAdminView> {
  return requestEnvelope<TenantAdminView>({ method: 'post', url: '/admin/tenants', data: payload, silent: true })
}

/** GET /api/admin/tenants。 */
export function adminListTenants(params?: { page?: number; size?: number }): Promise<TenantAdminPage> {
  return requestEnvelope<TenantAdminPage>({ method: 'get', url: '/admin/tenants', params: { page: 1, size: 20, ...params }, silent: true })
}

/** PATCH /api/admin/tenants/{id}。 */
export function adminUpdateTenant(id: string, payload: { name?: string; status?: string }): Promise<TenantAdminView> {
  return requestEnvelope<TenantAdminView>({ method: 'patch', url: `/admin/tenants/${id}`, data: payload, silent: true })
}

// ---------------------------------------------------------------- KB 成员（NEW-KB-1）

export function listKbMembers(kbId: string): Promise<KbMemberView[]> {
  return requestEnvelope<KbMemberView[]>({ method: 'get', url: `/knowledge-bases/${kbId}/members`, silent: true })
}

export function grantKbMember(kbId: string, payload: { userId: string; role: string }): Promise<KbMemberView> {
  return requestEnvelope<KbMemberView>({ method: 'post', url: `/knowledge-bases/${kbId}/members`, data: payload, silent: true })
}

export function updateKbMemberRole(kbId: string, userId: string, role: string): Promise<KbMemberView> {
  return requestEnvelope<KbMemberView>({ method: 'patch', url: `/knowledge-bases/${kbId}/members/${userId}`, data: { role }, silent: true })
}

export function revokeKbMember(kbId: string, userId: string): Promise<void> {
  return request<void>({ method: 'delete', url: `/knowledge-bases/${kbId}/members/${userId}`, silent: true })
}
