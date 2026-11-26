<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'

import PageHeader from '@/components/PageHeader.vue'
import SearchResultList from '@/components/SearchResultList.vue'
import { isApiError } from '@/api/http'
import {
  deleteChunk,
  listChunks,
  listDocuments,
  reindexChunk,
  type ChunkRecord,
  type DocumentRecord
} from '@/api/document'
import { listKnowledgeBases } from '@/api/knowledge'
import { searchVectors } from '@/api/vector'
import { isUuid, useTenantStore } from '@/stores/tenant'
import { formatDateTime, truncate } from '@/utils/format'
import type { KnowledgeBase } from '@/types/domain'
import type { VectorSearchResult } from '@/types/vector'

const tenant = useTenantStore()

/* ------------------------------------------------------------------ 按文档浏览切片 */

const knowledgeBases = ref<KnowledgeBase[]>([])
const knowledgeBaseId = ref('')
const documents = ref<DocumentRecord[]>([])
const documentId = ref('')
const chunks = ref<ChunkRecord[]>([])
const chunkTotal = ref(0)
const chunkPage = ref(1)
const chunkSize = 20
const chunkMeta = reactive({
  versionNo: null as number | null,
  versionStatus: '' as string,
  documentVersionId: '' as string,
  embeddingProfileId: '' as string,
  errorCode: '' as string,
  errorMessage: '' as string
})
const catalogLoading = ref(false)
const catalogError = ref('')
const busyChunkId = ref('')

const hasCatalog = computed(() => chunks.value.length > 0)
/** 已选文档却没有切片（处理未完成或最后一个切片已删除）与「还没选文档」是两种情况，提示要区分开。 */
const emptyCatalogHint = computed(() => documentId.value
  ? `该文档的当前版本 v${chunkMeta.versionNo ?? '-'}（${chunkMeta.versionStatus || 'UNKNOWN'}）没有可用切片：可能尚未处理完成，或最后一个切片已被删除。`
  : '选择一个文档即可浏览它的切片；文档需要先上传版本并由 Worker 处理完成')
/** 未索引/失败的切片不会出现在检索结果里，这里给出解释而不是让用户以为「没数据」。 */
const notIndexedCount = computed(() => chunks.value.filter((item) => item.indexStatus !== 'INDEXED').length)

async function loadKnowledgeBases() {
  knowledgeBases.value = []
  knowledgeBaseId.value = ''
  documents.value = []
  documentId.value = ''
  chunks.value = []
  chunkTotal.value = 0
  if (!isUuid(tenant.tenantId)) {
    catalogError.value = '本机开发租户未配置，请检查 frontend/.env.development.local。'
    return
  }
  try {
    // tenantId 只是开发期的查询选择器，不代表服务端身份或授权。
    const result = await listKnowledgeBases({ tenantId: tenant.tenantId })
    knowledgeBases.value = result.items
    knowledgeBaseId.value = knowledgeBases.value.some((item) => item.id === knowledgeBaseId.value)
      ? knowledgeBaseId.value
      : knowledgeBases.value[0]?.id ?? ''
    await loadDocuments()
  } catch (error) {
    catalogError.value = errorMessage(error)
  }
}

async function loadDocuments() {
  documents.value = []
  documentId.value = ''
  chunks.value = []
  chunkTotal.value = 0
  if (!knowledgeBaseId.value) return
  try {
    const result = await listDocuments({ knowledgeBaseId: knowledgeBaseId.value, page: 1, size: 100 })
    documents.value = result.items
    documentId.value = documents.value[0]?.id ?? ''
    if (documentId.value) await loadChunks()
  } catch (error) {
    catalogError.value = errorMessage(error)
  }
}

async function loadChunks() {
  if (!documentId.value || !knowledgeBaseId.value) {
    chunks.value = []
    chunkTotal.value = 0
    return
  }
  catalogLoading.value = true
  catalogError.value = ''
  try {
    const result = await listChunks({
      documentId: documentId.value,
      knowledgeBaseId: knowledgeBaseId.value,
      page: chunkPage.value,
      size: chunkSize
    })
    chunks.value = result.items
    chunkTotal.value = result.total
    chunkMeta.versionNo = result.versionNo
    chunkMeta.versionStatus = result.versionStatus ?? ''
    chunkMeta.documentVersionId = result.documentVersionId ?? ''
    chunkMeta.embeddingProfileId = result.embeddingProfileId ?? ''
    chunkMeta.errorCode = result.errorCode ?? ''
    chunkMeta.errorMessage = result.errorMessage ?? ''
  } catch (error) {
    chunks.value = []
    chunkTotal.value = 0
    catalogError.value = errorMessage(error)
  } finally {
    catalogLoading.value = false
  }
}

async function removeChunk(row: ChunkRecord) {
  try {
    await ElMessageBox.confirm(
      `删除切片 #${row.chunkIndex} 会立即让它从检索结果中消失：未被历史引用时，切片正文与索引记录一并物理删除；被历史回答引用时只把索引状态置为 DELETED、保留正文。`,
      '确认删除切片',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  busyChunkId.value = row.id
  try {
    const result = await deleteChunk(row.id, knowledgeBaseId.value)
    if (result.retainedForCitations > 0) {
      ElMessage.warning('该切片被历史回答引用，已停用索引但保留正文')
    } else if (result.cleanupScheduled) {
      ElMessage.warning('索引状态已失效，向量点删除未确认，后台会自动重试')
    } else {
      ElMessage.success('切片索引已移除')
    }
    await loadChunks()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    busyChunkId.value = ''
  }
}

async function reindex(row: ChunkRecord) {
  busyChunkId.value = row.id
  try {
    await reindexChunk(row.id, knowledgeBaseId.value)
    ElMessage.success('已登记重新索引任务，稍后刷新查看状态')
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    busyChunkId.value = ''
  }
}

watch(knowledgeBaseId, () => {
  chunkPage.value = 1
  void loadDocuments()
})
watch(documentId, () => {
  chunkPage.value = 1
  void loadChunks()
})

const chunkDrawer = reactive({ visible: false, title: '', body: '' })

function inspectChunk(row: ChunkRecord) {
  chunkDrawer.title = `切片 #${row.chunkIndex} · ${row.id}`
  chunkDrawer.body = JSON.stringify(
    {
      id: row.id,
      documentVersionId: row.documentVersionId,
      chunkIndex: row.chunkIndex,
      tokenCount: row.tokenCount,
      contentSha256: row.contentSha256,
      indexStatus: row.indexStatus,
      metadata: row.metadata,
      createdAt: row.createdAt,
      content: row.content
    },
    null,
    2
  )
  chunkDrawer.visible = true
}

/* ------------------------------------------------------------------ 检索核对（保留原有用途） */

const form = reactive({ query: '', topK: 10 })
const loading = ref(false)
const results = ref<VectorSearchResult[]>([])
const errorText = ref('')
const searched = ref(false)
const latencyMs = ref<number | null>(null)

const drawer = reactive({ visible: false, title: '', body: '' })

/** el-input-number 清空后是 null，这里兜到后端允许的 1..100 区间，避免请求被 @Min/@Max 挡下。 */
const safeTopK = computed(() => {
  const value = Number(form.topK)
  if (!Number.isFinite(value) || value < 1) return 1
  return Math.min(100, Math.round(value))
})

const groupedByCategory = computed(() => {
  const map = new Map<string, number>()
  for (const item of results.value) {
    const key = String(item.metadata?.category ?? '(无 category)')
    map.set(key, (map.get(key) ?? 0) + 1)
  }
  return [...map.entries()].map(([category, count]) => ({ category, count }))
})

async function search() {
  if (!form.query.trim()) {
    ElMessage.warning('请输入查询文本')
    return
  }
  loading.value = true
  errorText.value = ''
  const start = performance.now()
  try {
    results.value = await searchVectors({
      query: form.query.trim(),
      tenantId: tenant.tenantId,
      topK: safeTopK.value
    })
    searched.value = true
    latencyMs.value = Math.round(performance.now() - start)
  } catch (error) {
    results.value = []
    errorText.value = isApiError(error) ? `${error.message}${error.detail ? `：${error.detail}` : ''}` : String(error)
  } finally {
    loading.value = false
  }
}

function inspect(item: VectorSearchResult) {
  drawer.title = item.id
  drawer.body = JSON.stringify(
    { id: item.id, score: item.score, metadata: item.metadata, content: item.content },
    null,
    2
  )
  drawer.visible = true
}

async function copyId(id: string) {
  try {
    await navigator.clipboard.writeText(id)
    ElMessage.success('片段 id 已复制')
  } catch {
    ElMessage.warning('浏览器拒绝了剪贴板访问，请手动复制')
  }
}

function errorMessage(error: unknown) {
  return isApiError(error) ? error.message : error instanceof Error ? error.message : String(error)
}

function indexTagType(status: string) {
  if (status === 'INDEXED') return 'success'
  if (status === 'FAILED') return 'danger'
  if (status === 'NONE') return 'info'
  return 'warning'
}

onMounted(loadKnowledgeBases)
</script>

<template>
  <div class="app-page">
    <PageHeader
      title="文档切片管理"
      description="上方是后端 GET /api/documents/{id}/chunks 的真实切片目录（含索引状态、删除与重新索引）；下方保留向量检索视图，用来核对同一批内容在 Qdrant 里的召回结果。"
    />

    <div class="app-panel">
      <div class="app-panel__title">
        <span>按文档浏览切片</span>
        <span class="app-muted">page 从 1 起，size 上限 100</span>
      </div>

      <div class="chunk-picker">
        <el-select v-model="knowledgeBaseId" placeholder="选择知识库" style="width: 220px" :no-data-text="'该租户下没有知识库'">
          <el-option v-for="item in knowledgeBases" :key="item.id" :label="item.name" :value="item.id" />
        </el-select>
        <el-select v-model="documentId" placeholder="选择文档" filterable style="width: 260px" :no-data-text="'该知识库下没有文档'">
          <el-option v-for="item in documents" :key="item.id" :label="item.displayName" :value="item.id" />
        </el-select>
        <el-button :loading="catalogLoading" @click="loadChunks">刷新</el-button>
        <span v-if="chunkMeta.versionNo" class="app-muted">
          版本 v{{ chunkMeta.versionNo }} · {{ chunkMeta.versionStatus }}
        </span>
        <el-button v-if="notIndexedCount" text size="small" type="warning">
          {{ notIndexedCount }} 个切片未索引
        </el-button>
      </div>

      <el-alert
        v-if="catalogError"
        :title="catalogError"
        type="error"
        show-icon
        :closable="false"
        style="margin-top: 12px"
      />
      <el-alert
        v-else-if="chunkMeta.errorCode"
        :title="`处理失败：${chunkMeta.errorCode}${chunkMeta.errorMessage ? ' — ' + chunkMeta.errorMessage : ''}`"
        type="error"
        show-icon
        :closable="false"
        style="margin-top: 12px"
      />

      <el-table v-if="hasCatalog" :data="chunks" size="small" border v-loading="catalogLoading" class="chunk-table">
        <el-table-column prop="chunkIndex" label="#" width="60" />
        <el-table-column label="内容" min-width="320">
          <template #default="{ row }">
            <span class="chunk-content">{{ truncate(row.content, 120) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="token" width="90">
          <template #default="{ row }">{{ row.tokenCount ?? '-' }}</template>
        </el-table-column>
        <el-table-column label="索引状态" width="120">
          <template #default="{ row }">
            <el-tag :type="indexTagType(row.indexStatus)" size="small" effect="plain">{{ row.indexStatus }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="200" fixed="right">
          <template #default="{ row }">
            <el-button text size="small" @click="inspectChunk(row)">详情</el-button>
            <el-button text size="small" :loading="busyChunkId === row.id" @click="reindex(row)">重索引</el-button>
            <el-button text size="small" type="danger" :disabled="busyChunkId === row.id" @click="removeChunk(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-empty v-else-if="!catalogLoading" :description="emptyCatalogHint" />

      <div v-if="chunkTotal > chunkSize" class="chunk-pager">
        <el-pagination
          v-model:current-page="chunkPage"
          :page-size="chunkSize"
          :total="chunkTotal"
          layout="total, prev, pager, next"
          @current-change="loadChunks"
        />
      </div>
    </div>

    <div class="app-panel">
      <div class="app-panel__title">
        <span>检索核对</span>
        <span v-if="latencyMs !== null" class="app-muted">本次耗时 {{ latencyMs }} ms，命中 {{ results.length }} 条</span>
      </div>

      <div class="chunk-layout">
        <div>
          <el-form label-position="top">
            <el-form-item label="查询文本">
              <el-input
                v-model="form.query"
                type="textarea"
                :rows="2"
                placeholder="输入要核对的内容，例如：二甲苯最大储量"
                @keyup.enter.ctrl="search"
              />
            </el-form-item>
            <el-form-item label="topK（1..100，后端校验）">
              <el-input-number v-model="form.topK" :min="1" :max="100" />
            </el-form-item>
          </el-form>
          <el-button type="primary" :loading="loading" @click="search">查询切片</el-button>
          <span class="app-muted" style="margin-left: 10px; font-size: 12px">Ctrl + Enter 也可触发</span>

          <el-alert
            v-if="errorText"
            :title="errorText"
            type="error"
            show-icon
            :closable="false"
            style="margin-top: 14px"
          />
        </div>

        <div class="chunk-side">
          <div class="chunk-side__label">实际请求体</div>
          <pre class="chunk-side__code app-mono">{{ JSON.stringify({ query: form.query || '<查询文本>', tenantId: tenant.tenantId, topK: safeTopK }, null, 2) }}</pre>

          <template v-if="searched && results.length > 0">
            <div class="chunk-side__label" style="margin-top: 14px">按 category 分布</div>
            <el-tag
              v-for="row in groupedByCategory"
              :key="row.category"
              size="small"
              effect="plain"
              class="chunk-side__tag"
            >
              {{ row.category }} · {{ row.count }}
            </el-tag>
          </template>

          <div class="chunk-side__label" style="margin-top: 14px">检索门禁</div>
          <div class="chunk-side__hint">
            删除切片后这里不再出现它：后端以 MySQL 的 chunk_vector.index_status=INDEXED 为准，Qdrant 残留点不会回流到结果。
          </div>
        </div>
      </div>

      <SearchResultList
        v-if="searched"
        :results="results"
        :loading="loading"
        :keyword="form.query"
        empty-text="没有召回到片段：可能是该 tenantId 下没有数据，或文档还没有处理完成"
      />

      <el-table v-if="results.length > 0" :data="results" size="small" border class="chunk-table">
        <el-table-column type="index" label="#" width="50" />
        <el-table-column label="片段 id" min-width="220">
          <template #default="{ row }">
            <span class="app-mono">{{ row.id }}</span>
          </template>
        </el-table-column>
        <el-table-column label="相似度" width="110">
          <template #default="{ row }">{{ row.score.toFixed(4) }}</template>
        </el-table-column>
        <el-table-column label="category" width="140">
          <template #default="{ row }">{{ row.metadata?.category ?? '-' }}</template>
        </el-table-column>
        <el-table-column label="documentTitle" width="180">
          <template #default="{ row }">{{ row.metadata?.documentTitle ?? '-' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="170" fixed="right">
          <template #default="{ row }">
            <el-button text size="small" @click="inspect(row)">详情</el-button>
            <el-button text size="small" @click="copyId(row.id)">复制 id</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-drawer v-model="chunkDrawer.visible" :title="chunkDrawer.title" size="46%">
      <pre class="app-mono drawer-body">{{ chunkDrawer.body }}</pre>
    </el-drawer>

    <el-drawer v-model="drawer.visible" :title="drawer.title" size="46%">
      <pre class="app-mono drawer-body">{{ drawer.body }}</pre>
    </el-drawer>
  </div>
</template>

<style scoped>
.chunk-picker {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.chunk-pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 14px;
}

.chunk-content {
  white-space: pre-wrap;
  word-break: break-all;
}

.chunk-layout {
  display: grid;
  grid-template-columns: minmax(0, 1.4fr) minmax(0, 1fr);
  gap: 20px;
}

.chunk-side {
  background: #f8fafc;
  border: 1px solid var(--app-border);
  border-radius: 8px;
  padding: 12px 14px;
}

.chunk-side__label {
  font-size: 12px;
  color: var(--app-text-muted);
  margin-bottom: 6px;
}

.chunk-side__hint {
  font-size: 12px;
  color: var(--app-text-muted);
  line-height: 1.6;
}

.chunk-side__code {
  margin: 0;
  background: #fff;
  border: 1px solid var(--app-border);
  border-radius: 6px;
  padding: 10px;
  white-space: pre-wrap;
  word-break: break-all;
}

.chunk-side__tag {
  margin: 0 6px 6px 0;
}

.chunk-table {
  margin-top: 16px;
}

.drawer-body {
  white-space: pre-wrap;
  word-break: break-word;
  background: #f8fafc;
  padding: 12px;
  border-radius: 8px;
  max-height: 100%;
  overflow: auto;
}

@media (max-width: 1000px) {
  .chunk-layout {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
