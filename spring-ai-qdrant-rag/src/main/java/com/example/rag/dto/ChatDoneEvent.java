package com.example.rag.dto;

import java.util.UUID;

/** SSE done 载荷：消息及引用已完整落库。 */
public record ChatDoneEvent(UUID messageId, String status) {
}