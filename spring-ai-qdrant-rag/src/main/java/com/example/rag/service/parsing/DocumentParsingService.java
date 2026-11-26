package com.example.rag.service.parsing;

import com.example.rag.config.ProcessingProperties;
import com.example.rag.service.processing.ProcessingException;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * 把 file_object 的原始字节转成纯文本（ADR-005 支持的四种格式，ADR-015 的提取器选择）。
 *
 * <p>PDF 用 PDFBox 3，DOCX 用 POI XWPF 的 body 遍历（保证段落与表格的文档顺序），TXT/MD 直接按
 * UTF-8 读取。这里不接收文件路径，调用方负责把 storageKey 解析成字节，避免解析层依赖存储实现。</p>
 */
@Service
public class DocumentParsingService {

    private static final Logger log = LoggerFactory.getLogger(DocumentParsingService.class);
    private static final String PDF = "application/pdf";
    private static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private static final Pattern MULTI_BLANK_LINES = Pattern.compile("\n{3,}");
    private static final Pattern TRAILING_SPACES = Pattern.compile("[ \t]+\n");

    private final ProcessingProperties properties;

    public DocumentParsingService(ProcessingProperties properties) {
        this.properties = properties;
    }

    public ParsedDocument parse(String mediaType, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw ProcessingException.nonRetryable("EMPTY_FILE", "Stored file object has no bytes");
        }
        String type = mediaType == null ? "" : mediaType;
        ParsedDocument parsed = switch (type) {
            case PDF -> fromPdf(bytes);
            case DOCX -> fromDocx(bytes);
            case "text/markdown", "text/plain" -> fromPlainText(type, bytes);
            default -> throw ProcessingException.nonRetryable("UNSUPPORTED_MEDIA_TYPE",
                    "Media type is not parseable: " + type);
        };
        String text = normalize(parsed.text());
        if (text.isBlank()) {
            throw ProcessingException.nonRetryable("NO_TEXT_LAYER",
                    "Parsed document contains no extractable text: " + type);
        }
        int limit = properties.getParsing().getMaxTextCharacters();
        if (limit > 0 && text.length() > limit) {
            throw ProcessingException.nonRetryable("TEXT_TOO_LARGE",
                    "Parsed text length " + text.length() + " exceeds app.processing.parsing.max-text-characters=" + limit);
        }
        log.debug("解析完成 mediaType={} rawBytes={} textChars={} units={} extractor={}",
                type, bytes.length, text.length(), parsed.unitCount(), parsed.extractor());
        return new ParsedDocument(text, parsed.unitCount(), parsed.extractor());
    }

    private ParsedDocument fromPdf(byte[] bytes) {
        try (PDDocument document = Loader.loadPDF(bytes)) {
            PDFTextStripper stripper = new PDFTextStripper();
            // 按坐标排序，避免部分导出工具把文本块顺序打乱导致切片内容不连贯。
            stripper.setSortByPosition(true);
            return new ParsedDocument(stripper.getText(document), document.getNumberOfPages(), "PDFBOX-3");
        } catch (IOException | RuntimeException e) {
            throw new ProcessingException("PARSE_FAILED", "PDF parsing failed: " + e.getClass().getSimpleName(), e);
        }
    }

    private ParsedDocument fromDocx(byte[] bytes) {
        try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            StringBuilder text = new StringBuilder();
            int units = 0;
            for (IBodyElement element : document.getBodyElements()) {
                if (element instanceof XWPFParagraph paragraph) {
                    appendLine(text, paragraph.getText());
                    units++;
                } else if (element instanceof XWPFTable table) {
                    for (XWPFTableRow row : table.getRows()) {
                        StringBuilder line = new StringBuilder();
                        for (XWPFTableCell cell : row.getTableCells()) {
                            if (line.length() > 0) line.append(" | ");
                            line.append(nullToEmpty(cell.getText()).trim());
                        }
                        appendLine(text, line.toString());
                        units++;
                    }
                }
            }
            return new ParsedDocument(text.toString(), units, "POI-XWPF");
        } catch (IOException | RuntimeException e) {
            throw new ProcessingException("PARSE_FAILED", "DOCX parsing failed: " + e.getClass().getSimpleName(), e);
        }
    }

    private ParsedDocument fromPlainText(String mediaType, byte[] bytes) {
        // UTF-8 严格解码：工业文档里出现非法字节时宁可失败，也不要静默替换成乱码入库。
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(stripBom(bytes))).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            throw new ProcessingException("NOT_UTF8",
                    "Text document is not valid UTF-8 (media type " + mediaType + ")", false, e);
        }
        return new ParsedDocument(text, 1, "PLAIN-UTF8");
    }

    private byte[] stripBom(byte[] bytes) {
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
            byte[] out = new byte[bytes.length - 3];
            System.arraycopy(bytes, 3, out, 0, out.length);
            return out;
        }
        return bytes;
    }

    private void appendLine(StringBuilder sb, String value) {
        if (value == null) return;
        String trimmed = value.trim();
        if (trimmed.isEmpty()) return;
        if (sb.length() > 0) sb.append('\n');
        sb.append(trimmed);
    }

    /**
     * 归一化：统一换行、丢弃控制字符、行尾空白与连续空行。切片边界依赖这里的结果，
     * 因此必须与 chunk.content 持久化保持一致（重试时才能得到相同的切片）。
     */
    private String normalize(String raw) {
        if (raw == null) return "";
        String text = raw.replace("\r\n", "\n").replace('\r', '\n').replace('\f', '\n')
                .replace('\u00a0', ' ').replace('\u2028', '\n').replace('\u2029', '\n');
        StringBuilder out = new StringBuilder(text.length());
        for (String line : text.split("\n", -1)) {
            String cleaned = line.replaceAll("\\s+$", "");
            if (out.length() > 0) out.append('\n');
            out.append(cleaned);
        }
        String collapsed = MULTI_BLANK_LINES.matcher(TRAILING_SPACES.matcher(out).replaceAll("\n")).replaceAll("\n\n");
        return collapsed.trim();
    }

    private String nullToEmpty(String value) { return value == null ? "" : value; }
}
