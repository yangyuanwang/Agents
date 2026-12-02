import { computed, ref, watch } from 'vue'
import { defineStore } from 'pinia'

import { useAuthStore } from './auth'

const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i

export function isUuid(value: string | null | undefined): value is string {
  return Boolean(value && UUID_PATTERN.test(value.trim()))
}

const CATEGORY_KEY = 'rag-admin.category'

export const useTenantStore = defineStore('tenant', () => {
  const auth = useAuthStore()
  const category = ref(localStorage.getItem(CATEGORY_KEY) || '')

  watch(category, (value) => localStorage.setItem(CATEGORY_KEY, value))

  /**
   * 认证接入后（AUTH-01/TEN-01）：tenantId/userId 不再来自开发环境变量或本地输入，
   * 而是从 JWT Principal（活动租户 tid + 当前用户）派生；切租户走 auth.switchTenant。
   */
  const tenantId = computed(() => auth.activeTenantId || '')
  const createdBy = computed(() => auth.user?.id ?? '')
  const tenantLabel = computed(() => auth.activeMembership?.tenantName || '未选择租户')

  function switchTo(tenantId: string): Promise<void> {
    return auth.switchTenant(tenantId)
  }

  return { tenantId, createdBy, category, tenantLabel, switchTo }
})
