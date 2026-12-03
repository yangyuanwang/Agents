import { computed, ref } from 'vue'
import { defineStore } from 'pinia'

import { newId } from '@/utils/format'
import type { ChatMessage, Conversation, ServerConversation, ServerConversationDetail } from '@/types/domain'

const STORAGE_KEY = 'rag-admin.conversations'

function load(): Conversation[] {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    if (!raw) {
      return []
    }
    const parsed = JSON.parse(raw) as Conversation[]
    return parsed.map((item) => ({ ...item, localOnly: !item.serverId }))
  } catch {
    return []
  }
}

export const useChatStore = defineStore('chat', () => {
  const conversations = ref<Conversation[]>(load())
  const activeId = ref<string>(conversations.value[0]?.id ?? '')

  const active = computed<Conversation | undefined>(
    () => conversations.value.find((item) => item.id === activeId.value)
  )

  const sorted = computed<Conversation[]>(() =>
    [...conversations.value].sort((a, b) => b.updatedAt.localeCompare(a.updatedAt))
  )

  function persist() {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(conversations.value.slice(0, 50)))
  }

  function createConversation(tenantId: string): Conversation {
    const now = new Date().toISOString()
    const conversation: Conversation = {
      id: newId('local'),
      title: '新会话',
      tenantId,
      createdAt: now,
      updatedAt: now,
      messages: [],
      localOnly: true
    }
    conversations.value.unshift(conversation)
    activeId.value = conversation.id
    persist()
    return conversation
  }

  function ensureActive(tenantId: string): Conversation {
    const current = active.value
    if (current) {
      return current
    }
    return createConversation(tenantId)
  }

  function addMessage(conversationId: string, message: ChatMessage) {
    const conversation = conversations.value.find((item) => item.id === conversationId)
    if (!conversation) {
      return
    }
    conversation.messages.push(message)
    conversation.updatedAt = new Date().toISOString()
    if (conversation.title === '新会话' && message.role === 'user') {
      conversation.title = message.content.slice(0, 24) || '新会话'
    }
    persist()
  }

  function patchMessage(conversationId: string, messageId: string, patch: Partial<ChatMessage>) {
    const conversation = conversations.value.find((item) => item.id === conversationId)
    const message = conversation?.messages.find((item) => item.id === messageId)
    if (!message) {
      return
    }
    Object.assign(message, patch)
    if (conversation) {
      conversation.updatedAt = new Date().toISOString()
    }
    persist()
  }

  /** 记录 POST /api/conversations 返回的服务端会话 ID，后续生成消息复用。 */
  function attachServerId(id: string, serverId: string, knowledgeBaseId?: string) {
    const conversation = conversations.value.find((item) => item.id === id)
    if (!conversation) {
      return
    }
    conversation.serverId = serverId
    if (knowledgeBaseId) {
      conversation.serverKnowledgeBaseId = knowledgeBaseId
    }
    persist()
  }

  function mergeServerConversations(items: ServerConversation[]) {
    for (const item of items) {
      const existing = conversations.value.find((entry) => entry.serverId === item.id)
      if (existing) {
        existing.title = item.title
        existing.updatedAt = item.updatedAt
        existing.serverKnowledgeBaseId = item.knowledgeBaseId
        existing.localOnly = false
        continue
      }
      conversations.value.push({
        id: newId('server'), title: item.title, tenantId: item.tenantId,
        createdAt: item.createdAt, updatedAt: item.updatedAt, messages: [],
        localOnly: false, serverId: item.id, serverKnowledgeBaseId: item.knowledgeBaseId
      })
    }
    persist()
  }

  function hydrateServerConversation(detail: ServerConversationDetail) {
    const conversation = conversations.value.find((entry) => entry.serverId === detail.id)
    if (!conversation) return
    let previousQuestion = ''
    conversation.messages = detail.messages.flatMap<ChatMessage>((item) => {
      if (item.role === 'USER') {
        previousQuestion = item.content
        return [{ id: item.id, role: 'user' as const, content: item.content, createdAt: item.createdAt }]
      }
      if (item.role !== 'ASSISTANT') return []
      const references = item.citations.map((citation) => ({
        id: citation.chunkId,
        content: citation.excerptSnapshot || '（该引用没有摘录）',
        score: 0,
        metadata: {
          rank: citation.rank, documentId: citation.documentId,
          documentVersionId: citation.documentVersionId, knowledgeBaseId: detail.knowledgeBaseId,
          chunkId: citation.chunkId, documentTitle: citation.documentTitleSnapshot ?? '',
          sourceLocator: citation.sourceLocator ?? ''
        }
      }))
      return [{
        id: item.id, role: 'assistant' as const, content: item.content, createdAt: item.createdAt,
        references: references.length ? references : undefined,
        referenceSource: references.length ? 'citation' as const : undefined,
        question: previousQuestion
      }]
    })
    conversation.title = detail.title
    conversation.updatedAt = detail.updatedAt
    conversation.serverKnowledgeBaseId = detail.knowledgeBaseId
    conversation.localOnly = false
    conversation.serverHistoryLoaded = true
    persist()
  }

  function renameConversation(id: string, title: string) {
    const conversation = conversations.value.find((item) => item.id === id)
    if (!conversation) return
    conversation.title = title
    conversation.updatedAt = new Date().toISOString()
    persist()
  }

  function removeConversation(id: string) {
    conversations.value = conversations.value.filter((item) => item.id !== id)
    if (activeId.value === id) {
      activeId.value = conversations.value[0]?.id ?? ''
    }
    persist()
  }

  function clearAll() {
    conversations.value = []
    activeId.value = ''
    localStorage.removeItem(STORAGE_KEY)
  }

  return {
    conversations,
    sorted,
    activeId,
    active,
    createConversation,
    ensureActive,
    addMessage,
    patchMessage,
    attachServerId,
    mergeServerConversations,
    hydrateServerConversation,
    renameConversation,
    removeConversation,
    clearAll,
    persist
  }
})
