<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'

import PageHeader from '@/components/PageHeader.vue'
import { systemApiBase as adminApiBase } from '@/api/system'
import {
  adminCreateTenant,
  adminListTenants,
  adminListUsers,
  adminUpdateTenant,
  inviteMember,
  listMembers,
  listMyTenants,
  removeMember,
  transferOwnership,
  updateMemberRole
} from '@/api/auth'
import { isApiError } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { ACCOUNT_STATUS_LABELS, MEMBERSHIP_STATUS_LABELS, statusLabel, statusTagType } from '@/utils/status'
import type { AdminUserView, MemberView, Membership, TenantAdminView } from '@/types/domain'

type LoadState = 'loading' | 'ready' | 'error'

const auth = useAuthStore()

const state = ref<LoadState>('loading')
const tenants = ref<TenantAdminView[]>([])
const detail = ref('')

// SYSTEM_ADMIN 新建租户
const form = reactive({ name: '', slug: '', ownerUserId: '' })
const saving = ref(false)
// 首个 OWNER 候选（ADR-017：必选，杜绝无主租户）
const ownerCandidates = ref<AdminUserView[]>([])
const ownerLoading = ref(false)

async function loadOwnerCandidates() {
  ownerLoading.value = true
  try {
    const page = await adminListUsers({ page: 1, size: 100 })
    ownerCandidates.value = page.items
  } catch {
    ownerCandidates.value = [] // 静默降级：页面本身 SYSTEM_ADMIN 专用，列表失败时仍展示空下拉
  } finally {
    ownerLoading.value = false
  }
}

// 成员管理（OWNER/ADMIN）
const myMemberships = ref<Membership[]>([])
const manageTenantId = ref(auth.activeTenantId || '')
const members = ref<MemberView[]>([])
const membersLoading = ref(false)
const inviteForm = reactive({ email: '', role: 'MEMBER' })
const inviting = ref(false)
const lastInvitation = ref<{ email: string; token: string } | null>(null)

const canManage = computed(() => ['OWNER', 'ADMIN'].includes(auth.activeMembership?.role ?? ''))

async function load() {
  state.value = 'loading'
  detail.value = ''
  try {
    const adminResult = await adminListTenants({ page: 1, size: 50 })
    tenants.value = adminResult.items
    try {
      myMemberships.value = await listMyTenants()
    } catch {
      myMemberships.value = []
    }
    state.value = 'ready'
    if (!manageTenantId.value && myMemberships.value.length > 0) {
      manageTenantId.value = myMemberships.value[0].tenantId
    }
    if (manageTenantId.value) {
      await loadMembers()
    }
  } catch (error) {
    state.value = 'error'
    detail.value = isApiError(error) ? error.message : String(error)
    tenants.value = []
  }
}

async function loadMembers() {
  if (!manageTenantId.value) return
  membersLoading.value = true
  try {
    members.value = await listMembers(manageTenantId.value)
  } catch (error) {
    members.value = []
    ElMessage.error(isApiError(error) ? error.message : String(error))
  } finally {
    membersLoading.value = false
  }
}

async function submit() {
  if (!form.name.trim() || !form.slug.trim()) {
    ElMessage.warning('租户名称与 slug 都要填写')
    return
  }
  // 与后端 @Pattern 一致：^[a-z0-9][a-z0-9-]{0,99}$，提前给出具体提示而不是笼统的"请求参数校验失败"
  if (!/^[a-z0-9][a-z0-9-]{0,99}$/.test(form.slug.trim())) {
    ElMessage.warning('slug 仅允许小写字母/数字/连字符，且以字母或数字开头（如 chem-safety）')
    return
  }
  if (!form.ownerUserId) {
    ElMessage.warning('请选择首个 OWNER：不指定会产生无法管理的无主租户')
    return
  }
  saving.value = true
  try {
    await adminCreateTenant({
      name: form.name.trim(),
      slug: form.slug.trim(),
      ownerUserId: form.ownerUserId
    })
    ElMessage.success('租户已创建')
    form.name = ''
    form.slug = ''
    form.ownerUserId = ''
    await load()
  } catch (error) {
    ElMessage.error(isApiError(error) ? error.message : String(error))
  } finally {
    saving.value = false
  }
}

async function toggleTenant(row: TenantAdminView) {
  const next = row.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE'
  try {
    await adminUpdateTenant(row.id, { status: next })
    ElMessage.success(next === 'DISABLED' ? '已停用：全部业务读写被拒绝' : '已启用')
    await load()
  } catch (error) {
    ElMessage.error(isApiError(error) ? error.message : String(error))
  }
}

async function invite() {
  if (!inviteForm.email.trim()) {
    ElMessage.warning('请填写被邀请用户的邮箱')
    return
  }
  inviting.value = true
  try {
    const result = await inviteMember(manageTenantId.value, { email: inviteForm.email.trim(), role: inviteForm.role })
    lastInvitation.value = { email: inviteForm.email.trim(), token: result.invitationToken }
    ElMessage.success('邀请已创建（一次性令牌，7 日有效）')
    inviteForm.email = ''
    await loadMembers()
  } catch (error) {
    ElMessage.error(isApiError(error) ? error.message : String(error))
  } finally {
    inviting.value = false
  }
}

async function changeRole(row: MemberView, role: string) {
  try {
    await updateMemberRole(manageTenantId.value, row.userId, role)
    ElMessage.success('角色已更新')
    await loadMembers()
  } catch (error) {
    ElMessage.error(isApiError(error) ? error.message : String(error))
  }
}

async function revoke(row: MemberView) {
  try {
    await ElMessageBox.confirm(`移除成员 ${row.displayName || row.userId}？其所有 KB 授权与访问立即失效。`, '确认', { type: 'warning' })
  } catch {
    return
  }
  try {
    await removeMember(manageTenantId.value, row.userId)
    ElMessage.success('已移除')
    await loadMembers()
  } catch (error) {
    ElMessage.error(isApiError(error) ? error.message : String(error))
  }
}

async function transfer(row: MemberView) {
  try {
    await ElMessageBox.confirm(
      `把 OWNER 转让给 ${row.displayName || row.userId}？你将降为 ADMIN，操作在单事务内完成。`,
      '确认转让',
      { type: 'warning' }
    )
  } catch {
    return
  }
  try {
    await transferOwnership(manageTenantId.value, row.userId)
    ElMessage.success('OWNER 已转让')
    await loadMembers()
    myMemberships.value = await listMyTenants()
  } catch (error) {
    ElMessage.error(isApiError(error) ? error.message : String(error))
  }
}

onMounted(() => {
  void load()
  void loadOwnerCandidates()
})
</script>

<template>
  <div class="app-page">
    <PageHeader
      title="租户与成员管理"
      description="SYSTEM_ADMIN 管理租户元数据（POST /api/admin/tenants）；OWNER/ADMIN 管理成员邀请、角色与 OWNER 转让（NEW-TEN-1..3）。每租户恰一名 OWNER，最后 OWNER 不可移除。"
    >
      <template #actions>
        <el-button :loading="state === 'loading'" @click="load">刷新</el-button>
      </template>
    </PageHeader>

    <el-alert
      v-if="lastInvitation"
      :closable="true"
      type="success"
      show-icon
      title="邀请令牌（仅显示这一次）"
      @close="lastInvitation = null"
      style="margin-bottom: 14px"
    >
      <template #default>
        <div>
          请把以下一次性邀请链接离线发给 <b>{{ lastInvitation.email }}</b>（7 日内有效）：
          <div class="app-mono" style="margin-top: 6px; word-break: break-all; user-select: all">
            {{ adminApiBase }}/tenants/{{ manageTenantId }}/invitations/{{ lastInvitation.token }}/accept
          </div>
        </div>
      </template>
    </el-alert>

    <div class="app-panel">
      <div class="app-panel__title">
        <span>租户列表（SYSTEM_ADMIN）</span>
        <span class="app-muted">共 {{ tenants.length }} 个租户</span>
      </div>

      <el-table :data="tenants" size="small" border v-loading="state === 'loading'">
        <el-table-column prop="name" label="名称" min-width="160" />
        <el-table-column prop="slug" label="slug" min-width="140" class-name="app-mono" />
        <el-table-column prop="status" label="状态" width="100">
          <template #default="{ row }">
            <el-tag size="small" :type="statusTagType(row.status)" effect="plain">
              {{ statusLabel(ACCOUNT_STATUS_LABELS, row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="createdAt" label="创建时间" min-width="160" />
        <el-table-column label="操作" width="110" fixed="right">
          <template #default="{ row }">
            <el-button text size="small" @click="toggleTenant(row)">{{ row.status === 'ACTIVE' ? '停用' : '启用' }}</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <span class="app-muted">
            {{ state === 'error' ? detail : '暂无租户（或当前账号不是 SYSTEM_ADMIN，列表请求返回 403）' }}
          </span>
        </template>
      </el-table>
    </div>

    <div class="app-panel">
      <div class="app-panel__title">
        <span>新建租户（POST /api/admin/tenants）</span>
        <span class="app-muted">slug 唯一；必须指定首个 OWNER（否则会产生无人管理的租户）</span>
      </div>
      <el-form label-width="120px" style="max-width: 620px">
        <el-form-item label="租户名称">
          <el-input v-model="form.name" placeholder="例如：化工安全技术部" />
        </el-form-item>
        <el-form-item label="slug">
          <el-input v-model="form.slug" placeholder="小写字母/数字/连字符，如 chem-safety" class="app-mono" />
        </el-form-item>
        <el-form-item label="首个 OWNER">
          <el-select
            v-model="form.ownerUserId"
            filterable
            :loading="ownerLoading"
            placeholder="选择一个用户作为租户主"
            style="width: 100%"
          >
            <el-option
              v-for="item in ownerCandidates"
              :key="item.id"
              :label="`${item.displayName}（${item.username ?? item.id}）`"
              :value="item.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button :loading="saving" type="primary" @click="submit">创建租户</el-button>
        </el-form-item>
      </el-form>
    </div>

    <div class="app-panel">
      <div class="app-panel__title">
        <span>成员管理（OWNER/ADMIN）</span>
        <span class="app-muted">
          {{ canManage ? '你对当前租户有成员管理权' : '当前租户角色无成员管理权（请求会返回 403）' }}
        </span>
      </div>

      <el-form inline>
        <el-form-item label="管理租户">
          <el-select v-model="manageTenantId" style="width: 320px" @change="loadMembers">
            <el-option
              v-for="item in myMemberships.filter((m) => m.status === 'ACTIVE')"
              :key="item.tenantId"
              :label="`${item.tenantName}（${item.role}）`"
              :value="item.tenantId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="邀请邮箱">
          <el-input v-model="inviteForm.email" placeholder="已存在用户的邮箱" style="width: 240px" />
        </el-form-item>
        <el-form-item label="角色">
          <el-select v-model="inviteForm.role" style="width: 120px">
            <el-option label="ADMIN" value="ADMIN" />
            <el-option label="MEMBER" value="MEMBER" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="inviting" @click="invite">邀请成员</el-button>
        </el-form-item>
      </el-form>

      <el-table :data="members" size="small" border v-loading="membersLoading">
        <el-table-column prop="displayName" label="显示名" min-width="120" />
        <el-table-column prop="username" label="用户名" min-width="120" />
        <el-table-column prop="email" label="邮箱" min-width="180" />
        <el-table-column prop="memberStatus" label="状态" width="100">
          <template #default="{ row }">
            <el-tag size="small" :type="statusTagType(row.memberStatus)" effect="plain">
              {{ statusLabel(MEMBERSHIP_STATUS_LABELS, row.memberStatus) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="role" label="角色" width="130">
          <template #default="{ row }">
            <el-select
              v-if="row.role !== 'OWNER' && canManage"
              :model-value="row.role"
              size="small"
              @change="(value: string) => changeRole(row, value)"
            >
              <el-option label="ADMIN" value="ADMIN" />
              <el-option label="MEMBER" value="MEMBER" />
            </el-select>
            <el-tag v-else size="small" type="warning" effect="plain">{{ row.role }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <el-button
              v-if="auth.activeMembership?.role === 'OWNER' && row.userId !== auth.user?.id && row.memberStatus === 'ACTIVE'"
              text
              size="small"
              @click="transfer(row)"
            >
              转让 OWNER
            </el-button>
            <el-button v-if="row.role !== 'OWNER'" text size="small" type="danger" @click="revoke(row)">移除</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <span class="app-muted">暂无成员（或无管理权）</span>
        </template>
      </el-table>
      <p class="app-muted" style="font-size: 12px; margin-bottom: 0">
        被邀请用户登录后凭一次性令牌调用 POST /api/tenants/{id}/invitations/{token}/accept 激活成员关系。
      </p>
    </div>
  </div>
</template>
