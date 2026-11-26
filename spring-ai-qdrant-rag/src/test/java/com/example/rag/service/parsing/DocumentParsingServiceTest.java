package com.example.rag.service.parsing;

import com.example.rag.config.ProcessingProperties;
import com.example.rag.service.processing.ProcessingException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 解析层单元测试（ADR-015）。TXT/MD/PDF/DOCX 四种入口都走真实提取器，
 * PDF 与 DOCX 的用例数据由测试现场生成，不依赖仓库里的二进制样本。
 */
class DocumentParsingServiceTest {

    private static final String PDF = "application/pdf";
    private static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    private DocumentParsingService service(Integer maxTextCharacters) {
        ProcessingProperties properties = new ProcessingProperties();
        if (maxTextCharacters != null) properties.getParsing().setMaxTextCharacters(maxTextCharacters);
        return new DocumentParsingService(properties);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void plainTextIsNormalised() {
        String raw = "﻿第一行尾部有空格   \r\n第二行\u00a0不间断空格\r\r\n\n\n\n\n第四行  ";
        ParsedDocument parsed = service(null).parse("text/plain", raw.getBytes(StandardCharsets.UTF_8));
        assertEquals("第一行尾部有空格\n第二行 不间断空格\n\n第四行", parsed.text(),
                "BOM/CR/行尾空格/连续空行都要归一，NBSP 转普通空格");
        assertEquals(1, parsed.unitCount());
        assertEquals("PLAIN-UTF8", parsed.extractor());
    }

    @Test
    void markdownUsesTheSameReaderAndCollapsesBlankRuns() {
        ParsedDocument parsed = service(null).parse("text/markdown", "标题\n\n\n\n正文一\n\n正文二\n".getBytes(StandardCharsets.UTF_8));
        assertEquals("标题\n\n正文一\n\n正文二", parsed.text());
        assertEquals("PLAIN-UTF8", parsed.extractor());
    }

    @Test
    void docxKeepsParagraphAndTableOrder() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (XWPFDocument document = new XWPFDocument()) {
            document.createParagraph().createRun().setText("设备点检说明");
            XWPFTable table = document.createTable(2, 2);
            table.getRow(0).getCell(0).setText("泵号");
            table.getRow(0).getCell(1).setText("振动值");
            table.getRow(1).getCell(0).setText("P-101");
            table.getRow(1).getCell(1).setText("2.1 mm/s");
            document.createParagraph().createRun().setText("表格之后的段落");
            document.write(out);
        }
        ParsedDocument parsed = service(null).parse(DOCX, out.toByteArray());
        assertEquals("POI-XWPF", parsed.extractor());
        assertEquals(4, parsed.unitCount(), "2 个段落 + 2 个表格行");
        assertEquals(List.of("设备点检说明", "泵号 | 振动值", "P-101 | 2.1 mm/s", "表格之后的段落"),
                List.of(parsed.text().split("\n")));
    }

    @Test
    void pdfTextIsExtracted() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
                stream.beginText();
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                stream.newLineAtOffset(72, 700);
                stream.showText("Compressor maintenance manual");
                stream.endText();
            }
            document.save(out);
        }
        ParsedDocument parsed = service(null).parse(PDF, out.toByteArray());
        assertEquals("PDFBOX-3", parsed.extractor());
        assertEquals(1, parsed.unitCount(), "unitCount 对 PDF 表示页数");
        assertTrue(parsed.text().contains("Compressor maintenance manual"), parsed.text());
    }

    @Test
    void unsupportedAndEmptyInputsFailNonRetryably() {
        assertEquals("EMPTY_FILE", assertThrows(ProcessingException.class,
                () -> service(null).parse("text/plain", new byte[0])).getErrorCode());
        ProcessingException unsupported = assertThrows(ProcessingException.class,
                () -> service(null).parse("image/png", bytes("whatever")));
        assertEquals("UNSUPPORTED_MEDIA_TYPE", unsupported.getErrorCode());
        assertFalse(unsupported.isRetryable());
    }

    @Test
    void whitespaceOnlyInputIsNoTextLayer() {
        ProcessingException e = assertThrows(ProcessingException.class,
                () -> service(null).parse("text/plain", bytes("   \n\n   ")));
        assertEquals("NO_TEXT_LAYER", e.getErrorCode());
        assertFalse(e.isRetryable());
    }

    @Test
    void nonUtf8TextIsRejectedWithoutReplacementCharacters() {
        byte[] gbk = new byte[]{(byte) 0xC4, (byte) 0xE3, (byte) 0xBA, (byte) 0xC3};
        ProcessingException e = assertThrows(ProcessingException.class,
                () -> service(null).parse("text/plain", gbk));
        assertEquals("NOT_UTF8", e.getErrorCode());
        assertFalse(e.isRetryable(), "编码错误重放也不会变好，必须直接失败");
    }

    @Test
    void textOverConfiguredLimitIsRejected() {
        ProcessingException e = assertThrows(ProcessingException.class,
                () -> service(100).parse("text/plain", bytes("字".repeat(101))));
        assertEquals("TEXT_TOO_LARGE", e.getErrorCode());
        assertFalse(e.isRetryable());
        // 上限为 0 表示不限制
        assertEquals(101, service(0).parse("text/plain", bytes("字".repeat(101))).text().length());
    }

    @Test
    void corruptPdfIsRetryableParseFailure() {
        ProcessingException e = assertThrows(ProcessingException.class,
                () -> service(null).parse(PDF, bytes("this is definitely not a pdf")));
        assertEquals("PARSE_FAILED", e.getErrorCode());
    }
}
