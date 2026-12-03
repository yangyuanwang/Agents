package com.example.rag.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 会话改名。tenantId/userId 从 JWT Principal 解析（ADR-002），不接受客户端输入。
 * 标题长度 1..255，与设计文档 chat-lifecycle-and-sse.md 第 4 节一致（FR-CHAT-02）。
 */
public record ConversationRenameRequest(
        @NotBlank
        @Size(max = 255)
        String title
) {
}
