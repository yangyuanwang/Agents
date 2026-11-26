package com.example.rag.service.chunking;

import java.util.UUID;

/**
 * 待持久化的切片。
 *
 * <p>{@code id} 由 {@code (documentVersionId, chunkIndex)} 派生，因此同一版本重复处理得到同一批主键，
 * Worker 重试不需要先删后插（ADR-009 的 at-least-once 前提）。</p>
 *
 * @param startChar       切片在归一化全文中的起始下标（含）
 * @param endChar         结束下标（不含）
 * @param metadata        写入 chunk.metadata 的 JSON（策略、目标长度、重叠、字符区间、token 估算口径）
 */
public record ChunkDraft(UUID id, int chunkIndex, String content, byte[] contentSha256,
                         int estimatedTokens, int startChar, int endChar, String metadata) {
}
