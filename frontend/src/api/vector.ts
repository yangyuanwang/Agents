import { request } from './http'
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
      query: payload.query,
      // 后端 topK 受 @Min(1) @Max(100) 约束，越界会直接 400。
      topK: Math.min(100, Math.max(1, payload.topK))
    }
  })
}
