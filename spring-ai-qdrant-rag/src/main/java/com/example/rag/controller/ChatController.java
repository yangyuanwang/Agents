package com.example.rag.controller;

import com.example.rag.dto.ChatStreamRequest;
import com.example.rag.service.ChatService;
import com.example.rag.security.AuthenticatedUser;
import com.example.rag.security.SecurityUtils;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * POST /api/chat/stream。
 *
 * <p>校验阶段失败（会话不存在/越权、KB 不可用、参数非法）仍是普通 HTTP 错误体：
 * 400/401/403/404，由 ApiExceptionHandler 统一输出。校验通过后响应为 text/event-stream，
 * 事件名固定 message_start / delta / citation / done / error。
 * tenantId/userId 从 JWT Principal 解析（ADR-002）。</p>
 */
@RestController
@RequestMapping("/api/chat")
public class ChatController {

    private final ChatService service;

    public ChatController(ChatService service) {
        this.service = service;
    }

    @PostMapping("/stream")
    public SseEmitter stream(@Valid @RequestBody ChatStreamRequest request) {
        AuthenticatedUser principal = SecurityUtils.requireAuthenticated();
        return service.startStream(principal.userId(), principal.tenantId(), request);
    }
}
