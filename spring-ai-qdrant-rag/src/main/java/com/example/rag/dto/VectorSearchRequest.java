package com.example.rag.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

/** 相似度检索；租户范围由服务端按 JWT Principal 决定，不接受客户端指定。 */
public record VectorSearchRequest(@NotNull UUID knowledgeBaseId, @NotBlank String query, @Min(1) @Max(100) int topK) {}
