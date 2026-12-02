package com.example.rag.dto;

import java.util.UUID;

/** SSE delta 载荷：模型增量文本。 */
public record ChatDeltaEvent(UUID messageId, String delta) {
}