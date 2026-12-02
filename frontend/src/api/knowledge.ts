import { request } from './http'
import type { KnowledgeBase } from '@/types/domain'

export interface KnowledgeBasePage {
  items: KnowledgeBase[]
  total: number
  page: number
  size: number
}

/** GET /api/knowledge-bases：OWNER/ADMIN 可见全租户 KB，MEMBER 仅见显式授权的 KB（ACL-01）。 */
export function listKnowledgeBases(params: { page?: number; size?: number }): Promise<KnowledgeBasePage> {
  return request<KnowledgeBasePage>({
    method: 'get',
    url: '/knowledge-bases',
    params: { page: 1, size: 100, ...params },
    silent: true
  })
}

/** 创建 KB：租户/创建者从 JWT Principal 解析，创建者自动成为 KB_ADMIN（DR-07）。 */
export interface KnowledgeBaseCreatePayload {
  name: string
  description: string | null
}

export function createKnowledgeBase(payload: KnowledgeBaseCreatePayload): Promise<KnowledgeBase> {
  return request<KnowledgeBase>({ method: 'post', url: '/knowledge-bases', data: payload, silent: true })
}

/** PUT /api/knowledge-bases/{id}：需要 KB_ADMIN（或租户 OWNER/ADMIN）。 */
export function updateKnowledgeBase(
  id: string,
  payload: { name: string; description: string | null }
): Promise<KnowledgeBase> {
  return request<KnowledgeBase>({ method: 'put', url: `/knowledge-bases/${id}`, data: payload, silent: true })
}

/** DELETE /api/knowledge-bases/{id}：需要 KB_ADMIN（或租户 OWNER/ADMIN）。 */
export function deleteKnowledgeBase(id: string): Promise<void> {
  return request<void>({ method: 'delete', url: `/knowledge-bases/${id}`, silent: true })
}
