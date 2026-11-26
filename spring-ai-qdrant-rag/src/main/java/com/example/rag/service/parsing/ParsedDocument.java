package com.example.rag.service.parsing;

/**
 * 解析结果。
 *
 * @param text      归一化后的纯文本（换行统一为 \n，连续空行折叠）
 * @param unitCount PDF 为页数，DOCX 为段落+表格行数，纯文本为 1；仅用于 metadata 与排障
 * @param extractor 实际使用的提取器标识，写入 document_version.processing_config 便于复现
 */
public record ParsedDocument(String text, int unitCount, String extractor) {
}
