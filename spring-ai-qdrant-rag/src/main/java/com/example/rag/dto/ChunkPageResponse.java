package com.example.rag.dto;

import java.util.List;
import java.util.UUID;

/**
 * 切片分页视图，沿用 documents/knowledge-bases 的 {@code {items,total,page,size}} 信封。
 *
 * <p>未显式传 versionId 时后端按「活动版本 → 最新版本」选择，并把实际使用的版本信息回给前端，
 * 前端不必先查一次版本列表。versionStatus 非 COMPLETED 时 errorCode/errorMessage 解释为什么查不到可用切片。</p>
 */
public record ChunkPageResponse(List<ChunkResponse> items, long total, long page, long size,
                               UUID documentId, UUID documentVersionId, Integer versionNo, String versionStatus,
                               String embeddingProfileId, String errorCode, String errorMessage) { }
