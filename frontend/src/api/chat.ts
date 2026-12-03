import { API_BASE_URL, request } from './http'
import { getAccessToken } from './token'
import { streamSse, type SseEvent } from '@/utils/sse'
import type { ServerConversation, ServerConversationDetail, ServerConversationPage } from '@/types/domain'

/**
 * 会话与生成接口（已实现并验证）。身份从 JWT Principal 解析（AUTH-01），
 * 租户边界由 access token 的 tid claim 决定，请求不再携带 tenantId/userId。
 */
export interface ChatStreamPayload {
  conversationId: string
  message: string
  topK: number
}

export interface ConversationCreatePayload {
  knowledgeBaseId: string
  title?: string
}

export const CHAT_STREAM_URL = `${API_BASE_URL}/chat/stream`

export function streamChat(
  payload: ChatStreamPayload,
  handlers: { onEvent: (event: SseEvent) => void; onOpen?: (status: number, type: string) => void },
  signal?: AbortSignal
): Promise<void> {
  const token = getAccessToken()
  return streamSse({
    url: CHAT_STREAM_URL,
    body: payload,
    headers: token ? { Authorization: `Bearer ${token}` } : undefined,
    signal,
    ...handlers
  })
}

/** POST /api/conversations -> 201 ConversationResponse。 */
export function createConversation(payload: ConversationCreatePayload): Promise<ServerConversation> {
  return request<ServerConversation>({ method: 'post', url: '/conversations', data: payload, silent: true })
}

/** GET /api/conversations?page&size -> {items,total,page,size}；会话归属当前登录用户。 */
export function listConversations(params: { page?: number; size?: number }): Promise<ServerConversationPage> {
  return request<ServerConversationPage>({
    method: 'get',
    url: '/conversations',
    params: { page: 1, size: 20, ...params },
    silent: true
  })
}

/** GET /api/conversations/{id}，包含已持久化的消息与引用。 */
export function fetchConversation(id: string): Promise<ServerConversationDetail> {
  return request<ServerConversationDetail>({
    method: 'get',
    url: `/conversations/${id}`,
    silent: true
  })
}

/**
 * PATCH /api/conversations/{id}：会话改名（FR-CHAT-02），标题 1..255，仅本人 ACTIVE 会话。
 */
export function updateConversationTitle(id: string, title: string): Promise<ServerConversation> {
  return request<ServerConversation>({
    method: 'patch',
    url: `/conversations/${id}`,
    data: { title },
    silent: true
  })
}

/**
 * DELETE /api/conversations/{id}：逻辑删除，幂等 204，立即对列表/详情不可见（FR-CHAT-02）。
 * 物理清理按保留期异步执行，不在本接口范围。
 */
export function removeConversation(id: string): Promise<void> {
  return request<void>({ method: 'delete', url: `/conversations/${id}`, silent: true })
}
