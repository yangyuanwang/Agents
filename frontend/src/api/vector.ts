import { request } from './http'
import { listKnowledgeBases } from './knowledge'
import type {
  VectorAddRequest,
  VectorAddResponse,
  VectorSearchRequest,
  VectorSearchResult
} from '@/types/vector'

/** POST /api/vector/add —— 仅租户 OWNER/ADMIN；tenantId 从 JWT Principal 解析。 */
export function addVector(payload: Omit<VectorAddRequest, 'tenantId'>): Promise<VectorAddResponse> {
  return request<VectorAddResponse>({
    method: 'post',
    url: '/vector/add',
    data: payload
  })
}

/** POST /api/vector/search —— 租户范围由服务端按 Principal 决定。 */
export function searchVectors(payload: Omit<VectorSearchRequest, 'tenantId'>): Promise<VectorSearchResult[]> {
  return request<VectorSearchResult[]>({
    method: 'post',
    url: '/vector/search',
    data: {
      // 后端 VectorSearchRequest 中 knowledgeBaseId 为 @NotNull 必填（检索按知识库 + 租户过滤）。
      knowledgeBaseId: payload.knowledgeBaseId,
      query: payload.query,
      // 后端 topK 受 @Min(1) @Max(100) 约束，越界会直接 400。
      topK: Math.min(100, Math.max(1, payload.topK))
    }
  })
}

/** Dashboard/evaluation have no bound KB selector; use the first KB actually visible to this user. */
export async function searchFirstAccessibleKnowledgeBase(payload: Omit<VectorSearchRequest, 'tenantId' | 'knowledgeBaseId'>): Promise<VectorSearchResult[]> {
  const visible = await listKnowledgeBases({ page: 1, size: 1 })
  const knowledgeBaseId = visible.items[0]?.id
  if (!knowledgeBaseId) throw new Error('当前账号没有可检索的知识库')
  return searchVectors({ ...payload, knowledgeBaseId })
}
