package com.example.rag.dto;

import java.util.UUID;

/** SSE message_start 载荷：一条助手消息开始生成。 */
public record ChatMessageStartEvent(UUID messageId, UUID conversationId, String role) {
}