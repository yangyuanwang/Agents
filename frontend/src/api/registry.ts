import type { ApiEndpoint } from '@/types/api'

/**
 * 接口清单的唯一来源：后端加接口时改这里，Dashboard 与页面的状态标记都跟着变。
 * available 判定依据是后端 Controller 与集成测试的真实实现。
 */
export const API_ENDPOINTS: ApiEndpoint[] = [
  {
    key: 'auth.login',
    name: '登录',
    method: 'POST',
    path: '/api/auth/login',
    status: 'available',
    note: 'NEW-AUTH-1：{identifier,password} -> {accessToken,expiresIn,refreshToken,user}；Argon2id 校验、失败锁定 423、限流 429；refresh 另以 HttpOnly Cookie 下发。',
    usedBy: ['登录页']
  },
  {
    key: 'auth.refresh',
    name: '刷新令牌',
    method: 'POST',
    path: '/api/auth/refresh',
    status: 'available',
    note: 'NEW-AUTH-2：refresh 轮换，重用检测 409 TOKEN_REUSE 并撤销整族。',
    usedBy: ['HTTP/SSE 拦截器']
  },
  {
    key: 'auth.logout',
    name: '注销',
    method: 'POST',
    path: '/api/auth/logout',
    status: 'available',
    note: 'NEW-AUTH-3：撤销当前设备族，幂等 200。',
    usedBy: ['顶部导航']
  },
  {
    key: 'auth.me',
    name: '当前用户',
    method: 'GET',
    path: '/api/auth/me',
    status: 'available',
    note: 'NEW-AUTH-4：返回用户与租户成员关系。',
    usedBy: ['登录态']
  },
  {
    key: 'auth.change-password',
    name: '修改密码',
    method: 'POST',
    path: '/api/auth/change-password',
    status: 'available',
    note: 'NEW-AUTH-5：204；改密撤销全部 refresh。',
    usedBy: ['登录页']
  },
  {
    key: 'admin.users',
    name: '用户管理（SYSTEM_ADMIN）',
    method: 'GET',
    path: '/api/admin/users',
    status: 'available',
    note: 'DR-02/04：关闭公开注册；创建/重置下发一次性初始密码并强制改密；禁用即撤销全部 refresh。',
    usedBy: ['用户管理']
  },
  {
    key: 'admin.tenants',
    name: '租户管理（SYSTEM_ADMIN）',
    method: 'POST',
    path: '/api/admin/tenants',
    status: 'available',
    note: 'NEW-TEN-1：slug 唯一（409 SLUG_EXISTS），可选指定首个 OWNER；停用租户拒绝全部业务读写。',
    usedBy: ['租户管理']
  },
  {
    key: 'tenant.list',
    name: '我的成员租户',
    method: 'GET',
    path: '/api/tenants',
    status: 'available',
    note: 'TEN-01：返回当前用户的成员租户列表（含角色/状态）。',
    usedBy: ['租户切换', '租户管理']
  },
  {
    key: 'tenant.switch',
    name: '切换活动租户',
    method: 'POST',
    path: '/api/tenants/{id}/switch',
    status: 'available',
    note: 'TEN-01：校验 ACTIVE 成员关系后换发含新 tid 的 access token。',
    usedBy: ['租户切换']
  },
  {
    key: 'tenant.members',
    name: '租户成员管理',
    method: 'GET',
    path: '/api/tenants/{id}/members',
    status: 'available',
    note: 'NEW-TEN-2：OWNER/ADMIN 邀请（一次性令牌 7 日）、角色调整与移除；最后 OWNER 不可移除（409 OWNER_INVARIANT）。',
    usedBy: ['租户管理']
  },
  {
    key: 'tenant.owner-transfer',
    name: 'OWNER 转让',
    method: 'POST',
    path: '/api/tenants/{id}/owner-transfer',
    status: 'available',
    note: 'NEW-TEN-3：仅 OWNER；单事务旧 OWNER 降 ADMIN、新 OWNER 激活。',
    usedBy: ['租户管理']
  },
  {
    key: 'kb.members',
    name: 'KB 成员授权',
    method: 'GET',
    path: '/api/knowledge-bases/{id}/members',
    status: 'available',
    note: 'NEW-KB-1：KB_ADMIN/EDITOR/VIEWER；管理权为 OWNER/ADMIN 或 KB_ADMIN；重复授予 409、移除幂等 204。',
    usedBy: ['知识库管理']
  },
  {
    key: 'vector.add',
    name: '写入向量片段',
    method: 'POST',
    path: '/api/vector/add',
    status: 'available',
    note: '入参 id/content/category；tenantId 由服务端按 JWT Principal 注入，仅租户 OWNER/ADMIN 可调用，201 返回 {id, status:"stored"}。',
    usedBy: ['文档管理', '向量写入']
  },
  {
    key: 'vector.search',
    name: '相似度检索',
    method: 'POST',
    path: '/api/vector/search',
    status: 'available',
    note: '入参 knowledgeBaseId/query/topK(1..100)；服务端按 JWT 校验 KB VIEWER 权限并过滤 tenant+KB，RetrievalGate 拒绝无法关联文档状态的旧向量。',
    usedBy: ['切片管理', 'AI 对话（引用来源）', 'RAG 评估']
  },
  {
    key: 'system.health',
    name: '服务健康检查',
    method: 'GET',
    path: '/actuator/health',
    status: 'available',
    note: 'application.yml 暴露 health,info。',
    usedBy: ['首页 Dashboard', '顶部导航状态灯']
  },
  {
    key: 'system.info',
    name: '构建信息',
    method: 'GET',
    path: '/actuator/info',
    status: 'available',
    note: '默认无 build/git 信息时返回空对象，页面按空值处理。',
    usedBy: ['首页 Dashboard']
  },
  {
    key: 'chat.stream',
    name: '对话生成（SSE）',
    method: 'POST',
    path: '/api/chat/stream',
    status: 'available',
    note: 'Bearer JWT 认证；请求 {conversationId,message,topK}，响应 text/event-stream，事件固定为 message_start/delta/citation/done/error。校验失败在流开始前返回 400/401/403/404 JSON。',
    usedBy: ['AI 对话']
  },
  {
    key: 'conversation.create',
    name: '创建服务端会话',
    method: 'POST',
    path: '/api/conversations',
    status: 'available',
    note: 'Bearer JWT 认证；请求 {knowledgeBaseId,title?}，201 返回会话 DTO，归属当前登录用户与活动租户（tid claim）。',
    usedBy: ['AI 对话']
  },
  {
    key: 'conversation.list',
    name: '服务端会话列表',
    method: 'GET',
    path: '/api/conversations',
    status: 'available',
    note: 'Bearer JWT 认证；GET ?page=1&size=20，返回当前用户的会话分页 {items,total,page,size}。侧栏会话列表目前仍是浏览器 localStorage。',
    usedBy: ['AI 对话']
  },
  {
    key: 'conversation.detail',
    name: '服务端会话详情',
    method: 'GET',
    path: '/api/conversations/{id}',
    status: 'available',
    note: 'Bearer JWT 认证；返回会话及 messages/citations；citation 表没有 score 列，详情不含检索分数。不存在、已删除或越权返回 404。',
    usedBy: ['AI 对话']
  },
  {
    key: 'conversation.rename',
    name: '重命名服务端会话',
    method: 'PATCH',
    path: '/api/conversations/{id}',
    status: 'available',
    note: 'Bearer JWT 认证；请求 {title}（1..255），200 返回更新后的会话 DTO；仅本人 ACTIVE 会话可改，不存在/越权 404（FR-CHAT-02）。',
    usedBy: ['AI 对话']
  },
  {
    key: 'conversation.delete',
    name: '删除服务端会话',
    method: 'DELETE',
    path: '/api/conversations/{id}',
    status: 'available',
    note: 'Bearer JWT 认证；逻辑删除（status=DELETED + deleted_at），幂等 204，立即对列表/详情不可见；仅本人会话，跨用户/租户 404；物理清理按保留期异步执行（FR-CHAT-02）。',
    usedBy: ['AI 对话']
  },
  {
    key: 'knowledge.list',
    name: '知识库列表',
    method: 'GET',
    path: '/api/knowledge-bases',
    status: 'available',
    note: 'Bearer JWT 认证；OWNER/ADMIN 返回全租户 KB，MEMBER 仅返回显式授权的 KB（ACL-01）。分页 {items,total,page,size}。',
    usedBy: ['知识库管理', '首页 Dashboard']
  },
  {
    key: 'knowledge.create',
    name: '创建知识库',
    method: 'POST',
    path: '/api/knowledge-bases',
    status: 'available',
    note: 'Bearer JWT 认证；请求 {name,description}，成功 201 并返回知识库 DTO；租户 OWNER/ADMIN 可创建，创建者自动成为 KB_ADMIN（DR-07）。',
    usedBy: ['知识库管理']
  },
  {
    key: 'knowledge.update',
    name: '编辑知识库',
    method: 'PUT',
    path: '/api/knowledge-bases/{id}',
    status: 'available',
    note: 'Bearer JWT 认证；请求 name/description，需要 KB_ADMIN（或租户 OWNER/ADMIN）；已删除或不存在返回 404。',
    usedBy: ['知识库管理']
  },
  {
    key: 'knowledge.delete',
    name: '删除知识库',
    method: 'DELETE',
    path: '/api/knowledge-bases/{id}',
    status: 'available',
    note: 'Bearer JWT 认证；DELETE 返回 204；执行逻辑删除并保留关联数据，重复删除或不存在返回 404。',
    usedBy: ['知识库管理']
  },
  {
    key: 'document.upload',
    name: '文件上传并创建 FileObject',
    method: 'POST',
    path: '/api/files/upload',
    status: 'available',
    note: 'Bearer JWT 认证；multipart/form-data：knowledgeBaseId、file；需 KB EDITOR+。201 返回 FileObject DTO。',
    usedBy: ['文档管理']
  },
  {
    key: 'document.list',
    name: '文档列表与处理状态',
    method: 'GET',
    path: '/api/documents',
    status: 'available',
    note: 'Bearer JWT 认证；GET /api/documents?knowledgeBaseId&page&size&keyword，需 KB VIEWER+；返回 {items,total,page,size}。',
    usedBy: ['文档管理', '首页 Dashboard']
  },
  {
    key: 'document.create',
    name: '创建文档',
    method: 'POST',
    path: '/api/documents',
    status: 'available',
    note: 'Bearer JWT 认证；请求 {knowledgeBaseId,displayName}，需 KB EDITOR+；成功 201 返回 Document DTO。',
    usedBy: ['文档管理']
  },
  {
    key: 'document.detail',
    name: '文档详情',
    method: 'GET',
    path: '/api/documents/{id}',
    status: 'available',
    note: 'Bearer JWT 认证；查询参数 knowledgeBaseId，需 KB VIEWER+；返回 Document DTO 及服务端当前版本信息。',
    usedBy: ['文档管理']
  },
  {
    key: 'document.update',
    name: '编辑文档',
    method: 'PUT',
    path: '/api/documents/{id}',
    status: 'available',
    note: 'Bearer JWT 认证；查询参数 knowledgeBaseId，请求 {displayName}，需 KB EDITOR+。',
    usedBy: ['文档管理']
  },
  {
    key: 'document.delete',
    name: '删除文档',
    method: 'DELETE',
    path: '/api/documents/{id}',
    status: 'available',
    note: 'Bearer JWT 认证；DELETE /api/documents/{id}?knowledgeBaseId=...，需 KB EDITOR+；成功返回 204。',
    usedBy: ['文档管理']
  },
  {
    key: 'document.version.list',
    name: '文档版本列表',
    method: 'GET',
    path: '/api/documents/{id}/versions',
    status: 'available',
    note: 'Bearer JWT 认证；需 KB VIEWER+；返回该文档版本 DTO 数组。',
    usedBy: ['文档管理']
  },
  {
    key: 'document.version.detail',
    name: '文档版本详情',
    method: 'GET',
    path: '/api/documents/{id}/versions/{versionId}',
    status: 'available',
    note: 'Bearer JWT 认证；返回版本 DTO，包括 fileObjectId、sha256、mediaType、大小、原文件名、status、errorCode、errorMessage、activatedAt。',
    usedBy: ['文档管理']
  },
  {
    key: 'document.version.create',
    name: '创建文档版本',
    method: 'POST',
    path: '/api/documents/{id}/versions',
    status: 'available',
    note: 'Bearer JWT 认证；请求 {fileObjectId,originalFilename}，需 KB EDITOR+；成功 201，状态 UPLOADED，Worker 异步处理。',
    usedBy: ['文档管理']
  },
  {
    key: 'document.version.activate',
    name: '切换活动版本',
    method: 'PUT',
    path: '/api/documents/{id}/active-version',
    status: 'available',
    note: 'Bearer JWT 认证；请求 {versionId}，需 KB EDITOR+；仅 COMPLETED 版本可切换。DR-12：只有活动版本参与检索。',
    usedBy: ['文档管理']
  },
  {
    key: 'chunk.list',
    name: '按文档分页查切片',
    method: 'GET',
    path: '/api/documents/{id}/chunks',
    status: 'available',
    note: 'Bearer JWT 认证；查询参数 knowledgeBaseId 必填，versionId 可选（默认活动版本），需 KB VIEWER+。items[] 含 indexStatus（INDEXED/PENDING/FAILED/DELETED/DISABLED/NONE）。',
    usedBy: ['切片管理']
  },
  {
    key: 'chunk.delete',
    name: '删除 / 停用切片',
    method: 'DELETE',
    path: '/api/chunks/{id}',
    status: 'available',
    note: 'Bearer JWT 认证；需 KB EDITOR+。先失效索引再删向量点，被历史引用的切片只删索引保留正文；返回 {id,indexRemoved,chunkRowDeleted,retainedForCitations,cleanupScheduled}。',
    usedBy: ['切片管理']
  },
  {
    key: 'chunk.reindex',
    name: '重新索引单个切片',
    method: 'POST',
    path: '/api/chunks/{id}/reindex',
    status: 'available',
    note: 'Bearer JWT 认证；需 KB EDITOR+；202 {status:"queued"}，由 Worker 重新 embedding。',
    usedBy: ['切片管理']
  },
  {
    key: 'evaluation.run',
    name: '评估任务（指标）',
    method: 'POST',
    path: '/api/evaluations',
    status: 'pending',
    note: 'Faithfulness / Answer Relevancy / 幻觉风险需要 LLM 判定接口。',
    usedBy: ['RAG 评估']
  },
  {
    key: 'evaluation.list',
    name: '评估历史',
    method: 'GET',
    path: '/api/evaluations',
    status: 'pending',
    note: '待开发。',
    usedBy: ['RAG 评估']
  },
  {
    key: 'dashboard.stats',
    name: '统计概览',
    method: 'GET',
    path: '/api/dashboard/stats',
    status: 'pending',
    note: '知识库数 / 文档数 / 对话数 / 检索次数需要后端聚合，前端不做估算。',
    usedBy: ['首页 Dashboard']
  }
]

const ENDPOINT_INDEX = new Map(API_ENDPOINTS.map((item) => [item.key, item]))

export function endpoint(key: string): ApiEndpoint | undefined {
  return ENDPOINT_INDEX.get(key)
}

export function availableEndpoints(): ApiEndpoint[] {
  return API_ENDPOINTS.filter((item) => item.status === 'available')
}

export function pendingEndpoints(): ApiEndpoint[] {
  return API_ENDPOINTS.filter((item) => item.status === 'pending')
}
