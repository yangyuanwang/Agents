package com.example.rag.service;

/**
 * 可进入多轮上下文的历史消息；只包含当前会话本人且状态为 COMPLETED 的 USER/ASSISTANT 消息。
 */
public record ChatContextMessage(String role, String content) {
}
