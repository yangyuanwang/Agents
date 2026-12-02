<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'

import PageHeader from '@/components/PageHeader.vue'
import { isApiError } from '@/api/http'
import {
  createKnowledgeBase,
  deleteKnowledgeBase,
  listKnowledgeBases,
  updateKnowledgeBase
} from '@/api/knowledge'
import {
  grantKbMember,
  listKbMembers,
  listMembers,
  revokeKbMember,
  updateKbMemberRole
} from '@/api/auth'
import type { KbMemberView, KnowledgeBase, MemberView } from '@/types/domain'
import { useTenantStore } from '@/stores/tenant'

type PageState = 'checking' | 'ready' | 'error'

const state = ref<PageState>('checking')
const tenant = useTenantStore()
const rows = ref<KnowledgeBase[]>([])
const lastError = ref('')
const submitting = ref(false)

const dialog = reactive({
  visible: false,
  mode: 'create' as 'create' | 'edit',
  id: '',
  name: '',
  description: ''
})

// KB 成员管理（NEW-KB-1）：OWNER/ADMIN/KB_ADMIN 可管理；角色即时生效
const memberDialog = reactive({ visible: false, kbId: '', kbName: '' })
const memberRows = ref<KbMemberView[]>([])
const memberLoading = ref(false)
const memberForm = reactive({ userId: '', role: 'VIEWER' })
// 授权下拉数据源：后端要求被授权用户必须先加入该租户，因此候选取当前租户成员。
// 租户成员列表需要 OWNER/ADMIN；KB_ADMIN 若只是租户 MEMBER（403）则降级为手输用户 UUID。
const tenantMembers = ref<MemberView[]>([])
const tenantMembersLoading = ref(false)
const canListTenantMembers = ref(true)
const memberCandidates = computed(() =>
  tenantMembers.value
    .filter((item) => item.memberStatus === 'ACTIVE')
    .filter((item) => !memberRows.value.some((row) => row.userId === item.userId))
)

const headline = computed(() => {
  if (state.value === 'ready') {
    return `已读取 ${rows.value.length} 个知识库。`
  }
  if (state.value === 'error') {
    return `接口返回异常：${lastError.value}`
  }
  return '正在探测 GET /api/knowledge-bases…'
})

async function load() {
  state.value = 'checking'
  lastError.value = ''
  if (!tenant.tenantId) {
    rows.value = []
    state.value = 'error'
    lastError.value = '当前账号没有可用租户，请先加入租户。'
    return
  }
  try {
    rows.value = (await listKnowledgeBases({})).items
    state.value = 'ready'
  } catch (error) {
    rows.value = []
    state.value = 'error'
    lastError.value = isApiError(error) ? error.message : String(error)
  }
}

function openCreate() {
  dialog.mode = 'create'
  dialog.id = ''
  dialog.name = ''
  dialog.description = ''
  dialog.visible = true
}

function openEdit(row: KnowledgeBase) {
  dialog.mode = 'edit'
  dialog.id = row.id
  dialog.name = row.name
  dialog.description = row.description ?? ''
  dialog.visible = true
}

async function submit() {
  if (!dialog.name.trim()) {
    ElMessage.warning('知识库名称不能为空')
    return
  }
  if (dialog.mode === 'create' && !tenant.tenantId) {
    ElMessage.warning('当前账号没有可用租户')
    return
  }
  submitting.value = true
  const payload = { name: dialog.name.trim(), description: dialog.description.trim() || null }

  try {
    const saved = dialog.mode === 'create'
      ? await createKnowledgeBase(payload)
      : await updateKnowledgeBase(dialog.id, payload)
    ElMessage.success(`已保存：${saved.name}`)
    dialog.visible = false
    await load()
  } catch (error) {
    ElMessage.error(isApiError(error) ? error.message : String(error))
  } finally {
    submitting.value = false
  }
}

async function remove(row: KnowledgeBase) {
  try {
    await deleteKnowledgeBase(row.id)
    ElMessage.success('已删除')
    await load()
  } catch (error) {
    ElMessage.error(isApiError(error) ? error.message : String(error))
  }
}

// ---------------------------------------------------------------- KB 成员

async function loadTenantMemberOptions() {
  if (!tenant.tenantId) return
  tenantMembersLoading.value = true
  try {
    tenantMembers.value = await listMembers(tenant.tenantId)
    canListTenantMembers.value = true
  } catch {
    canListTenantMembers.value = false
    tenantMembers.value = []
  } finally {
    tenantMembersLoading.value = false
  }
}

async function openMembers(row: KnowledgeBase) {
  memberDialog.kbId = row.id
  memberDialog.kbName = row.name
  memberDialog.visible = true
  memberForm.userId = ''
  memberForm.role = 'VIEWER'
  await Promise.all([loadMembers(), loadTenantMemberOptions()])
}

async function loadMembers() {
  memberLoading.value = true
  try {
    memberRows.value = await listKbMembers(memberDialog.kbId)
  } catch (error) {
    memberRows.value = []
    ElMessage.error(isApiError(error) ? error.message : String(error))
  } finally {
    memberLoading.value = false
  }
}

async function grantMember() {
  if (!memberForm.userId.trim()) {
    ElMessage.warning('请选择要授权的用户')
    return
  }
  try {
    await grantKbMember(memberDialog.kbId, { userId: memberForm.userId.trim(), role: memberForm.role })
    ElMessage.success('已授权')
    memberForm.userId = ''
    await loadMembers()
  } catch (error) {
    ElMessage.error(isApiError(error) ? error.message : String(error))
  }
}

async function changeRole(row: KbMemberView, role: string) {
  try {
    await updateKbMemberRole(memberDialog.kbId, row.userId, role)
    ElMessage.success('角色已更新，权限即时生效')
    await loadMembers()
  } catch (error) {
    ElMessage.error(isApiError(error) ? error.message : String(error))
  }
}

async function revokeMember(row: KbMemberView) {
  try {
    await revokeKbMember(memberDialog.kbId, row.userId)
    ElMessage.success('已移除授权')
    await loadMembers()
  } catch (error) {
    ElMessage.error(isApiError(error) ? error.message : String(error))
  }
}

watch(() => tenant.tenantId, () => void load())
onMounted(load)
</script>

<template>
  <div class="app-page">
    <PageHeader
      title="知识库管理"
      description="通过后端接口管理知识库与成员授权。租户与身份由登录态（JWT）提供，MEMBER 仅能访问被显式授权的知识库。"
    >
      <template #actions>
        <el-button @click="load">
          <el-icon><Refresh /></el-icon>
          <span>重新探测</span>
        </el-button>
        <el-button type="primary" @click="openCreate">
          <el-icon><Plus /></el-icon>
          <span>新建知识库</span>
        </el-button>
      </template>
    </PageHeader>

    <div class="app-panel">
      <div class="app-panel__title">
        <span>接口探测结果</span>
        <span class="app-muted">{{ headline }}</span>
      </div>

      <el-table :data="rows" border v-loading="state === 'checking'">
        <el-table-column prop="name" label="名称" min-width="160" />
        <el-table-column prop="description" label="描述" min-width="220" />
        <el-table-column prop="documentCount" label="文档数" width="100" />
        <el-table-column prop="chunkCount" label="切片数" width="100" />
        <el-table-column prop="collectionName" label="向量集合" min-width="180" />
        <el-table-column label="操作" width="200" fixed="right">
          <template #default="{ row }">
            <el-button text size="small" @click="openMembers(row)">成员</el-button>
            <el-button text size="small" @click="openEdit(row)">编辑</el-button>
            <el-button text size="small" type="danger" @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <span class="app-muted">
            {{ state === 'error' ? lastError : '暂无知识库' }}
          </span>
        </template>
      </el-table>
    </div>

    <el-dialog v-model="dialog.visible" :title="dialog.mode === 'create' ? '新建知识库' : '编辑知识库'" width="480px">
      <el-form label-position="top">
        <el-form-item label="名称">
          <el-input v-model="dialog.name" placeholder="例如：化工技改安评报告库" />
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model="dialog.description" type="textarea" :rows="3" placeholder="用途、覆盖范围、更新频率" />
        </el-form-item>
      </el-form>
      <div class="app-muted" style="font-size: 12.5px">
        提交后请求发往
        <span class="app-mono">
          {{ dialog.mode === 'create' ? 'POST /api/knowledge-bases' : `PUT /api/knowledge-bases/${dialog.id}` }}
        </span>
      </div>
      <template #footer>
        <el-button @click="dialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submit">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="memberDialog.visible" :title="`KB 成员：${memberDialog.kbName}`" width="640px">
      <el-form inline label-position="top">
        <el-form-item label="用户">
          <el-select
            v-model="memberForm.userId"
            filterable
            allow-create
            default-first-option
            :loading="tenantMembersLoading"
            :placeholder="canListTenantMembers ? '选择租户内成员' : '无成员列表权限，请粘贴租户内用户 UUID'"
            style="width: 300px"
          >
            <el-option
              v-for="item in memberCandidates"
              :key="item.userId"
              :label="`${item.displayName ?? item.username ?? item.userId}（${item.role}）`"
              :value="item.userId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="角色">
          <el-select v-model="memberForm.role" style="width: 140px">
            <el-option label="KB_ADMIN（可管理成员）" value="KB_ADMIN" />
            <el-option label="EDITOR（读写文档）" value="EDITOR" />
            <el-option label="VIEWER（只读/检索）" value="VIEWER" />
          </el-select>
        </el-form-item>
        <el-form-item label=" ">
          <el-button type="primary" @click="grantMember">授权</el-button>
        </el-form-item>
      </el-form>

      <el-table :data="memberRows" border v-loading="memberLoading" size="small">
        <el-table-column prop="username" label="用户名" min-width="120" />
        <el-table-column label="显示名" min-width="160">
          <template #default="{ row }">{{ row.displayName || row.username || '-' }}</template>
        </el-table-column>
        <el-table-column prop="role" label="角色" width="120">
          <template #default="{ row }">
            <el-select :model-value="row.role" size="small" @change="(value: string) => changeRole(row, value)">
              <el-option label="KB_ADMIN" value="KB_ADMIN" />
              <el-option label="EDITOR" value="EDITOR" />
              <el-option label="VIEWER" value="VIEWER" />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="80">
          <template #default="{ row }">
            <el-button text size="small" type="danger" @click="revokeMember(row)">移除</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <span class="app-muted">暂无成员授权</span>
        </template>
      </el-table>
      <p class="app-muted" style="font-size: 12px; margin-bottom: 0">
        角色变更与移除即时生效；移除后该用户对该 KB 的检索/Chat/文档访问立即被服务端拒绝。
      </p>
    </el-dialog>
  </div>
</template>
