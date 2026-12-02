<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'

import PageHeader from '@/components/PageHeader.vue'
import { isApiError } from '@/api/http'
import {
  adminCreateUser,
  adminDeleteUser,
  adminListUsers,
  adminResetPassword,
  adminUpdateUser
} from '@/api/auth'
import { useAuthStore } from '@/stores/auth'
import { ACCOUNT_STATUS_LABELS, statusLabel, statusTagType } from '@/utils/status'
import type { AdminUserView } from '@/types/domain'

type LoadState = 'loading' | 'ready' | 'error'

const auth = useAuthStore()

const state = ref<LoadState>('loading')
const users = ref<AdminUserView[]>([])
const detail = ref('')
const page = ref(1)
const total = ref(0)

const form = reactive({ username: '', email: '', displayName: '' })
const createDialog = reactive({ visible: false })
const saving = ref(false)
const lastOneTimePassword = ref<{ user: string; password: string } | null>(null)

function openCreate() {
  form.username = ''
  form.email = ''
  form.displayName = ''
  createDialog.visible = true
}

async function load() {
  state.value = 'loading'
  detail.value = ''
  try {
    const result = await adminListUsers({ page: page.value, size: 20 })
    users.value = result.items
    total.value = result.total
    state.value = 'ready'
  } catch (error) {
    state.value = 'error'
    detail.value = isApiError(error) ? error.message : String(error)
    users.value = []
  }
}

async function submit() {
  if (!form.displayName.trim()) {
    ElMessage.warning('请填写显示名')
    return
  }
  if (!form.username.trim() && !form.email.trim()) {
    ElMessage.warning('用户名与邮箱至少填一项')
    return
  }
  saving.value = true
  try {
    const created = await adminCreateUser({
      username: form.username.trim() || undefined,
      email: form.email.trim() || undefined,
      displayName: form.displayName.trim()
    })
    lastOneTimePassword.value = { user: created.user.displayName, password: created.oneTimePassword }
    ElMessage.success('用户已创建，请立即复制一次性初始密码')
    createDialog.visible = false
    form.username = ''
    form.email = ''
    form.displayName = ''
    await load()
  } catch (error) {
    ElMessage.error(isApiError(error) ? error.message : String(error))
  } finally {
    saving.value = false
  }
}

async function toggleStatus(row: AdminUserView) {
  const next = row.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE'
  try {
    await adminUpdateUser(row.id, { status: next })
    ElMessage.success(next === 'DISABLED' ? '已禁用，全部登录令牌已撤销' : '已启用')
    await load()
  } catch (error) {
    ElMessage.error(isApiError(error) ? error.message : String(error))
  }
}

async function resetPassword(row: AdminUserView) {
  try {
    await ElMessageBox.confirm(`为 ${row.displayName} 重新生成一次性初始密码？该用户现有登录将全部失效。`, '确认', { type: 'warning' })
  } catch {
    return
  }
  try {
    const result = await adminResetPassword(row.id)
    lastOneTimePassword.value = { user: row.displayName, password: result.oneTimePassword }
    ElMessage.success('已重置')
    await load()
  } catch (error) {
    ElMessage.error(isApiError(error) ? error.message : String(error))
  }
}

async function remove(row: AdminUserView) {
  try {
    await ElMessageBox.confirm(
      `软删除用户 ${row.displayName}？该用户所有租户访问立即失效（仍是 OWNER 的租户需先转让）。`,
      '确认',
      { type: 'warning' }
    )
  } catch {
    return
  }
  try {
    await adminDeleteUser(row.id)
    ElMessage.success('已删除')
    await load()
  } catch (error) {
    ElMessage.error(isApiError(error) ? error.message : String(error))
  }
}

onMounted(load)
</script>

<template>
  <div class="app-page">
    <PageHeader
      title="用户管理"
      description="全局账号管理（SYSTEM_ADMIN）。关闭公开注册：账号由管理员创建并下发一次性初始密码，首次登录强制改密。"
    >
      <template #actions>
        <el-button :loading="state === 'loading'" @click="load">刷新</el-button>
      </template>
    </PageHeader>

    <el-alert
      v-if="!auth.user?.systemAdmin"
      :closable="false"
      type="warning"
      show-icon
      title="仅 SYSTEM_ADMIN 可访问"
      description="当前账号不是系统管理员；列表请求会返回 403。系统管理员由部署引导创建（BOOTSTRAP_ADMIN_* 环境变量）。"
      style="margin-bottom: 14px"
    />

    <el-alert
      v-if="lastOneTimePassword"
      :closable="true"
      type="success"
      show-icon
      title="一次性初始密码（仅显示这一次）"
      @close="lastOneTimePassword = null"
      style="margin-bottom: 14px"
    >
      <template #default>
        <div>
          用户 <b>{{ lastOneTimePassword.user }}</b> 的初始密码：
          <code class="app-mono" style="font-size: 14px; user-select: all">{{ lastOneTimePassword.password }}</code>
        </div>
      </template>
    </el-alert>

    <div class="app-panel">
      <div class="app-panel__title">
        <div style="display: flex; align-items: center; gap: 10px">
          <span>用户列表（GET /api/admin/users）</span>
          <el-button type="primary" size="small" @click="openCreate">新增用户</el-button>
        </div>
        <span class="app-muted">共 {{ total }} 个账号</span>
      </div>

      <el-table :data="users" size="small" border v-loading="state === 'loading'">
        <el-table-column prop="username" label="用户名" min-width="130" />
        <el-table-column prop="email" label="邮箱" min-width="180" />
        <el-table-column prop="displayName" label="显示名" min-width="120" />
        <el-table-column prop="status" label="状态" width="90">
          <template #default="{ row }">
            <el-tag size="small" :type="statusTagType(row.status)" effect="plain">
              {{ statusLabel(ACCOUNT_STATUS_LABELS, row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="标记" width="150">
          <template #default="{ row }">
            <el-tag v-if="row.systemAdmin" size="small" type="warning" effect="plain">系统管理员</el-tag>
            <el-tag v-if="row.forcePasswordChange" size="small" type="info" effect="plain">待改密</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="210" fixed="right">
          <template #default="{ row }">
            <el-button text size="small" @click="toggleStatus(row)">{{ row.status === 'ACTIVE' ? '禁用' : '启用' }}</el-button>
            <el-button text size="small" @click="resetPassword(row)">重置密码</el-button>
            <el-button text size="small" type="danger" @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <span class="app-muted">
            {{ state === 'error' ? detail : '暂无账号' }}
          </span>
        </template>
      </el-table>
    </div>

    <el-dialog v-model="createDialog.visible" title="新建用户" width="480px">
      <el-form label-width="96px">
        <el-form-item label="用户名">
          <el-input v-model="form.username" placeholder="登录名（与邮箱至少一项）" />
        </el-form-item>
        <el-form-item label="邮箱">
          <el-input v-model="form.email" placeholder="登录邮箱（与用户名至少一项）" />
        </el-form-item>
        <el-form-item label="显示名">
          <el-input v-model="form.displayName" placeholder="展示名称" />
        </el-form-item>
      </el-form>
      <div class="app-muted" style="font-size: 12.5px">
        提交后请求发往 <span class="app-mono">POST /api/admin/users</span>，创建后返回一次性初始密码，服务端只存 Argon2id 哈希
      </div>
      <template #footer>
        <el-button @click="createDialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submit">创建用户</el-button>
      </template>
    </el-dialog>
  </div>
</template>
