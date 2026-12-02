function pad(value: number): string {
  return value < 10 ? `0${value}` : String(value)
}

export function formatDateTime(value?: string | number | Date | null): string {
  if (value === undefined || value === null || value === '') {
    return '-'
  }
  const date = value instanceof Date ? value : new Date(value)
  if (Number.isNaN(date.getTime())) {
    return String(value)
  }
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(
    date.getHours()
  )}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
}

export function formatClock(value: string | number | Date): string {
  const date = value instanceof Date ? value : new Date(value)
  if (Number.isNaN(date.getTime())) {
    return ''
  }
  return `${pad(date.getHours())}:${pad(date.getMinutes())}`
}

export function formatBytes(size?: number): string {
  if (size === undefined || size === null || Number.isNaN(size)) {
    return '-'
  }
  if (size < 1024) {
    return `${size} B`
  }
  const units = ['KB', 'MB', 'GB']
  let value = size / 1024
  let index = 0
  while (value >= 1024 && index < units.length - 1) {
    value /= 1024
    index += 1
  }
  return `${value.toFixed(1)} ${units[index]}`
}

/** 相似度分数：后端 VectorSearchResult.score 是 0..1 的 Cosine 相关度。 */
export function formatScore(score: number): string {
  if (!Number.isFinite(score)) {
    return '-'
  }
  return score.toFixed(4)
}

export function formatPercent(value?: number | null): string {
  if (value === undefined || value === null || !Number.isFinite(value)) {
    return '-'
  }
  return `${(value * 100).toFixed(1)}%`
}

export function truncate(text: string, max = 120): string {
  if (text.length <= max) {
    return text
  }
  return `${text.slice(0, max)}…`
}

/**
 * 从提问里提取要加粗的关键词：先按非字母数字切分（兼容中英文标点），
 * 无标点的长中文串再用浏览器原生 Intl.Segmenter 做中文分词（零依赖，不支持时整句兜底），
 * 保留长度 ≥2 的词，去重后长词优先（"二氧化碳"不被"氧化"抢先匹配），最多 8 个。
 */
export function questionKeywords(question: string): string[] {
  const seen = new Set<string>()
  const unique: string[] = []
  for (const token of question.split(/[^\p{L}\p{N}]+/u)) {
    if (token.length < 2) {
      continue
    }
    for (const word of splitCjkPhrase(token)) {
      const key = word.toLowerCase()
      if (!seen.has(key)) {
        seen.add(key)
        unique.push(word)
      }
    }
  }
  return unique.sort((a, b) => b.length - a.length).slice(0, 8)
}

/** Intl.Segmenter 的最小结构类型，避免依赖 tsconfig 的 lib 版本。 */
type CjkSegmenter = { segment(input: string): Iterable<{ segment: string; isWordLike?: boolean }> }

let cjkSegmenter: CjkSegmenter | null | undefined

/** 长中文串（≥4 字且含汉字）按词切分；Segmenter 不可用或没切出词时原样返回。 */
function splitCjkPhrase(token: string): string[] {
  if (token.length < 4 || !/\p{Script=Han}/u.test(token)) {
    return [token]
  }
  if (cjkSegmenter === undefined) {
    const intl = globalThis.Intl as unknown as {
      Segmenter?: new (locale: string, options: { granularity: 'word' }) => CjkSegmenter
    }
    cjkSegmenter = intl.Segmenter ? new intl.Segmenter('zh', { granularity: 'word' }) : null
  }
  if (!cjkSegmenter) {
    return [token]
  }
  const words: string[] = []
  for (const item of cjkSegmenter.segment(token)) {
    if (item.isWordLike && item.segment.length >= 2) {
      words.push(item.segment)
    }
  }
  return words.length > 0 ? words : [token]
}

/**
 * 把文本里出现的提问关键词包成 Markdown 加粗（**词**），由 MarkdownView 渲染成 <strong>。
 * 大小写不敏感、保留原文；含 Markdown 特殊字符的关键词直接跳过，避免破坏渲染。
 */
export function boldKeywords(text: string, keywords: string[]): string {
  const usable = keywords.filter((keyword) => !/[*_`~[\]<>|\\#()!]/.test(keyword))
  if (usable.length === 0) {
    return text
  }
  const pattern = usable
    .map((keyword) => keyword.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))
    .join('|')
  return text.replace(new RegExp(`(${pattern})`, 'gi'), '**$1**')
}

/** metadata 里除内部字段外的可读键值，用于切片来源展示。 */
export function readableMetadata(metadata?: Record<string, unknown>): Array<[string, string]> {
  if (!metadata) {
    return []
  }
  const hidden = new Set(['index_flag', 'distance', '_id_is_generated'])
  return Object.entries(metadata)
    .filter(([key]) => !key.startsWith('{') && !hidden.has(key))
    .map(([key, value]) => [key, typeof value === 'object' ? JSON.stringify(value) : String(value)] as [string, string])
}

export function metadataValue(metadata: Record<string, unknown> | undefined, key: string): string {
  const value = metadata?.[key]
  return value === undefined || value === null ? '-' : String(value)
}

export function newId(prefix: string): string {
  const cryptoRef = globalThis.crypto
  if (cryptoRef && 'randomUUID' in cryptoRef) {
    return `${prefix}_${cryptoRef.randomUUID().slice(0, 8)}`
  }
  return `${prefix}_${Math.random().toString(36).slice(2, 10)}`
}

/**
 * 纯 UUID（不带前缀）。Qdrant 的 point id 只接受 UUID 或无符号整数，
 * 带前缀的 newId('chunk_xxx') 会被后端 500 拒绝（Invalid UUID string）。
 * 写向量的片段 id 必须用这个。
 */
export function newUuid(): string {
  const cryptoRef = globalThis.crypto
  if (cryptoRef && 'randomUUID' in cryptoRef) {
    return cryptoRef.randomUUID()
  }
  // RFC4122 v4 兜底（老浏览器 / 非安全上下文）
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (c) => {
    const r = (Math.random() * 16) | 0
    const v = c === 'x' ? r : (r & 0x3) | 0x8
    return v.toString(16)
  })
}
