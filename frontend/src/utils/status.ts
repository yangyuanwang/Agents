/**
 * 全站状态值的中文展示映射（后端存储/接口仍传英文枚举，只在展示层翻译）。
 * 按业务域分表，避免同一枚举在不同语境下译法冲突（如 ACTIVE 对账号是"启用"、对文档是"正常"）。
 * 查不到的值原样返回，后端新增状态时界面不会变成空白。
 */

export type StatusTagType = 'success' | 'warning' | 'info' | 'danger'

/** 文档与文档版本状态（document.status / document_version.status）。 */
export const DOCUMENT_STATUS_LABELS: Record<string, string> = {
  ACTIVE: '正常',
  UPLOADED: '待处理',
  PROCESSING: '处理中',
  COMPLETED: '已完成',
  FAILED: '失败',
  CANCELLED: '已取消',
  DELETED: '已删除'
}

/** 切片向量索引状态（chunk_vector.index_status，前端列表对未登记切片用 NONE）。 */
export const INDEX_STATUS_LABELS: Record<string, string> = {
  INDEXED: '已索引',
  PENDING: '待索引',
  FAILED: '索引失败',
  DELETED: '已删除',
  DISABLED: '已停用',
  NONE: '未索引'
}

/** 账号/租户的启用状态（user.status / tenant.status）。 */
export const ACCOUNT_STATUS_LABELS: Record<string, string> = {
  ACTIVE: '启用',
  DISABLED: '禁用',
  LOCKED: '已锁定'
}

/** 租户成员关系状态（tenant_member.status）。 */
export const MEMBERSHIP_STATUS_LABELS: Record<string, string> = {
  ACTIVE: '已加入',
  INVITED: '待接受',
  DISABLED: '已禁用'
}

/** Spring Boot Actuator health 的 status 字段。 */
export const HEALTH_STATUS_LABELS: Record<string, string> = {
  UP: '正常',
  DOWN: '异常',
  OUT_OF_SERVICE: '维护中',
  UNKNOWN: '未知'
}

/** 按映射表翻译状态；空值展示为 "-"。 */
export function statusLabel(labels: Record<string, string>, status: string | null | undefined): string {
  if (status === undefined || status === null || status === '') {
    return '-'
  }
  return labels[status] ?? status
}

/** el-tag 颜色约定：完成/可用=绿，进行中/等待=黄，失败/删除/停用=红，其余=灰。 */
export function statusTagType(status: string): StatusTagType {
  if (status === 'ACTIVE' || status === 'COMPLETED' || status === 'INDEXED' || status === 'UP') {
    return 'success'
  }
  if (status === 'FAILED' || status === 'DELETED' || status === 'DISABLED' || status === 'DOWN') {
    return 'danger'
  }
  if (status === 'UPLOADED' || status === 'PROCESSING' || status === 'PENDING' || status === 'INVITED') {
    return 'warning'
  }
  return 'info'
}
