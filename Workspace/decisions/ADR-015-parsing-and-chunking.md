# ADR-015：文档解析与切片参数

## 状态

Accepted（2026-12-03 V1.0 定稿）。本 ADR 落实 ADR-006/ADR-009 中标注 PENDING 的解析与切片细节。文中数值被 [`../requirements/V1.0-final-baseline.md`](../requirements/V1.0-final-baseline.md) 采纳为 V1.0 初始实施基线；压测与中文样本抽检属于上线后验证，调整参数走需求变更，不阻塞实现。

## 决策背景

ADR-005 确定了 `pdf/docx/txt/md` 四种可上传格式，ADR-006 确定了 `document_version → chunk` 的数据模型，但都没规定：用什么库把二进制变成文本、切片按什么策略断、`token_count` 怎么算、同一版本重跑如何保证切片不变。Worker 是至少一次执行（ADR-009），只要切片结果不稳定，重试就会在 MySQL 和 Qdrant 里留下互相矛盾的产物，检索门禁（一致性分析 C3）也无从判定。

## 决策内容

### 提取器与依赖

- PDF：Apache PDFBox 3.0.7，`Loader.loadPDF(byte[])` + `PDFTextStripper`，`setSortByPosition(true)` 保证多栏/导出工具打乱文本块时仍按版面顺序；`unitCount` 记录页数。
- DOCX：Apache POI 5.5.1（`poi-ooxml`），遍历 `XWPFDocument.getBodyElements()`，段落与表格按文档顺序输出，表格每行以 ` | ` 连接单元格；`unitCount` 记录段落数 + 表格行数。
- TXT/MD：直接按 UTF-8 严格解码，去掉 BOM。非法字节判为 `NOT_UTF8`，不做字符替换——宁可失败也不要静默写入乱码。
- 依赖版本同步登记在 [`../development/tech-stack.md`](../development/tech-stack.md)。

### 文本归一化（切片的前置条件）

`CRLF`/`CR`/`FF` → `LF`，`NBSP` → 普通空格，`U+2028/2029` → `LF`，删除行尾空白，连续 3 个以上换行折叠为 2，最后 trim。归一化必须先于切片，且切片字符区间（`metadata.startChar/endChar`）相对归一化后的全文计算，这样同一文件重放才能得到同一批切片。

### 切片策略 `PARAGRAPH_PRIORITY_V1`

字符级贪心切窗，不依赖分词器：

| 参数 | 默认值 | 配置键 |
|---|---|---|
| 目标长度 | 1200 字符 | `app.processing.chunk.target-characters` |
| 相邻重叠 | 150 字符 | `app.processing.chunk.overlap-characters` |
| 单片硬上限 | 4000 字符 | `app.processing.chunk.max-characters` |
| token 估算除数 | 4 字符/token | `app.processing.chunk.characters-per-token` |
| 单版本最大片数 | 5000 | `app.processing.chunk.max-chunks-per-version` |
| 解析文本上限 | 2,000,000 字符 | `app.processing.parsing.max-text-characters` |

- 边界优先级：空行 > 换行 > 句末标点（`。！？；` 与 `. ! ? ;`，含后随空格的形式）> 空格 > 硬切。
- 只在窗口后半段（`cursor + target/2` 之后）找边界，避免产出过短切片；找不到边界就按 `target` 硬切。
- 边界回退只能在 `[cursor, cursor+target]` 窗口内生效，不能把 `max-characters` 当成绝对位置裁剪——否则开了重叠之后 `end` 会退到 `cursor` 之前（实现中已加防御性检查）。
- `token_count = ceil(字符数 / characters-per-token)`，且 `metadata.tokenCountEstimated=true`，明确它是估算值而不是模型 tokenizer 结果。
- `chunk.content_sha256` 是切片正文 UTF-8 的 SHA-256，用于判断重复处理时内容是否真的变了。

### 确定性切片主键

`chunk.id = UUID.nameUUIDFromBytes(documentVersionId + "#" + chunkIndex)`（RFC 4122 v3/MD5 名字派生），同一 `(版本, 序号)` 永远得到同一 UUID。它同时是 Qdrant 的 point id（ADR-006），配合 `INSERT IGNORE` 与「已 `INDEXED` 的切片跳过 embed」，使任务重放变成覆盖而不是产生副本。

### 错误码

`EMPTY_FILE`、`UNSUPPORTED_MEDIA_TYPE`、`NO_TEXT_LAYER`、`TEXT_TOO_LARGE`、`NOT_UTF8`、`CHUNK_LIMIT_EXCEEDED` 均为不可重试（重放不会变好，直接终态）；`PARSE_FAILED` 可重试（IO/内存类瞬时故障）。

### 配置自检

`ChunkPlanningService.validate()` 在应用启动时校验参数组合（`target ≥ 200`、`0 ≤ overlap ≤ target/2`、`max ≥ target`、`characters-per-token ≥ 1`、`max-chunks ≥ 1`），配错就启动失败，而不是等第一个文档处理失败。

## 备选方案

- 用 Apache Tika 统一处理所有格式：覆盖面更广，但依赖树大、与 POI/PDFBox 版本冲突风险高，且首版只需四种格式。
- 语义/递归字符/向量自适应切片：效果更好但需要额外模型调用与评测集，当前没有标注数据支撑，成本与不确定性都超出首版范围。
- 用真实 tokenizer 统计 token：没有可靠的 Java 中文分词依赖，且 `nomic-embed-text` 的实际窗口远大于 1200 字符，估算值足够用于展示与配额。

## 决策理由

**分析补充：** 首版目标是「可重放、可解释、可覆盖」，不是「切得最聪明」。确定性主键 + 字符级策略让重试、排障和参数复现都成立；参数全部走配置，复核后调优不需要改代码。

## 影响及约束

- 扫描件 PDF 没有文字层 → `NO_TEXT_LAYER` 终态失败，首版不做 OCR。
- DOCX 表格降维成文本行，合并单元格与表格结构语义丢失。
- 改动 `target/overlap` 会让同一版本重跑得到不同切片集合。V1.0 定稿要求**参数变更时必须上传新版本**，不允许在原版本上原地重建，避免旧 point 与新切片混用。
- 纯文本上传必须是 UTF-8，GBK 文件需要前端或上传前转码。

## 相关决策

ADR-005、ADR-006、ADR-009、ADR-016。

## 实施后验证与后续版本

以下事项不阻塞 V1.0，已转为验证或后续优化，不再是需求未决项：

- 验证：用真实中文工业文档抽检 1200/150 的召回与可读性；参数调整走需求变更并上传新版本。
- 已定：参数变更强制新版本，旧 point 由异步清理任务负责；不做同版本原地重建。
- 后续：表格与结构化文档（PDF 双栏、页眉页脚去重）的保留策略。
- 不在 V1 范围：OCR、图片型 PDF、`.doc` 与 `.xlsx`。
- 后续：`token_count` 换成模型侧真实计数，并与配额计算联动。
- 后续：切片内容人工编辑入口与增量重索引规则（当前只提供单片重索引任务）。
