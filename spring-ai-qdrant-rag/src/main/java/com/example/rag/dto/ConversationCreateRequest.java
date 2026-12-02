package com.example.rag.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/**
 * 创建会话。tenantId/userId 从 JWT Principal 解析（ADR-002），不再接受客户端输入。
 */
public record ConversationCreateRequest(
        @NotNull UUID knowledgeBaseId,
        @Size(max = 255) String title
) {
}
