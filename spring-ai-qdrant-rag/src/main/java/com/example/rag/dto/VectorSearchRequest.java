package com.example.rag.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

/** 相似度检索；租户范围由服务端按 JWT Principal 决定，不接受客户端指定。 */
public record VectorSearchRequest(@NotBlank String query, @Min(1) @Max(100) int topK) {}
