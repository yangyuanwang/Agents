<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter, type RouteRecordRaw } from 'vue-router'

import StatusLight from '@/components/StatusLight.vue'
import { ElMessage } from 'element-plus'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import { useSystemStore } from '@/stores/system'
import { useTenantStore } from '@/stores/tenant'

interface MenuEntry {
  path: string
  title: string
  icon: string
  group: string
  status: string
}

const route = useRoute()
const router = useRouter()
const app = useAppStore()
const system = useSystemStore()
const auth = useAuthStore()
const tenant = useTenantStore()

const compact = ref(false)
const switchingTenant = ref(false)

const activeTenants = computed(() => auth.memberships.filter((item) => item.status === 'ACTIVE'))
const avatarText = computed(() => (auth.user?.displayName ?? auth.user?.username ?? '?').slice(0, 1).toUpperCase())

const menuEntries = computed<MenuEntry[]>(() => {
  const root = router.options.routes.find((item) => item.path === '/') as RouteRecordRaw | undefined
  const children = root?.children ?? []
  return children
    .filter((child) => Boolean(child.meta)
      && child.meta?.hidden !== true
      && (child.meta?.systemAdminOnly !== true || auth.user?.systemAdmin === true))
    .map((child) => ({
      path: `/${String(child.path).replace(/^\//, '')}`,
      title: String(child.meta?.title ?? child.path),
      icon: String(child.meta?.icon ?? 'Menu'),
      group: String(child.meta?.group ?? '其他'),
      status: String(child.meta?.status ?? 'available')
    }))
})

const groups = computed(() => {
  const map = new Map<string, MenuEntry[]>()
  for (const entry of menuEntries.value) {
    const list = map.get(entry.group)
    if (list) {
      list.push(entry)
    } else {
      map.set(entry.group, [entry])
    }
  }
  return [...map.entries()].map(([name, items]) => ({ name, items }))
})

const currentTitle = computed(() => String(route.meta.title ?? ''))

function statusTag(status: string): { label: string; type: 'success' | 'warning' | 'primary' } {
  if (status === 'available') {
    return { label: '已接入', type: 'success' }
  }
  if (status === 'pending') {
    return { label: '待开发', type: 'warning' }
  }
  return { label: '部分接入', type: 'primary' }
}

function onResize() {
  compact.value = window.innerWidth < 960
  if (compact.value) {
    app.sidebarCollapsed = true
  }
}

async function onTenantCommand(command: string | number | object) {
  if (command === 'logout') {
    await onLogout()
    return
  }
  await onSwitchTenant(String(command))
}

async function onSwitchTenant(tenantId: string) {
  if (tenantId === auth.activeTenantId) return
  switchingTenant.value = true
  try {
    await tenant.switchTo(tenantId)
    ElMessage.success('已切换租户')
    // 租户上下文变了，当前页面的数据需要按新租户重新拉取
    await router.replace({ path: route.path, query: { __t: Date.now().toString() } })
    window.location.reload()
  } finally {
    switchingTenant.value = false
  }
}

async function onLogout() {
  await auth.logout()
  await router.replace({ name: 'login' })
}

onMounted(() => {
  onResize()
  window.addEventListener('resize', onResize)
  if (system.state === 'checking') {
    void system.refresh()
  }
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', onResize)
})
</script>

<template>
  <div class="layout">
    <aside class="layout__aside" :class="{ 'is-collapsed': app.sidebarCollapsed }">
      <div class="layout__brand">
        <span class="layout__logo">RAG</span>
        <span v-if="!app.sidebarCollapsed" class="layout__brand-text">知识库管理平台</span>
      </div>

      <el-scrollbar class="layout__nav">
        <el-menu
          :default-active="route.path"
          :collapse="app.sidebarCollapsed"
          :collapse-transition="false"
          router
          class="layout__menu"
        >
          <template v-for="group in groups" :key="group.name">
            <div v-if="!app.sidebarCollapsed" class="layout__group">{{ group.name }}</div>
            <el-menu-item v-for="entry in group.items" :key="entry.path" :index="entry.path">
              <el-icon><component :is="entry.icon" /></el-icon>
              <template #title>
                <span class="layout__item-text">{{ entry.title }}</span>
                <el-tag :type="statusTag(entry.status).type" size="small" effect="plain">
                  {{ statusTag(entry.status).label }}
                </el-tag>
              </template>
            </el-menu-item>
          </template>
        </el-menu>
      </el-scrollbar>
    </aside>

    <div class="layout__body">
      <header class="layout__header">
        <div class="layout__header-left">
          <el-button text @click="app.toggleSidebar">
            <el-icon :size="18"><Fold v-if="!app.sidebarCollapsed" /><Expand v-else /></el-icon>
          </el-button>
          <span class="layout__crumb">{{ currentTitle }}</span>
        </div>

        <div class="layout__header-right">
          <div class="layout__tenant">
            <el-dropdown trigger="click" @command="onTenantCommand">
              <span class="layout__tenant-trigger">
                <el-tag size="small" type="primary" effect="plain">租户：{{ tenant.tenantLabel }}</el-tag>
                <el-icon><ArrowDown /></el-icon>
              </span>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item
                    v-for="item in activeTenants"
                    :key="item.tenantId"
                    :command="item.tenantId"
                    :disabled="item.tenantId === auth.activeTenantId"
                  >
                    {{ item.tenantName }}（{{ item.role }}）
                  </el-dropdown-item>
                  <el-dropdown-item v-if="activeTenants.length === 0" disabled>暂无可用租户</el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </div>
          <el-button size="small" text :loading="system.state === 'checking'" @click="system.refresh()">
            <el-icon><Refresh /></el-icon>
          </el-button>
          <StatusLight :state="system.state" :text="system.statusText" />
          <el-dropdown trigger="click">
            <span class="layout__user-trigger">
              <el-avatar :size="26">{{ avatarText }}</el-avatar>
            </span>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item disabled>
                  {{ auth.user?.displayName }}（{{ auth.activeMembership?.role ?? '无租户角色' }}）
                </el-dropdown-item>
                <el-dropdown-item v-if="auth.user?.systemAdmin" disabled>系统管理员</el-dropdown-item>
                <el-dropdown-item divided command="logout">退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </header>

      <main class="layout__main">
        <RouterView v-slot="{ Component }">
          <transition name="fade" mode="out-in">
            <component :is="Component" />
          </transition>
        </RouterView>
      </main>
    </div>
  </div>
</template>

<style scoped>
.layout {
  display: flex;
  height: 100%;
  overflow: hidden;
}

.layout__aside {
  width: 224px;
  flex: 0 0 auto;
  background: var(--app-sidebar-bg);
  color: var(--app-sidebar-text);
  display: flex;
  flex-direction: column;
  transition: width 0.2s ease;
}

.layout__aside.is-collapsed {
  width: 64px;
}

.layout__brand {
  height: 56px;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 16px;
  border-bottom: 1px solid rgba(255, 255, 255, 0.08);
}

.layout__logo {
  width: 30px;
  height: 30px;
  border-radius: 8px;
  background: var(--app-brand);
  color: #fff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-weight: 700;
  font-size: 12px;
  flex: 0 0 auto;
}

.layout__brand-text {
  font-size: 13.5px;
  font-weight: 600;
  color: #f1f5f9;
  white-space: nowrap;
}

.layout__nav {
  flex: 1;
  min-height: 0;
}

.layout__group {
  padding: 14px 16px 6px;
  font-size: 11.5px;
  letter-spacing: 0.06em;
  color: #64748b;
  text-transform: uppercase;
}

.layout__menu {
  border-right: none;
  background: transparent;
  --el-menu-bg-color: transparent;
  --el-menu-text-color: #cbd5e1;
  --el-menu-hover-bg-color: rgba(255, 255, 255, 0.06);
  --el-menu-active-color: #ffffff;
}

.layout__menu:not(.el-menu--collapse) {
  width: 224px;
}

.layout__item-text {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.layout__body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.layout__header {
  height: 56px;
  flex: 0 0 auto;
  background: #fff;
  border-bottom: 1px solid var(--app-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 0 18px;
}

.layout__header-left {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.layout__crumb {
  font-weight: 600;
  font-size: 15px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.layout__header-right {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: nowrap;
}

.layout__tenant {
  display: flex;
  align-items: center;
  gap: 6px;
}

.layout__tenant-trigger,
.layout__user-trigger {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  cursor: pointer;
  user-select: none;
}

.layout__main {
  flex: 1;
  min-height: 0;
  overflow: auto;
  padding: 20px 22px 28px;
}

:deep(.el-menu-item .el-tag) {
  margin-left: 8px;
}

.fade-enter-active,
.fade-leave-active {
  transition: opacity 0.15s ease;
}

.fade-enter-from,
.fade-leave-to {
  opacity: 0;
}

@media (max-width: 768px) {
  .layout__main {
    padding: 14px;
  }
}
</style>
