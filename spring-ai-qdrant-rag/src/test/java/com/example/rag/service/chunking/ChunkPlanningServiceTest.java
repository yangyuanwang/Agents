package com.example.rag.service.chunking;

import com.example.rag.config.ProcessingProperties;
import com.example.rag.service.processing.ProcessingException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 切片规划器的纯单元测试（不需要数据库/向量库）。
 * 覆盖 ADR-015 里承诺的行为：确定性主键、边界优先级、重叠、上限拦截、配置自检。
 */
class ChunkPlanningServiceTest {

    private final UUID versionId = UUID.randomUUID();

    private ChunkPlanningService service(int target, int overlap, int max, int charsPerToken, int maxChunks) {
        ProcessingProperties properties = new ProcessingProperties();
        ProcessingProperties.Chunk chunk = properties.getChunk();
        chunk.setTargetCharacters(target);
        chunk.setOverlapCharacters(overlap);
        chunk.setMaxCharacters(max);
        chunk.setCharactersPerToken(charsPerToken);
        chunk.setMaxChunksPerVersion(maxChunks);
        return new ChunkPlanningService(properties);
    }

    private static String paragraph(int index, int characters) {
        StringBuilder sb = new StringBuilder("段落" + index + " ");
        while (sb.length() < characters) sb.append('字');
        return sb.substring(0, characters);
    }

    @Test
    void deterministicIdIsStablePerVersionAndIndex() {
        UUID a = ChunkPlanningService.deterministicId(versionId, 0);
        assertEquals(a, ChunkPlanningService.deterministicId(versionId, 0));
        assertNotEquals(a, ChunkPlanningService.deterministicId(versionId, 1));
        assertNotEquals(a, ChunkPlanningService.deterministicId(UUID.randomUUID(), 0));
    }

    @Test
    void splitParagraphsRespectOrderCoverageAndIds() {
        String text = paragraph(1, 900) + "\n\n" + paragraph(2, 900) + "\n\n" + paragraph(3, 400);
        List<ChunkDraft> chunks = service(1000, 100, 1200, 4, 100).plan(versionId, text);

        assertFalse(chunks.isEmpty());
        Set<UUID> ids = new HashSet<>();
        for (int i = 0; i < chunks.size(); i++) {
            ChunkDraft draft = chunks.get(i);
            assertEquals(i, draft.chunkIndex());
            assertEquals(ChunkPlanningService.deterministicId(versionId, i), draft.id(), "主键必须由 (版本, 序号) 派生");
            assertTrue(ids.add(draft.id()), "切片主键不得重复");
            assertFalse(draft.content().isBlank());
            assertTrue(draft.content().length() <= 1200, "切片不得超过 max-characters");
            assertArrayEquals(sha256(draft.content()), draft.contentSha256());
            assertEquals(text.substring(draft.startChar(), draft.endChar()), draft.content(), "字符区间必须能还原切片正文");
            assertTrue(draft.metadata().contains("\"strategy\":\"" + ChunkPlanningService.STRATEGY + "\""));
            assertTrue(draft.metadata().contains("\"startChar\":" + draft.startChar()));
            assertTrue(draft.metadata().contains("\"tokenCountEstimated\":true"));
        }
        // 覆盖性：后一切片的起点不得晚于前一切片的终点（有重叠时更早）
        for (int i = 1; i < chunks.size(); i++) {
            assertTrue(chunks.get(i).startChar() <= chunks.get(i - 1).endChar(), "切片之间不允许出现内容空洞");
            assertTrue(chunks.get(i).startChar() < chunks.get(i - 1).endChar(), "overlap>0 时相邻切片必须重叠");
        }
        assertEquals(0, chunks.get(0).startChar());
        assertEquals(text.length(), chunks.get(chunks.size() - 1).endChar());
    }

    @Test
    void zeroOverlapLeavesOnlyBoundaryCharactersBetweenChunks() {
        String text = paragraph(1, 700) + "\n\n" + paragraph(2, 700);
        List<ChunkDraft> chunks = service(1000, 0, 1000, 4, 100).plan(versionId, text);
        assertEquals(2, chunks.size());
        for (int i = 1; i < chunks.size(); i++) {
            String gap = text.substring(chunks.get(i - 1).endChar(), chunks.get(i).startChar());
            assertTrue(gap.isBlank(), "overlap=0 时两段之间不应遗留正文：" + gap);
        }
    }

    @Test
    void tokenEstimateUsesCharactersPerTokenAndNeverZero() {
        String text = paragraph(1, 300);
        List<ChunkDraft> chunks = service(1000, 0, 1000, 4, 100).plan(versionId, text);
        assertEquals((int) Math.ceil(text.length() / 4.0), chunks.get(0).estimatedTokens());
        assertEquals(1, service(1000, 0, 1000, 4, 100).plan(versionId, "短").get(0).estimatedTokens());
    }

    @Test
    void textWithoutAnyBoundaryIsHardCut() {
        String text = "无边界".repeat(500);
        List<ChunkDraft> chunks = service(1000, 0, 1000, 4, 100).plan(versionId, text);
        assertTrue(chunks.size() > 1);
        assertEquals(1000, chunks.get(0).content().length());
        assertEquals(text.length(), chunks.stream().mapToInt(c -> c.content().length()).sum());
    }

    @Test
    void blankTextAndChunkLimitFailNonRetryably() {
        ProcessingException blank = assertThrows(ProcessingException.class,
                () -> service(1000, 100, 2000, 4, 100).plan(versionId, "   \n\n  "));
        assertEquals("EMPTY_TEXT", blank.getErrorCode());
        assertFalse(blank.isRetryable());

        String big = paragraph(1, 500) + "\n\n" + paragraph(2, 500) + "\n\n" + paragraph(3, 500);
        ProcessingException limit = assertThrows(ProcessingException.class,
                () -> service(1000, 0, 1000, 4, 2).plan(versionId, big));
        assertEquals("CHUNK_LIMIT_EXCEEDED", limit.getErrorCode());
        assertFalse(limit.isRetryable());
    }

    @Test
    void validateRejectsInconsistentChunkSettings() {
        assertThrows(IllegalStateException.class, () -> service(100, 0, 200, 4, 10).validate());
        assertThrows(IllegalStateException.class, () -> service(1000, 900, 2000, 4, 10).validate());
        assertThrows(IllegalStateException.class, () -> service(1000, 0, 500, 4, 10).validate());
        assertThrows(IllegalStateException.class, () -> service(1000, 0, 2000, 0, 10).validate());
        assertThrows(IllegalStateException.class, () -> service(1000, 0, 2000, 4, 0).validate());
        assertDoesNotThrow(() -> service(1200, 150, 4000, 4, 5000).validate());
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
