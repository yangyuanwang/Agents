import { http, request } from './http'

export type DocumentStatus = 'ACTIVE' | 'UPLOADED' | 'PROCESSING' | 'COMPLETED' | 'FAILED' | 'CANCELLED' | 'DELETED'

/** 切片在向量库中的索引状态，检索门禁只放行 INDEXED。 */
export type ChunkIndexStatus = 'INDEXED' | 'PENDING' | 'FAILED' | 'DELETED' | 'DISABLED' | 'NONE'

export interface DocumentVersion {
  id: string
  documentId: string
  versionNo: number
  fileObjectId: string
  sha256: string
  mediaType: string
  byteSize: number
  originalFilename: string | null
  status: DocumentStatus
  createdAt: string
  activatedAt?: string | null
  errorCode?: string | null
  errorMessage?: string | null
  taskStatus?: string | null
  taskStage?: string | null
  taskProgress?: number | null
  taskAttempt?: number | null
  taskMaxAttempts?: number | null
  taskErrorCode?: string | null
  taskErrorMessage?: string | null
}

export interface DocumentRecord {
  id: string
  tenantId: string
  knowledgeBaseId: string
  displayName: string
  status: DocumentStatus
  activeVersionId?: string | null
  versionCount: number
  activeVersion?: DocumentVersion | null
  createdAt: string
  updatedAt: string
}

export interface DocumentPage {
  items: DocumentRecord[]
  total: number
  page: number
  size: number
}

export interface FileObjectUploadResult {
  id: string
  tenantId: string
  sha256: string
  byteSize: number
  mediaType: string
  storageStatus: string
  createdAt: string
}

export function listDocuments(params: {
  knowledgeBaseId: string
  page: number
  size: number
  keyword?: string
}): Promise<DocumentPage> {
  return request<DocumentPage>({ method: 'get', url: '/documents', params, silent: true })
}

export function getDocument(id: string, knowledgeBaseId: string): Promise<DocumentRecord> {
  return request<DocumentRecord>({ method: 'get', url: `/documents/${id}`, params: { knowledgeBaseId }, silent: true })
}

export function createDocument(payload: { knowledgeBaseId: string; displayName: string }): Promise<DocumentRecord> {
  return request<DocumentRecord>({ method: 'post', url: '/documents', data: payload, silent: true })
}

export function updateDocument(
  id: string,
  knowledgeBaseId: string,
  payload: { displayName: string }
): Promise<DocumentRecord> {
  return request<DocumentRecord>({ method: 'put', url: `/documents/${id}`, params: { knowledgeBaseId }, data: payload, silent: true })
}

export function deleteDocument(id: string, knowledgeBaseId: string): Promise<void> {
  return request<void>({ method: 'delete', url: `/documents/${id}`, params: { knowledgeBaseId }, silent: true })
}

export function uploadFile(
  knowledgeBaseId: string,
  file: File,
  onProgress?: (percent: number) => void
): Promise<FileObjectUploadResult> {
  const form = new FormData()
  form.append('knowledgeBaseId', knowledgeBaseId)
  form.append('file', file)
  return request<FileObjectUploadResult>({
    method: 'post',
    url: '/files/upload',
    data: form,
    timeout: 120000,
    onUploadProgress: (event) => {
      if (event.total) onProgress?.(Math.round((event.loaded * 100) / event.total))
    },
    silent: true
  })
}

export function listDocumentVersions(documentId: string): Promise<DocumentVersion[]> {
  return request<DocumentVersion[]>({ method: 'get', url: `/documents/${documentId}/versions`, silent: true })
}

export function getDocumentVersion(documentId: string, versionId: string): Promise<DocumentVersion> {
  return request<DocumentVersion>({ method: 'get', url: `/documents/${documentId}/versions/${versionId}`, silent: true })
}

export function readAuthorizedChunkSource(knowledgeBaseId: string, documentId: string, versionId: string, chunkId: string): Promise<{ documentId: string; versionId: string; chunkId: string; content: string }> {
  return request({ method: 'get', url: `/knowledge-bases/${knowledgeBaseId}/documents/${documentId}/versions/${versionId}/chunks/${chunkId}/source`, silent: true })
}

export async function downloadDocumentVersion(params: { knowledgeBaseId: string; documentId: string; versionId: string; fileObjectId: string }): Promise<void> {
  const response = await http.get(`/files/${params.fileObjectId}/download`, { params: { knowledgeBaseId: params.knowledgeBaseId, documentId: params.documentId, versionId: params.versionId }, responseType: 'blob', silent: true })
  const blob = new Blob([response.data], { type: String(response.headers['content-type'] ?? '') })
  const disposition = String(response.headers['content-disposition'] ?? '')
  const encoded = disposition.match(/filename\*=UTF-8''([^;]+)/i)?.[1]
  const filename = encoded ? decodeURIComponent(encoded) : `document-${params.versionId}`
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement('a'); anchor.href = url; anchor.download = filename; anchor.click()
  URL.revokeObjectURL(url)
}

export function createDocumentVersion(
  documentId: string,
  payload: { fileObjectId: string; originalFilename: string }
): Promise<DocumentVersion> {
  return request<DocumentVersion>({ method: 'post', url: `/documents/${documentId}/versions`, data: payload, silent: true })
}

export function setActiveDocumentVersion(documentId: string, versionId: string): Promise<DocumentRecord> {
  return request<DocumentRecord>({ method: 'put', url: `/documents/${documentId}/active-version`, data: { versionId }, silent: true })
}

export function cancelDocumentVersion(documentId: string, versionId: string, reason: string): Promise<{ versionId: string; cancellationRequested: boolean }> {
  return request({ method: 'post', url: `/documents/${documentId}/versions/${versionId}/cancel`, data: { reason }, silent: true })
}

export function retryDocumentVersion(documentId: string, versionId: string): Promise<DocumentVersion> {
  return request({ method: 'post', url: `/documents/${documentId}/versions/${versionId}/retry`, silent: true })
}

export function retryDocumentVersionCleanup(knowledgeBaseId: string, documentId: string, versionId: string): Promise<{ versionId: string; cleanupQueued: boolean }> {
  return request({ method: 'post', url: `/documents/knowledge-bases/${knowledgeBaseId}/documents/${documentId}/versions/${versionId}/cleanup-retry`, silent: true })
}

export interface ChunkRecord {
  id: string
  documentId: string
  documentVersionId: string
  chunkIndex: number
  content: string
  tokenCount: number | null
  contentSha256: string | null
  metadata: Record<string, unknown> | null
  indexStatus: ChunkIndexStatus
  createdAt: string
}

export interface ChunkPage {
  items: ChunkRecord[]
  total: number
  page: number
  size: number
  documentId: string
  documentVersionId: string | null
  versionNo: number | null
  versionStatus: DocumentStatus | null
  embeddingProfileId: string | null
  errorCode?: string | null
  errorMessage?: string | null
}

export interface ChunkDeleteResult {
  id: string
  indexRemoved: boolean
  chunkRowDeleted: boolean
  retainedForCitations: number
  cleanupScheduled: boolean
}

/**
 * 按文档分页读取切片。versionId 省略时后端取活动版本，没有活动版本则取最新版本，
 * 因此处理失败（还没激活）也能看到已经落库的切片。
 */
export function listChunks(params: {
  documentId: string
  knowledgeBaseId: string
  versionId?: string
  page: number
  size: number
}): Promise<ChunkPage> {
  return request<ChunkPage>({
    method: 'get',
    url: `/documents/${params.documentId}/chunks`,
    params: {
      knowledgeBaseId: params.knowledgeBaseId,
      versionId: params.versionId,
      page: params.page,
      size: params.size
    },
    silent: true
  })
}

export function deleteChunk(chunkId: string, knowledgeBaseId: string): Promise<ChunkDeleteResult> {
  return request<ChunkDeleteResult>({ method: 'delete', url: `/chunks/${chunkId}`, params: { knowledgeBaseId }, silent: true })
}

/** 只登记重索引任务（202），实际 embedding 是 Worker 异步做的。 */
export function reindexChunk(chunkId: string, knowledgeBaseId: string): Promise<{ id: string; status: string }> {
  return request<{ id: string; status: string }>({ method: 'post', url: `/chunks/${chunkId}/reindex`, params: { knowledgeBaseId }, silent: true })
}
