<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'

import MarkdownView from '@/components/MarkdownView.vue'
import SearchResultList from '@/components/SearchResultList.vue'
import { isApiError } from '@/api/http'
import { createConversation, fetchConversation, listConversations, removeConversation as removeServerConversation, streamChat, updateConversationTitle } from '@/api/chat'
import { listKnowledgeBases } from '@/api/knowledge'
import { searchVectors } from '@/api/vector'
import { useChatStore } from '@/stores/chat'
import { isUuid, useTenantStore } from '@/stores/tenant'
import { boldKeywords, formatClock, newId, questionKeywords, truncate } from '@/utils/format'
import type { ChatCitationEvent, ChatMessage, Conversation, KnowledgeBase } from '@/types/domain'
import type { VectorSearchResult } from '@/types/vector'

type Mode = 'retrieve' | 'generate'

const chat = useChatStore()
const tenant = useTenantStore()

const mode = ref<Mode>('retrieve')
const draft = ref('')
const config = reactive({ topK: 4 })

const streaming = ref(false)
const liveMessageId = ref('')
const liveText = ref('')
const disconnected = ref('')

const knowledgeBases = ref<KnowledgeBase[]>([])
const knowledgeBaseId = ref('')
const kbLoading = ref(false)
const kbError = ref('')

let controller: AbortController | null = null
const scroller = ref<HTMLElement | null>(null)

const active = computed<Conversation | undefined>(() =>
  chat.active?.tenantId === tenant.tenantId ? chat.active : undefined
)
const visibleConversations = computed(() => chat.sorted.filter((item) => item.tenantId === tenant.tenantId))
const messages = computed<ChatMessage[]>(() => active.value?.messages ?? [])

const modeTip = computed(() => {
  if (mode.value === 'retrieve') {
    return '仅检索模式：直接调用已实现的 POST /api/vector/search，回答正文就是 Qdrant 命中的真实片段，引用来源可展开核对。'
  }
  if (!tenant.tenantId) {
    return '当前账号还没有可用的租户成员关系，请联系租户管理员邀请你加入。'
  }
  if (kbError.value) {
    return `知识库列表加载失败：${kbError.value}。生成模式无法确定会话所属知识库。`
  }
  if (!isUuid(knowledgeBaseId.value)) {
    return '请选择知识库后开始生成；服务端会话会绑定该知识库，检索返回的引用均来自该范围。'
  }
  if (active.value?.serverId) {
    return `当前会话已绑定服务端知识库（会话 ${active.value.serverId}），后续消息沿用该范围；新建会话可重新选择知识库。`
  }
  return '生成模式：POST /api/chat/stream，首次发送会创建服务端会话。事件为 message_start / delta / citation / done / error，完成后消息与引用写入 MySQL。'
})

function canSend(): boolean {
  return draft.value.trim().length > 0 && !streaming.value
}

function errorMessage(error: unknown): string {
  return isApiError(error) ? error.message : error instanceof Error ? error.message : String(error)
}

async function loadKnowledgeBases() {
  knowledgeBases.value = []
  knowledgeBaseId.value = ''
  kbError.value = ''
  if (!tenant.tenantId) {
    return
  }
  kbLoading.value = true
  try {
    const page = await listKnowledgeBases({ page: 1, size: 100 })
    knowledgeBases.value = page.items
    if (!knowledgeBaseId.value && page.items.length > 0) {
      knowledgeBaseId.value = page.items[0].id
    }
  } catch (error) {
    kbError.value = isApiError(error) ? error.message : String(error)
  } finally {
    kbLoading.value = false
  }
}

async function scrollToBottom() {
  await nextTick()
  const el = scroller.value
  if (el) {
    el.scrollTop = el.scrollHeight
  }
}

function pushUser(text: string): ChatMessage {
  const message: ChatMessage = {
    id: newId('msg'),
    role: 'user',
    content: text,
    createdAt: new Date().toISOString()
  }
  return message
}

/** 已实现链路：真实检索 + 真实片段作为回答。 */
async function runRetrieve(conversationId: string, question: string) {
  const placeholder: ChatMessage = {
    id: newId('msg'),
    role: 'assistant',
    content: '',
    createdAt: new Date().toISOString(),
    streaming: true
  }
  chat.addMessage(conversationId, placeholder)

  try {
    const results = await searchVectors({ knowledgeBaseId: knowledgeBaseId.value, query: question, topK: config.topK })
    // 命中片段里把提问关键词加粗（**词** 由 MarkdownView 渲染成 <strong>），便于肉眼核对召回原因。
    const keywords = questionKeywords(question)
    const lines: string[] = []
    lines.push(`从 Qdrant 命中 **${results.length}** 个片段（topK=${config.topK}，tenantId=\`${tenant.tenantId}\`）：`)
    lines.push('')
    if (results.length === 0) {
      lines.push('> 没有命中任何片段。可能是该租户下还没有写入向量，或查询词语与库内内容差距较大。')
    }
    results.forEach((item: VectorSearchResult, index: number) => {
      // 截断长度与引用来源面板一致（420），避免表格类切片恰好被截掉关键行、看起来"答非所问"。
      lines.push(`${index + 1}. \`score=${item.score.toFixed(4)}\` ${boldKeywords(truncate(item.content, 420), keywords)}`)
    })

    chat.patchMessage(conversationId, placeholder.id, {
      content: lines.join('\n'),
      references: results,
      referenceSource: 'vector-search',
      question,
      streaming: false
    })
  } catch (error) {
    const message = isApiError(error) ? error.message : String(error)
    chat.patchMessage(conversationId, placeholder.id, {
      streaming: false,
      error: message,
      content: `检索失败：${message}`
    })
  } finally {
    await scrollToBottom()
  }
}

async function ensureServerConversation(conversation: Conversation, question: string): Promise<string> {
  if (conversation.serverId) {
    return conversation.serverId
  }
  const firstUser = conversation.messages.find((item) => item.role === 'user')?.content ?? question
  const created = await createConversation({
    knowledgeBaseId: knowledgeBaseId.value,
    title: firstUser.slice(0, 40)
  })
  chat.attachServerId(conversation.id, created.id, knowledgeBaseId.value)
  return created.id
}

function citationResults(citations: ChatCitationEvent[]): VectorSearchResult[] {
  return [...citations]
    .sort((a, b) => a.rank - b.rank)
    .map((item) => ({
      id: item.chunkId,
      content: item.excerptSnapshot || '（该引用没有摘录）',
      score: typeof item.score === 'number' ? item.score : 0,
      metadata: {
        rank: item.rank,
        documentId: item.documentId,
        documentVersionId: item.documentVersionId,
        knowledgeBaseId: knowledgeBaseId.value,
        documentTitle: item.documentTitleSnapshot ?? '',
        sourceLocator: item.sourceLocator ?? ''
      }
    }))
}

function parseEventData<T>(event: string, data: string): T {
  try {
    return JSON.parse(data) as T
  } catch {
    throw new Error(`${event} 事件不是合法 JSON`)
  }
}

/** 已实现链路：服务端会话 + 真实 RAG 检索 + 当前配置 ChatModel 的 SSE 流。 */
async function runGenerate(conversationId: string, question: string) {
  const conversation = chat.conversations.find((item) => item.id === conversationId)
  if (!conversation) {
    return
  }

  streaming.value = true
  liveText.value = ''
  liveMessageId.value = ''
  disconnected.value = ''
  controller = null

  const citations: ChatCitationEvent[] = []
  let placeholder: ChatMessage | null = null
  let sawDone = false

  try {
    const serverConversationId = await ensureServerConversation(conversation, question)

    placeholder = {
      id: newId('msg'),
      role: 'assistant',
      content: '',
      createdAt: new Date().toISOString(),
      streaming: true
    }
    chat.addMessage(conversationId, placeholder)
    liveMessageId.value = placeholder.id
    controller = new AbortController()

    await streamChat(
      {
        conversationId: serverConversationId,
        message: question,
        topK: config.topK
      },
      {
        onOpen: () => {
          // 收到响应头说明通道建立成功，开始按 token 增量渲染。
        },
        onEvent: (event) => {
          if (event.event === 'message_start') {
            parseEventData<{ messageId?: string }>(event.event, event.data)
            return
          }
          if (event.event === 'citation') {
            citations.push(parseEventData<ChatCitationEvent>(event.event, event.data))
            return
          }
          if (event.event === 'delta') {
            const payload = parseEventData<{ delta?: string }>(event.event, event.data)
            if (payload.delta) {
              liveText.value += payload.delta
              void scrollToBottom()
            }
            return
          }
          if (event.event === 'done') {
            sawDone = true
            return
          }
          if (event.event === 'error') {
            const payload = parseEventData<{ code?: string; message?: string }>(event.event, event.data)
            throw new Error(`[${payload.code ?? 'ERROR'}] ${payload.message ?? '生成失败'}`)
          }
          // 协议只约定上述事件名；未知事件不得混入回答正文。
        }
      },
      controller.signal
    )

    if (!sawDone) {
      disconnected.value = '事件流在没有 done 标记的情况下结束，助手消息未确认落库。'
    }
  } catch (error) {
    const message = isApiError(error) ? error.message : error instanceof Error ? error.message : String(error)
    if (placeholder) {
      disconnected.value = message
    } else {
      // 服务端会话尚未创建成功，只留本地错误提示，不伪造已持久化的问答。
      chat.addMessage(conversationId, {
        id: newId('msg'),
        role: 'assistant',
        content: '创建服务端会话失败，消息未发送。',
        createdAt: new Date().toISOString(),
        error: message
      })
    }
  } finally {
    streaming.value = false
    controller = null
    if (placeholder) {
      chat.patchMessage(conversationId, placeholder.id, {
        content: liveText.value || (disconnected.value ? '（生成失败，没有收到回答）' : '（没有收到任何内容）'),
        references: citations.length ? citationResults(citations) : undefined,
        referenceSource: citations.length ? 'citation' : undefined,
        streaming: false,
        error: disconnected.value || undefined
      })
    }
    liveMessageId.value = ''
    await scrollToBottom()
  }
}

async function send() {
  if (!canSend()) {
    return
  }
  if (mode.value === 'generate') {
    if (!tenant.tenantId) {
      ElMessage.warning('当前账号没有可用租户，无法使用生成模式')
      return
    }
    if (!isUuid(knowledgeBaseId.value)) {
      ElMessage.warning('请先选择知识库')
      return
    }
  }

  const text = draft.value.trim()
  const conversation = chat.ensureActive(tenant.tenantId)

  draft.value = ''
  chat.addMessage(conversation.id, pushUser(text))
  await scrollToBottom()

  if (mode.value === 'generate') {
    await runGenerate(conversation.id, text)
    return
  }
  await runRetrieve(conversation.id, text)
}

function stop() {
  controller?.abort()
}

async function newConversation() {
  chat.createConversation(tenant.tenantId)
  draft.value = ''
  await scrollToBottom()
}

async function switchConversation(id: string) {
  chat.activeId = id
  const selected = chat.conversations.find((item) => item.id === id)
  if (selected?.serverId) {
    try {
      const detail = await fetchConversation(selected.serverId)
      chat.hydrateServerConversation(detail)
      if (detail.messages.length > 0) mode.value = 'generate'
    } catch (error) {
      ElMessage.error(`加载服务端会话失败：${errorMessage(error)}`)
    }
  }
  await scrollToBottom()
}

async function loadServerConversations() {
  if (!tenant.tenantId) return
  let selected: Conversation | undefined
  try {
    const page = await listConversations({ page: 1, size: 50 })
    chat.mergeServerConversations(page.items.filter((item) => item.tenantId === tenant.tenantId))
    if (!visibleConversations.value.some((item) => item.id === chat.activeId)) {
      chat.activeId = visibleConversations.value[0]?.id ?? ''
    }
    selected = visibleConversations.value.find((item) => item.id === chat.activeId)
  } catch (error) {
    ElMessage.error(`加载服务端会话列表失败：${errorMessage(error)}`)
    return
  }
  if (selected?.serverId) {
    try {
      const detail = await fetchConversation(selected.serverId)
      chat.hydrateServerConversation(detail)
    } catch (error) {
      ElMessage.error(`加载服务端会话详情失败：${errorMessage(error)}`)
    }
  }
}

async function removeConversation(target: Conversation) {
  try {
    await ElMessageBox.confirm(
      target.serverId
        ? `删除会话「${target.title}」？服务端会话、消息与引用将一并逻辑删除，立即不可恢复。`
        : `删除会话「${target.title}」？该记录只存在浏览器本地。`,
      '确认删除',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  if (target.serverId) {
    try {
      await removeServerConversation(target.serverId)
    } catch (error) {
      ElMessage.error(`删除服务端会话失败：${errorMessage(error)}`)
      return
    }
  }
  chat.removeConversation(target.id)
}

async function renameConversation(target: Conversation) {
  const currentTitle = target.title === '新会话' ? '' : target.title
  let value: string
  try {
    const result = await ElMessageBox.prompt('请输入新的会话标题（1..255 字符）', '重命名会话', {
      inputValue: currentTitle,
      inputValidator: (input) => {
        const trimmed = input.trim()
        return trimmed.length > 0 && trimmed.length <= 255 ? true : '标题长度须为 1..255 字符'
      },
      confirmButtonText: '确定',
      cancelButtonText: '取消'
    })
    value = result.value.trim()
  } catch {
    return
  }
  if (target.serverId) {
    try {
      const updated = await updateConversationTitle(target.serverId, value)
      chat.renameConversation(target.id, updated.title)
    } catch (error) {
      ElMessage.error(`重命名服务端会话失败：${errorMessage(error)}`)
      return
    }
  } else {
    chat.renameConversation(target.id, value)
  }
  ElMessage.success('会话已重命名')
}

function contentOf(message: ChatMessage): string {
  if (message.id === liveMessageId.value) {
    return liveText.value
  }
  return message.content
}

watch(
  () => tenant.tenantId,
  () => {
    void loadKnowledgeBases()
    void loadServerConversations()
    if (!visibleConversations.value.some((item) => item.id === chat.activeId)) {
      chat.activeId = visibleConversations.value[0]?.id ?? ''
    }
  }
)

watch(
  () => chat.activeId,
  () => {
    const bound = active.value?.serverKnowledgeBaseId
    if (bound) {
      knowledgeBaseId.value = bound
    }
  }
)

watch(mode, (value) => {
  if (value === 'generate') {
    disconnected.value = ''
  }
})

onMounted(() => {
  if (!visibleConversations.value.some((item) => item.id === chat.activeId)) {
    chat.activeId = visibleConversations.value[0]?.id ?? ''
  }
  void loadKnowledgeBases()
  void loadServerConversations()
})

onBeforeUnmount(() => {
  controller?.abort()
})
</script>

<template>
  <div class="chat-page">
    <aside class="chat-side">
      <el-button type="primary" class="chat-side__new" @click="newConversation">
        <el-icon><Plus /></el-icon>
        <span>新建会话</span>
      </el-button>

      <div class="chat-side__label">
        会话记录
        <el-tooltip content="生成会话及 Citation 快照从服务端读取；支持改名与删除，仅检索会话仍保存在当前浏览器。">
          <el-tag size="small" type="success" effect="plain">服务端 + 本地</el-tag>
        </el-tooltip>
      </div>

      <el-scrollbar class="chat-side__list">
        <el-empty v-if="visibleConversations.length === 0" description="还没有会话" :image-size="60" />
        <div
          v-for="item in visibleConversations"
          :key="item.id"
          class="chat-item"
          :class="{ 'is-active': item.id === chat.activeId }"
          @click="switchConversation(item.id)"
        >
          <div class="chat-item__title">{{ item.title }}</div>
          <div class="chat-item__meta">
            <span>{{ formatClock(item.updatedAt) }}</span>
            <span>{{ item.messages.length }} 条</span>
            <el-tag v-if="item.serverId" size="small" type="success" effect="plain">服务端</el-tag>
            <el-button text size="small" title="重命名会话" @click.stop="renameConversation(item)">
              <el-icon><EditPen /></el-icon>
            </el-button>
            <el-button text size="small" title="删除会话" @click.stop="removeConversation(item)">
              <el-icon><Delete /></el-icon>
            </el-button>
          </div>
        </div>
      </el-scrollbar>
    </aside>

    <section class="chat-main">
      <header class="chat-main__head">
        <el-radio-group v-model="mode" size="small">
          <el-radio-button value="retrieve">仅检索（已接入）</el-radio-button>
          <el-radio-button value="generate">生成回答（已接入）</el-radio-button>
        </el-radio-group>
        <span class="chat-main__topk">
          topK
          <el-input-number v-model="config.topK" :min="1" :max="20" size="small" />
        </span>
        <span v-if="mode === 'generate'" class="chat-main__topk">
          知识库
          <el-select
            v-model="knowledgeBaseId"
            size="small"
            filterable
            :loading="kbLoading"
            :disabled="streaming || Boolean(active?.serverId)"
            placeholder="选择知识库"
            style="width: 190px"
          >
            <el-option v-for="item in knowledgeBases" :key="item.id" :label="item.name" :value="item.id" />
          </el-select>
        </span>
        <span class="app-muted chat-main__tenant">tenantId <b class="app-mono">{{ tenant.tenantId }}</b></span>
      </header>

      <div class="chat-main__tip">{{ modeTip }}</div>

      <div ref="scroller" class="chat-main__body">
        <el-empty v-if="messages.length === 0" description="开始提问，检索结果来自真实 Qdrant 数据" />

        <div v-for="message in messages" :key="message.id" class="bubble" :class="`is-${message.role}`">
          <div class="bubble__avatar">{{ message.role === 'user' ? '我' : 'AI' }}</div>
          <div class="bubble__content">
            <div v-if="message.role === 'assistant'" class="bubble__render">
              <MarkdownView v-if="contentOf(message)" :content="contentOf(message)" />
              <span v-else-if="message.streaming" class="app-muted">正在响应…</span>
            </div>
            <div v-else class="bubble__text">{{ message.content }}</div>

            <div v-if="message.error" class="bubble__error">
              <el-icon><WarningFilled /></el-icon>
              <span>{{ message.error }}</span>
            </div>

            <el-collapse v-if="message.references && message.references.length" class="bubble__refs">
              <el-collapse-item
                :title="
                  message.referenceSource === 'citation'
                    ? `引用来源 ${message.references.length} 条（${
                        message.error ? '本次真实检索，助手消息未确认落库' : 'chat citation 事件，已随消息落库'
                      }）`
                    : `引用来源 ${message.references.length} 条（POST /api/vector/search 真实返回）`
                "
              >
                <SearchResultList :results="message.references" :keyword="message.question" />
              </el-collapse-item>
            </el-collapse>

            <div v-if="message.id === liveMessageId && streaming" class="bubble__cursor">生成中…</div>
          </div>
        </div>
      </div>

      <footer class="chat-main__input">
        <el-input
          v-model="draft"
          type="textarea"
          :rows="3"
          resize="none"
          placeholder="提问后按 Enter 发送，Shift + Enter 换行"
          @keydown.enter.exact.prevent="send"
        />
        <div class="chat-main__actions">
          <span class="app-muted">
            {{ mode === 'generate' ? 'SSE 事件：message_start / delta / citation / done / error' : '当前走已实现的向量检索接口' }}
          </span>
          <el-button v-if="streaming" @click="stop">
            <el-icon><VideoPause /></el-icon>
            <span>停止</span>
          </el-button>
          <el-button type="primary" :disabled="!canSend()" :loading="streaming" @click="send">
            <el-icon><Promotion /></el-icon>
            <span>发送</span>
          </el-button>
        </div>
      </footer>
    </section>
  </div>
</template>

<style scoped>
.chat-page {
  display: flex;
  gap: 14px;
  height: calc(100vh - 96px);
  min-height: 520px;
}

.chat-side {
  width: 240px;
  flex: 0 0 auto;
  background: var(--app-panel);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius);
  box-shadow: var(--app-shadow);
  display: flex;
  flex-direction: column;
  padding: 12px;
  gap: 10px;
}

.chat-side__new {
  width: 100%;
}

.chat-side__label {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  font-size: 12.5px;
  color: var(--app-text-muted);
}

.chat-side__list {
  flex: 1;
  min-height: 0;
}

.chat-item {
  padding: 9px 10px;
  border-radius: 8px;
  cursor: pointer;
  border: 1px solid transparent;
  margin-bottom: 6px;
}

.chat-item:hover {
  background: #f8fafc;
}

.chat-item.is-active {
  background: #eff6ff;
  border-color: #bfdbfe;
}

.chat-item__title {
  font-size: 13px;
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.chat-item__meta {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 11.5px;
  color: #94a3b8;
  margin-top: 2px;
}

.chat-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  background: var(--app-panel);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius);
  box-shadow: var(--app-shadow);
}

.chat-main__head {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 12px 16px;
  border-bottom: 1px solid var(--app-border);
  flex-wrap: wrap;
}

.chat-main__topk {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 12.5px;
  color: var(--app-text-muted);
}

.chat-main__tenant {
  font-size: 12.5px;
  margin-left: auto;
}

.chat-main__tip {
  padding: 8px 16px;
  font-size: 12.5px;
  color: #475569;
  background: #f8fafc;
  border-bottom: 1px solid var(--app-border);
  line-height: 1.6;
}

.chat-main__body {
  flex: 1;
  min-height: 0;
  overflow: auto;
  padding: 18px 16px;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.bubble {
  display: flex;
  gap: 10px;
  align-items: flex-start;
}

.bubble.is-user {
  flex-direction: row-reverse;
}

.bubble__avatar {
  width: 28px;
  height: 28px;
  border-radius: 8px;
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 12px;
  font-weight: 600;
  background: #e2e8f0;
  color: #334155;
}

.bubble.is-user .bubble__avatar {
  background: var(--app-brand);
  color: #fff;
}

.bubble__content {
  max-width: min(760px, 82%);
  background: #f8fafc;
  border: 1px solid var(--app-border);
  border-radius: 10px;
  padding: 10px 14px;
}

.bubble.is-user .bubble__content {
  background: #eff6ff;
  border-color: #bfdbfe;
}

.bubble__text {
  white-space: pre-wrap;
  word-break: break-word;
  line-height: 1.7;
}

.bubble__error {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-top: 8px;
  color: #b45309;
  font-size: 12.5px;
}

.bubble__refs {
  margin-top: 10px;
}

.bubble__cursor {
  margin-top: 6px;
  font-size: 12px;
  color: #94a3b8;
}

.chat-main__input {
  border-top: 1px solid var(--app-border);
  padding: 12px 16px 14px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.chat-main__actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 10px;
}

.chat-main__actions .app-muted {
  margin-right: auto;
  font-size: 12px;
}

@media (max-width: 900px) {
  .chat-page {
    flex-direction: column;
    height: auto;
  }

  .chat-side {
    width: auto;
  }

  .chat-main {
    min-height: 520px;
  }
}
</style>
