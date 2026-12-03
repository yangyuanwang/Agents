package com.example.rag.service.chunking;

import com.example.rag.config.ProcessingProperties;
import com.example.rag.service.processing.ProcessingException;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.Map;

/**
 * 字符级贪心切片（ADR-015）。
 *
 * <p>边界优先级：空行 &gt; 换行 &gt; 句末标点 &gt; 空格 &gt; 硬切。只在窗口后半段寻找边界，避免产生
 * 过短切片；重叠按归一化全文的字符位置计算。切片的 {@code token_count} 是字符数估算值，不是模型
 * tokenizer 结果。</p>
 */
@Service
public class ChunkPlanningService {

    public static final String STRATEGY = "PARAGRAPH_PRIORITY_V1";
    private static final String[] SENTENCE_ENDERS = {"。", "！", "？", "；", ". ", "! ", "? ", "; ", ".", "!", "?"};

    private final ProcessingProperties properties;

    public ChunkPlanningService(ProcessingProperties properties) {
        this.properties = properties;
    }

    /** 配置错了就在启动期报错，而不是等第一个文档处理失败。 */
    @PostConstruct
    void validate() {
        ProcessingProperties.Chunk chunk = properties.getChunk();
        if (chunk.getTargetCharacters() < 200) {
            throw new IllegalStateException("app.processing.chunk.target-characters must be >= 200");
        }
        if (chunk.getOverlapCharacters() < 0 || chunk.getOverlapCharacters() > chunk.getTargetCharacters() / 2) {
            throw new IllegalStateException("app.processing.chunk.overlap-characters must be between 0 and target-characters/2");
        }
        if (chunk.getMaxCharacters() < chunk.getTargetCharacters()) {
            throw new IllegalStateException("app.processing.chunk.max-characters must be >= target-characters");
        }
        if (chunk.getCharactersPerToken() < 1) {
            throw new IllegalStateException("app.processing.chunk.characters-per-token must be >= 1");
        }
        if (chunk.getMaxChunksPerVersion() < 1) {
            throw new IllegalStateException("app.processing.chunk.max-chunks-per-version must be >= 1");
        }
    }

    public List<ChunkDraft> plan(UUID documentVersionId, String text) {
        if (text == null || text.isBlank()) {
            throw ProcessingException.nonRetryable("EMPTY_TEXT", "Parsed text is blank, nothing to chunk");
        }
        ProcessingProperties.Chunk config = properties.getChunk();
        int target = config.getTargetCharacters();
        int overlap = config.getOverlapCharacters();
        int minBoundary = target / 2;
        List<ChunkDraft> chunks = new ArrayList<>();
        int cursor = 0;
        int length = text.length();

        while (cursor < length) {
            int hardEnd = Math.min(cursor + Math.max(target, 1), length);
            int end = hardEnd;
            if (hardEnd < length) {
                int boundary = findBoundary(text, cursor + minBoundary, hardEnd);
                // 边界只在 [cursor, hardEnd] 窗口内生效。max-characters 已由启动校验保证 >= target，
                // 所以这里不能再把边界当成绝对位置裁剪，否则重叠回退会让 end 退到 cursor 之前。
                if (boundary > cursor && boundary <= hardEnd) end = boundary;
            }
            if (end <= cursor) end = hardEnd;
            String body = text.substring(cursor, end).trim();
            if (!body.isEmpty()) {
                if (chunks.size() >= config.getMaxChunksPerVersion()) {
                    throw ProcessingException.nonRetryable("CHUNK_LIMIT_EXCEEDED",
                            "Document version exceeds app.processing.chunk.max-chunks-per-version="
                                    + config.getMaxChunksPerVersion());
                }
                int index = chunks.size();
                int startChar = cursor + countLeadingWhitespace(text.substring(cursor, end));
                int endChar = startChar + body.length();
                chunks.add(new ChunkDraft(deterministicId(documentVersionId, index), index, body,
                        sha256(body), estimatedTokens(body.length(), config.getCharactersPerToken()), startChar, endChar,
                        metadata(config, startChar, endChar, body.length())));
            }
            if (end >= length) break;
            int next = end - overlap;
            cursor = next <= cursor ? end : next;
        }

        if (chunks.isEmpty()) {
            throw ProcessingException.nonRetryable("EMPTY_TEXT", "Chunking produced no non-empty chunk");
        }
        return chunks;
    }

    public Map<String, Object> configurationSnapshot() {
        ProcessingProperties.Chunk config = properties.getChunk();
        return Map.of("strategy", STRATEGY, "targetCharacters", config.getTargetCharacters(),
                "overlapCharacters", config.getOverlapCharacters(), "maxCharacters", config.getMaxCharacters(),
                "charactersPerToken", config.getCharactersPerToken(), "maxChunksPerVersion", config.getMaxChunksPerVersion());
    }

    /**
     * 稳定切片 ID：同一 (版本, 序号) 永远得到同一 UUID。它同时作为 Qdrant point id，
     * 满足 ADR-006，并让重试变成幂等覆盖。
     */
    public static UUID deterministicId(UUID documentVersionId, int chunkIndex) {
        return UUID.nameUUIDFromBytes((documentVersionId + "#" + chunkIndex).getBytes(StandardCharsets.UTF_8));
    }

    private int findBoundary(String text, int from, int toExclusive) {
        if (toExclusive <= from) return -1;
        String region = text.substring(Math.max(0, from), Math.min(toExclusive, text.length()));
        int index = region.lastIndexOf("\n\n");
        if (index >= 0) return from + index + 2;
        index = region.lastIndexOf('\n');
        if (index >= 0) return from + index + 1;
        int best = -1;
        for (String marker : SENTENCE_ENDERS) {
            int found = region.lastIndexOf(marker);
            if (found >= 0) best = Math.max(best, found + marker.length());
        }
        if (best >= 0) return from + best;
        index = region.lastIndexOf(' ');
        return index >= 0 ? from + index + 1 : -1;
    }

    private int countLeadingWhitespace(String slice) {
        int count = 0;
        while (count < slice.length() && Character.isWhitespace(slice.charAt(count))) count++;
        return count;
    }

    /**
     * chunk.metadata 固定字段：策略、切分参数、字符区间与 token 估算口径。
     * 手工拼接而不是引 Jackson，是为了让重试时生成的 JSON 字节级稳定。
     */
    private String metadata(ProcessingProperties.Chunk config, int startChar, int endChar, int characters) {
        return "{\"strategy\":\"" + STRATEGY + "\""
                + ",\"targetCharacters\":" + config.getTargetCharacters()
                + ",\"overlapCharacters\":" + config.getOverlapCharacters()
                + ",\"maxCharacters\":" + config.getMaxCharacters()
                + ",\"startChar\":" + startChar
                + ",\"endChar\":" + endChar
                + ",\"characters\":" + characters
                + ",\"tokenCountEstimated\":true"
                + ",\"charactersPerToken\":" + config.getCharactersPerToken() + "}";
    }

    private int estimatedTokens(int characters, int charactersPerToken) {
        return Math.max(1, (int) Math.ceil(characters / (double) charactersPerToken));
    }

    private byte[] sha256(String content) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
