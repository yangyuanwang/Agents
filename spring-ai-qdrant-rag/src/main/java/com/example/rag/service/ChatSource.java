package com.example.rag.service;

import java.util.UUID;

/**
 * 本次检索命中的真实切片。excerpt 用于 citation 事件，content 用于送入提示词。
 */
public record ChatSource(
        UUID documentId,
        UUID documentVersionId,
        UUID chunkId,
        double score,
        String title,
        String content,
        String excerpt,
        String locator
) {
}
