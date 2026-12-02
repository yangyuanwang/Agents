package com.example.rag.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/**
 * POST /api/chat/stream 请求。tenantId/userId 从 JWT Principal 解析（ADR-002），
 * 服务端校验会话绑定关系与 TenantMember/KB 授权。topK 省略时使用实现默认值。
 */
public record ChatStreamRequest(
        @NotNull UUID conversationId,
        @NotBlank @Size(max = 8000) String message,
        @Min(1) @Max(100) Integer topK
) {
}
