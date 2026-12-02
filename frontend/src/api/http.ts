import axios, { AxiosError, type AxiosRequestConfig } from 'axios'
import { ElMessage } from 'element-plus'

import type { ErrorPayload } from '@/types/api'
import { getAccessToken, setAccessToken } from './token'

declare module 'axios' {
  export interface AxiosRequestConfig {
    /** 页面自己处理错误时置为 true，不弹全局提示。 */
    silent?: boolean
    /** 标记该请求是 401 后的静默重试，避免刷新循环。 */
    _retried?: boolean
  }
}

export const API_BASE_URL = import.meta.env.VITE_API_BASE_URL || '/api'
export const ACTUATOR_BASE_URL = import.meta.env.VITE_ACTUATOR_BASE_URL || '/actuator'

/** 后端还没实现这些路由时，Spring 返回的就是这几个状态码，视为"待开发"而不是故障。 */
const PENDING_STATUS = [404, 405, 415, 501]

/** 统一 envelope（ADR-010）：{code,message,data,traceId}。 */
export interface Envelope<T> {
  code: string
  message: string
  data: T
  traceId?: string
}

export class ApiError extends Error {
  readonly status?: number
  readonly pending: boolean
  readonly detail?: string
  /** 后端业务错误码（INVALID_CREDENTIALS 等），envelope 接口返回。 */
  readonly code?: string
  readonly traceId?: string

  constructor(
    message: string,
    options: { status?: number; pending?: boolean; detail?: string; code?: string; traceId?: string } = {}
  ) {
    super(message)
    this.name = 'ApiError'
    this.status = options.status
    this.pending = options.pending ?? false
    this.detail = options.detail
    this.code = options.code
    this.traceId = options.traceId
  }
}

export function isApiError(error: unknown): error is ApiError {
  return error instanceof ApiError
}

/** 接口未实现：页面据此渲染"待开发"面板，而不是当成报错或编造数据。 */
export function isPendingError(error: unknown): boolean {
  return isApiError(error) && error.pending
}

function toApiError(error: unknown): ApiError {
  if (error instanceof ApiError) {
    return error
  }

  if (axios.isCancel(error)) {
    return new ApiError('请求已取消', { pending: false })
  }

  if (error instanceof AxiosError) {
    const status = error.response?.status
    const payload = (error.response?.data ?? undefined) as ErrorPayload | undefined
    const pending = status !== undefined && PENDING_STATUS.includes(status)

    if (status === undefined) {
      const reason = error.code === 'ECONNABORTED' ? '请求超时' : '网络不可达'
      return new ApiError(`无法连接后端服务（${reason}）`, {
        detail: '请确认 Spring Boot 已启动，且 .env.development 的 VITE_PROXY_TARGET 指向正确端口',
        pending: false
      })
    }

    return new ApiError(payload?.message || payload?.error || error.message || '请求失败', {
      status,
      pending,
      code: payload?.code,
      traceId: payload?.traceId
    })
  }

  return new ApiError(error instanceof Error ? error.message : '未知错误')
}

export const http = axios.create({
  baseURL: API_BASE_URL,
  timeout: 20000,
  headers: { 'Content-Type': 'application/json' }
})

// Keep the browser/Axios in charge of the multipart boundary. The client-wide
// JSON default otherwise makes FormData requests arrive as application/json.
http.interceptors.request.use((config) => {
  if (typeof FormData !== 'undefined' && config.data instanceof FormData) {
    config.headers.delete('Content-Type')
  }
  // AUTH-01：所有业务请求携带内存中的 access token；过期由 401 静默刷新接管
  const token = getAccessToken()
  if (token) {
    config.headers.set('Authorization', `Bearer ${token}`)
  }
  return config
})

/** 401 时用 HttpOnly Cookie 里的 refresh token 静默刷新一次并重放原请求。 */
let refreshing: Promise<string | null> | null = null

async function tryRefresh(): Promise<string | null> {
  refreshing ??= axios
    .post<Envelope<{ accessToken: string; expiresIn: number }>>(
      `${API_BASE_URL}/auth/refresh`,
      { refreshToken: '' },
      { withCredentials: true }
    )
    .then((response) => {
      const token = response.data?.data?.accessToken ?? null
      setAccessToken(token)
      return token
    })
    .catch(() => null)
    .finally(() => {
      refreshing = null
    })
  return refreshing
}

/**
 * 统一异常处理：后端 ApiExceptionHandler 返回 {timestamp, error, message}（旧接口）
 * 或 {timestamp, code, message, traceId}（envelope 接口），这里收敛成 ApiError。
 */
http.interceptors.response.use(
  (response) => response,
  async (error: unknown) => {
    const apiError = toApiError(error)
    const config = error instanceof AxiosError ? error.config : undefined
    const silent = (config?.silent ?? false) as boolean

    // 登录/刷新接口本身的 401 不重试
    const isAuthEndpoint = config?.url?.includes('/auth/login') || config?.url?.includes('/auth/refresh')

    if (apiError.status === 401 && config && !config._retried && !isAuthEndpoint) {
      const token = await tryRefresh()
      if (token) {
        config._retried = true
        config.headers.set('Authorization', `Bearer ${token}`)
        return http.request(config)
      }
    }

    if (!silent && !apiError.pending) {
      ElMessage.error(apiError.detail ? `${apiError.message}：${apiError.detail}` : apiError.message)
    }

    return Promise.reject(apiError)
  }
)

/** 发请求并直接拿业务数据；异常一律以 ApiError 抛出。 */
export async function request<T>(config: AxiosRequestConfig): Promise<T> {
  const response = await http.request<T>(config)
  return response.data
}

/** 新增接口（AUTH/TEN/ACL）走 envelope：成功时解包 data，失败时透传业务错误码。 */
export async function requestEnvelope<T>(config: AxiosRequestConfig): Promise<T> {
  const response = await http.request<Envelope<T>>(config)
  return response.data.data
}

export { toApiError }
