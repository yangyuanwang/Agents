package com.example.rag.dto;

import java.util.UUID;

/**
 * 已持久化的引用。数据库 citation 表没有 score 列，因此详情接口不返回 score；
 * 生成时的检索分数只出现在 SSE citation 事件里（ADR-008 与现有表结构的差异，见交付说明）。
 */
public record CitationResponse(
        UUID id,
        int rank,
        UUID documentId,
        UUID documentVersionId,
        UUID chunkId,
        String documentTitleSnapshot,
        String excerptSnapshot,
        String sourceLocator
) {
}