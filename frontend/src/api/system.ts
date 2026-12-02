import { ACTUATOR_BASE_URL, API_BASE_URL, request } from './http'
import type { HealthResponse } from '@/types/vector'

/** GET /actuator/health —— 已实现。 */
export function fetchHealth(): Promise<HealthResponse> {
  return request<HealthResponse>({
    method: 'get',
    url: '/health',
    baseURL: ACTUATOR_BASE_URL,
    timeout: 8000,
    silent: true
  })
}

/** GET /actuator/info —— 已暴露，但没有配置 build/git 信息时返回空对象。 */
export function fetchInfo(): Promise<Record<string, unknown>> {
  return request<Record<string, unknown>>({
    method: 'get',
    url: '/info',
    baseURL: ACTUATOR_BASE_URL,
    timeout: 8000,
    silent: true
  })
}

/** GET /api/dashboard/stats —— 待开发，后端没有统计聚合接口。 */
export function fetchDashboardStats(): Promise<Record<string, number>> {
  return request<Record<string, number>>({ method: 'get', url: '/dashboard/stats', silent: true })
}

export const systemApiBase = API_BASE_URL
