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
import { formatDateTime } from '@/utils/format'
import type { AdminUserView, MemberView, Membership, TenantAdminView } from '@/types/domain'

type LoadState = 'loading' | 'ready' | 'error'

const auth = useAuthStore()

const state = ref<LoadState>('loading')
const tenants = ref<TenantAdminView[]>([])
const detail = ref('')

// SYSTEM_ADMIN 新建租户（弹窗）
const createDialog = reactive({ visible: false })
const form = reactive({ name: '', slug: '', ownerUserId: '' })
const saving = ref(false)
// 首个 OWNER 候选（ADR-017：必选，杜绝无主租户）
const ownerCandidates = ref<AdminUserView[]>([])
const ownerLoading = ref(false)

function openCreate() {
  form.name = ''
  form.slug = ''
  form.ownerUserId = ''
  createDialog.visible = true
}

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

// 成员管理：行内入口 + 右侧抽屉；仅对该租户的 ACTIVE OWNER/ADMIN 开放（后端 requireTenantRole(ADMIN)）
const myMemberships = ref<Membership[]>([])
const membersDrawer = reactive({ visible: false, tenantId: '', tenantName: '' })
const members = ref<MemberView[]>([])
const membersLoading = ref(false)
const membersError = ref('')
const inviteForm = reactive({ email: '', role: 'MEMBER' })
const inviting = ref(false)
const lastInvitation = ref<{ email: string; token: string; tenantId: string } | null>(null)

/** 我可管理的租户 → 我的角色（OWNER/ADMIN）。 */
const manageableRoles = computed(() => {
  const map = new Map<string, string>()
  for (const item of myMemberships.value) {
    if (item.status === 'ACTIVE' && (item.role === 'OWNER' || item.role === 'ADMIN')) {
      map.set(item.tenantId, item.role)
    }
  }
  return map
})

const selectedRole = computed(() => manageableRoles.value.get(membersDrawer.tenantId) ?? '')
const canManage = computed(() => selectedRole.value === 'OWNER' || selectedRole.value === 'ADMIN')
const isOwner = computed(() => selectedRole.value === 'OWNER')

/** 行内「成员」入口不可用时的原因；空串表示可点。用于 tooltip 和禁用态。 */
function memberEntryHint(row: TenantAdminView): string {
  if (!manageableRoles.value.has(row.id)) {
    return '你不是该租户的 OWNER/ADMIN，无成员管理权'
  }
  if (row.status !== 'ACTIVE') {
    return '租户已停用：启用后才能管理成员'
  }
  return ''
}

function openMembers(row: TenantAdminView) {
  membersDrawer.tenantId = row.id
  membersDrawer.tenantName = row.name
  membersDrawer.visible = true
  membersError.value = ''
  void loadMembers()
}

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
  } catch (error) {
    state.value = 'error'
    detail.value = isApiError(error) ? error.message : String(error)
    tenants.value = []
  }
}

async function loadMembers() {
  if (!membersDrawer.tenantId) return
  membersLoading.value = true
  membersError.value = ''
  try {
    members.value = await listMembers(membersDrawer.tenantId)
  } catch (error) {
    members.value = []
    // 后端对非 ACTIVE 租户统一返回 404 NOT_FOUND（requireTenantRole），这里给出可操作的提示。
    if (isApiError(error) && error.code === 'NOT_FOUND') {
      membersError.value = '该租户已停用或已删除，成员管理不可用。请在租户列表中启用该租户后再试。'
    } else {
      membersError.value = isApiError(error) ? error.message : String(error)
    }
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
    createDialog.visible = false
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
    const result = await inviteMember(membersDrawer.tenantId, {
      email: inviteForm.email.trim(),
      role: inviteForm.role
    })
    lastInvitation.value = { email: inviteForm.email.trim(), token: result.invitationToken, tenantId: membersDrawer.tenantId }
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
    await updateMemberRole(membersDrawer.tenantId, row.userId, role)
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
    await removeMember(membersDrawer.tenantId, row.userId)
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
    await transferOwnership(membersDrawer.tenantId, row.userId)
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
      description="平台管理员维护租户元数据与启停；租户成员通过列表行内的「成员」入口管理（OWNER/ADMIN）。每租户恰一名 OWNER，最后一名 OWNER 不可移除。"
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
            {{ adminApiBase }}/tenants/{{ lastInvitation.tenantId }}/invitations/{{ lastInvitation.token }}/accept
          </div>
        </div>
      </template>
    </el-alert>

    <div class="app-panel">
      <div class="app-panel__title">
        <div class="panel-heading">
          <span>租户列表</span>
          <span class="app-muted panel-heading__meta">
            共 {{ tenants.length }} 个 <span class="app-mono">GET /api/admin/tenants</span>
          </span>
        </div>
        <el-button type="primary" size="small" @click="openCreate">新建租户</el-button>
      </div>

      <el-table :data="tenants" size="small" border v-loading="state === 'loading'">
        <el-table-column label="名称" min-width="220">
          <template #default="{ row }">
            <div class="tenant-name">
              <span>{{ row.name }}</span>
              <el-tag v-if="row.id === auth.activeTenantId" size="small" effect="plain">当前</el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="slug" min-width="140">
          <template #default="{ row }">
            <span class="app-mono app-muted">{{ row.slug || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="status" label="状态" width="100">
          <template #default="{ row }">
            <el-tag size="small" :type="statusTagType(row.status)" effect="plain">
              {{ statusLabel(ACCOUNT_STATUS_LABELS, row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" min-width="160">
          <template #default="{ row }">
            <span class="app-muted">{{ formatDateTime(row.createdAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="190" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-tooltip :disabled="memberEntryHint(row) === ''" :content="memberEntryHint(row)" placement="top">
                <span class="member-entry">
                  <el-button
                    size="small"
                    type="primary"
                    plain
                    :disabled="memberEntryHint(row) !== ''"
                    @click="openMembers(row)"
                  >
                    成员
                  </el-button>
                </span>
              </el-tooltip>
              <el-button
                size="small"
                :type="row.status === 'ACTIVE' ? 'danger' : 'success'"
                plain
                @click="toggleTenant(row)"
              >
                {{ row.status === 'ACTIVE' ? '停用' : '启用' }}
              </el-button>
            </div>
          </template>
        </el-table-column>
        <template #empty>
          <span class="app-muted">
            {{ state === 'error' ? detail : '暂无租户（或当前账号不是 SYSTEM_ADMIN，列表请求返回 403）' }}
          </span>
        </template>
      </el-table>
    </div>

    <el-drawer
      v-model="membersDrawer.visible"
      :title="`成员管理 · ${membersDrawer.tenantName}`"
      size="720px"
    >
      <div class="drawer-body">
        <div class="drawer-meta">
          <el-tag size="small" :type="selectedRole === 'OWNER' ? 'warning' : 'primary'" effect="plain">
            {{ selectedRole }}
          </el-tag>
          <span class="app-muted">
            {{ isOwner ? '你是该租户的 OWNER：可邀请成员、调整角色、移除成员与转让 OWNER。' : '你是该租户的 ADMIN：可邀请成员、调整角色与移除成员；转让 OWNER 仅限 OWNER。' }}
          </span>
        </div>

        <el-alert v-if="membersError" type="warning" show-icon :closable="false" :title="membersError">
          <template #default>
            <div class="members-error-actions">
              <span>启用租户无需重新登录，启用成功后点此重新加载。</span>
              <el-button size="small" @click="loadMembers">重新加载</el-button>
            </div>
          </template>
        </el-alert>

        <template v-else>
          <div class="member-toolbar">
            <span class="app-muted member-toolbar__hint">邀请新成员</span>
            <el-input
              v-model="inviteForm.email"
              placeholder="已存在用户的邮箱"
              style="width: 240px"
              @keyup.enter="invite"
            />
            <el-select v-model="inviteForm.role" style="width: 120px">
              <el-option label="MEMBER" value="MEMBER" />
              <el-option label="ADMIN" value="ADMIN" />
            </el-select>
            <el-button type="primary" :loading="inviting" @click="invite">发送邀请</el-button>
          </div>

          <el-table :data="members" size="small" border v-loading="membersLoading">
            <el-table-column label="显示名" min-width="120">
              <template #default="{ row }">{{ row.displayName || '-' }}</template>
            </el-table-column>
            <el-table-column label="用户名" min-width="110">
              <template #default="{ row }">
                <span class="app-mono">{{ row.username || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column label="邮箱" min-width="160">
              <template #default="{ row }">
                <span class="app-muted">{{ row.email || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="90">
              <template #default="{ row }">
                <el-tag size="small" :type="statusTagType(row.memberStatus)" effect="plain">
                  {{ statusLabel(MEMBERSHIP_STATUS_LABELS, row.memberStatus) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="角色" width="115">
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
            <el-table-column label="操作" width="200" fixed="right">
              <template #default="{ row }">
                <div class="row-actions">
                  <el-button
                    v-if="isOwner && row.userId !== auth.user?.id && row.memberStatus === 'ACTIVE' && row.role !== 'OWNER'"
                    size="small"
                    type="warning"
                    plain
                    @click="transfer(row)"
                  >
                    转让 OWNER
                  </el-button>
                  <el-button v-if="row.role !== 'OWNER'" size="small" type="danger" plain @click="revoke(row)">移除</el-button>
                </div>
              </template>
            </el-table-column>
            <template #empty>
              <span class="app-muted">暂无成员</span>
            </template>
          </el-table>
        </template>

        <p class="app-muted member-footnote">
          被邀请用户登录后凭一次性令牌激活成员关系（<span class="app-mono">POST /api/tenants/{id}/invitations/{token}/accept</span>）。
        </p>
      </div>
    </el-drawer>

    <el-dialog v-model="createDialog.visible" title="新建租户" width="520px">
      <el-form label-width="96px" @submit.prevent>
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
      </el-form>
      <div class="app-muted dialog-hint">
        slug 全局唯一；必须指定首个 OWNER，否则会产生无人管理的租户。提交后调用
        <span class="app-mono">POST /api/admin/tenants</span>。
      </div>
      <template #footer>
        <el-button @click="createDialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submit">创建租户</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.panel-heading {
  display: flex;
  align-items: baseline;
  gap: 10px;
  min-width: 0;
}

.panel-heading__meta {
  font-size: 12.5px;
  font-weight: 400;
}

.tenant-name {
  display: flex;
  align-items: center;
  gap: 8px;
}

.row-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.row-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.member-entry {
  display: inline-flex;
}

.members-error-actions {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-top: 4px;
}

.drawer-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.drawer-meta {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 13px;
  line-height: 1.6;
}

.member-toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  background: #f8fafc;
  border: 1px solid var(--app-border);
  border-radius: 8px;
  padding: 10px 12px;
}

.member-toolbar__hint {
  font-size: 12.5px;
  white-space: nowrap;
}

.member-footnote {
  font-size: 12px;
  margin: 0;
}

.dialog-hint {
  font-size: 12.5px;
  line-height: 1.6;
  margin-top: -4px;
}
</style>
