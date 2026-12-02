package com.example.rag.dto;

import java.util.UUID;

/**
 * SSE citation 载荷：来自本次真实检索并通过 MySQL 门禁的切片。
 * score 只在这里出现，不落库（citation 表没有 score 列）。
 */
public record ChatCitationEvent(
        UUID messageId,
        int rank,
        UUID documentId,
        UUID documentVersionId,
        UUID chunkId,
        Double score,
        String documentTitleSnapshot,
        String excerptSnapshot,
        String sourceLocator
) {
}