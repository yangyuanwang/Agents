package com.example.rag.dto;

import jakarta.validation.constraints.NotBlank;

/** 手工向量写入；tenantId 从 JWT Principal 解析，仅租户 OWNER/ADMIN 可调用。 */
public record VectorAddRequest(@NotBlank String id, @NotBlank String content, @NotBlank String category) {}
