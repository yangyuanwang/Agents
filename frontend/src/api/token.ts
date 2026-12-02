/**
 * 内存令牌持有器：access token 只保存在内存（不落 localStorage），
 * http 拦截器与 SSE 都从这里取值，避免 store 循环依赖。
 */
let accessToken: string | null = null

export function setAccessToken(token: string | null): void {
  accessToken = token
}

export function getAccessToken(): string | null {
  return accessToken
}

export function clearAccessToken(): void {
  accessToken = null
}
