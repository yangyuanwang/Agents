package com.example.rag.dto;

import java.util.UUID;

/** SSE error 载荷：终止本次生成；不会写入 COMPLETED 的助手消息。 */
public record ChatErrorEvent(UUID messageId, String code, String message) {
}