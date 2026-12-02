package com.example.rag.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 创建 KB：tenantId/createdBy 从 JWT Principal 解析（ADR-002/003），创建者自动成为 KB_ADMIN（DR-07）。 */
public record KnowledgeBaseCreateRequest(
        @NotBlank @Size(max=160) String name, @Size(max=1000) String description) {}
