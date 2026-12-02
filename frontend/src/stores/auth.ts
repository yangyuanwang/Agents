import { computed, ref } from 'vue'
import { defineStore } from 'pinia'

import * as authApi from '@/api/auth'
import { clearAccessToken, setAccessToken } from '@/api/token'
import { isApiError } from '@/api/http'
import type { AuthUser, Membership } from '@/types/domain'

/** 活动租户选择持久化（仅存租户 id，不存任何令牌）。 */
const ACTIVE_TENANT_KEY = 'rag-admin.activeTenantId'

/**
 * 登录态与可信身份。access token 只存内存（页面刷新后用 HttpOnly Cookie 静默恢复），
 * 活动租户通过 /api/tenants/{id}/switch 换发 JWT tid claim，是所有业务接口的租户边界。
 */
export const useAuthStore = defineStore('auth', () => {
  const user = ref<AuthUser | null>(null)
  const memberships = ref<Membership[]>([])
  const activeTenantId = ref(localStorage.getItem(ACTIVE_TENANT_KEY) || '')
  const forcePasswordChange = ref(false)
  const loaded = ref(false)

  const activeMembership = computed(() =>
    memberships.value.find((item) => item.tenantId === activeTenantId.value && item.status === 'ACTIVE')
  )

  const isAuthenticated = computed(() => user.value !== null)

  function persistActiveTenant(value: string) {
    activeTenantId.value = value
    if (value) {
      localStorage.setItem(ACTIVE_TENANT_KEY, value)
    } else {
      localStorage.removeItem(ACTIVE_TENANT_KEY)
    }
  }

  /** 用 Cookie 里的 refresh token 恢复会话（页面刷新后调用）。 */
  async function restore(): Promise<boolean> {
    try {
      const payload = await authApi.refresh()
      setAccessToken(payload.accessToken)
      user.value = payload.user
      forcePasswordChange.value = payload.user.forcePasswordChange
      const me = await authApi.fetchMe()
      memberships.value = me.memberships
      loaded.value = true
      if (!memberships.value.some((item) => item.tenantId === activeTenantId.value && item.status === 'ACTIVE')) {
        const firstActive = me.memberships.find((item) => item.status === 'ACTIVE')
        persistActiveTenant(firstActive?.tenantId ?? '')
      }
      return true
    } catch {
      setAccessToken(null)
      user.value = null
      memberships.value = []
      loaded.value = true
      return false
    }
  }

  async function login(identifier: string, password: string): Promise<void> {
    const payload = await authApi.login({ identifier, password })
    setAccessToken(payload.accessToken)
    user.value = payload.user
    forcePasswordChange.value = payload.user.forcePasswordChange
    const me = await authApi.fetchMe()
    memberships.value = me.memberships
    if (!memberships.value.some((item) => item.tenantId === activeTenantId.value && item.status === 'ACTIVE')) {
      const firstActive = me.memberships.find((item) => item.status === 'ACTIVE')
      persistActiveTenant(firstActive?.tenantId ?? '')
    }
  }

  /** 切换活动租户：后端校验成员关系并换发含新 tid 的 access token。 */
  async function switchTenant(tenantId: string): Promise<void> {
    const payload = await authApi.switchTenant(tenantId)
    setAccessToken(payload.accessToken)
    persistActiveTenant(tenantId)
  }

  async function changePassword(currentPassword: string, newPassword: string): Promise<void> {
    await authApi.changePassword(currentPassword, newPassword)
    forcePasswordChange.value = false
  }

  async function logout(): Promise<void> {
    try {
      await authApi.logout()
    } catch {
      // 后端注销失败也要清理本地状态
    }
    clearAccessToken()
    user.value = null
    memberships.value = []
    forcePasswordChange.value = false
    persistActiveTenant('')
  }

  function isForbidden(error: unknown): boolean {
    return isApiError(error) && error.status === 403
  }

  return {
    user,
    memberships,
    activeTenantId,
    activeMembership,
    forcePasswordChange,
    loaded,
    isAuthenticated,
    restore,
    login,
    switchTenant,
    changePassword,
    logout,
    isForbidden
  }
})
