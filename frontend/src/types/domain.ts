import type { VectorSearchResult } from './vector'

export interface KnowledgeBase {
  id: string
  tenantId: string
  name: string
  description: string | null
  status?: string
  createdBy?: string
  createdAt?: string
  updatedAt?: string
}

export interface ChatMessage {
  id: string
  role: 'user' | 'assistant'
  content: string
  createdAt: string
  /** 引用来源：仅检索来自 vector.search，生成模式来自 chat citation 事件。 */
  references?: VectorSearchResult[]
  referenceSource?: 'vector-search' | 'citation'
  /** 触发本条助手消息的用户提问；仅检索模式用于回答正文关键词加粗与引用命中标记。 */
  question?: string
  streaming?: boolean
  error?: string
}

/**
 * 侧栏合并浏览器本地的仅检索会话和服务端持久化的生成会话。
 * serverId 非空表示该会话在 POST /api/conversations 创建，消息与引用可从服务端恢复。
 */
export interface Conversation {
  id: string
  title: string
  tenantId: string
  createdAt: string
  updatedAt: string
  messages: ChatMessage[]
  /** true 表示该记录本身没有服务端会话列表/删除接口支撑。 */
  localOnly: boolean
  serverId?: string
  /** 创建服务端会话时选择的知识库；后续生成不能切换到其他 KB。 */
  serverKnowledgeBaseId?: string
  /** 已从服务端读取完整消息/Citation 快照，避免空会话重复加载。 */
  serverHistoryLoaded?: boolean
}

/** GET /api/conversations 返回项；tenantId/userId 是开发期上下文，不是认证身份。 */
export interface ServerConversation {
  id: string
  tenantId: string
  userId: string
  knowledgeBaseId: string
  title: string
  status: string
  createdAt: string
  updatedAt: string
}

export interface ServerConversationPage {
  items: ServerConversation[]
  total: number
  page: number
  size: number
}

export interface ServerCitation {
  id: string
  rank: number
  documentId: string
  documentVersionId: string
  chunkId: string
  documentTitleSnapshot: string | null
  excerptSnapshot: string | null
  sourceLocator: string | null
}

export interface ServerChatMessage {
  id: string
  sequenceNo: number
  role: 'USER' | 'ASSISTANT' | 'SYSTEM' | 'TOOL'
  content: string
  status: string
  modelName: string | null
  errorCode: string | null
  createdAt: string
  completedAt: string | null
  citations: ServerCitation[]
}

export interface ServerConversationDetail extends ServerConversation {
  messages: ServerChatMessage[]
}

/** SSE citation 载荷；score 只在事件中出现，citation 表没有 score 列。 */
export interface ChatCitationEvent {
  messageId: string
  rank: number
  documentId: string
  documentVersionId: string
  chunkId: string
  score: number | null
  documentTitleSnapshot: string | null
  excerptSnapshot: string | null
  sourceLocator: string | null
}

export interface EvaluationCase {
  id: string
  question: string
  /** 期望在 topK 命中结果里出现的片段 id 或关键词，任一命中即算 hit。 */
  expect: string
}

export interface EvaluationCaseResult {
  caseId: string
  question: string
  hit: boolean
  rank: number | null
  latencyMs: number
  topK: number
  results: VectorSearchResult[]
  error?: string
}

export interface Tenant {
  id: string
  name: string
  createdAt?: string
}

export interface AppUser {
  id: string
  username: string
  displayName?: string
  role?: string
  tenantId?: string
}

// ---------------------------------------------------------------- V1.0 P0 认证/授权（AUTH-01/TEN-01/ACL-01）

/** /api/auth/me 与登录响应的用户视图；不含任何凭据。 */
export interface AuthUser {
  id: string
  username: string | null
  email: string | null
  displayName: string
  forcePasswordChange: boolean
  systemAdmin: boolean
}

/** 当前用户在某个租户的成员关系。 */
export interface Membership {
  tenantId: string
  tenantName: string
  tenantSlug: string | null
  role: 'OWNER' | 'ADMIN' | 'MEMBER'
  status: 'INVITED' | 'ACTIVE' | 'REMOVED'
}

/** GET /api/admin/users 列表项（SYSTEM_ADMIN 管理面）。 */
export interface AdminUserView {
  id: string
  username: string | null
  email: string | null
  displayName: string
  status: string
  forcePasswordChange: boolean
  systemAdmin: boolean
  createdAt: string
}

/** GET /api/admin/tenants 列表项。 */
export interface TenantAdminView {
  id: string
  name: string
  slug: string | null
  status: string
  createdAt: string
  updatedAt: string
}

/** GET /api/tenants/{id}/members 列表项（OWNER/ADMIN 管理面）。 */
export interface MemberView {
  userId: string
  username: string | null
  email: string | null
  displayName: string | null
  userStatus: string | null
  role: 'OWNER' | 'ADMIN' | 'MEMBER'
  memberStatus: 'INVITED' | 'ACTIVE' | 'REMOVED'
  joinedAt: string | null
}

/** GET /api/knowledge-bases/{id}/members 列表项（NEW-KB-1）。 */
export interface KbMemberView {
  id: string
  userId: string
  username: string | null
  displayName: string | null
  role: 'KB_ADMIN' | 'EDITOR' | 'VIEWER'
  status: string
  createdAt: string
}
