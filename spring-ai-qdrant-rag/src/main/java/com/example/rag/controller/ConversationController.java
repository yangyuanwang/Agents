package com.example.rag.controller;

import com.example.rag.dto.ConversationCreateRequest;
import com.example.rag.dto.ConversationDetailResponse;
import com.example.rag.dto.ConversationPageResponse;
import com.example.rag.dto.ConversationResponse;
import com.example.rag.service.ConversationService;
import com.example.rag.security.AuthenticatedUser;
import com.example.rag.security.SecurityUtils;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

/**
 * 会话接口。tenantId/userId 从 JWT Principal 解析（ADR-002），不再接受请求参数。
 */
@RestController
@Validated
@RequestMapping("/api/conversations")
public class ConversationController {

    private final ConversationService service;

    public ConversationController(ConversationService service) {
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ConversationResponse create(@Valid @RequestBody ConversationCreateRequest request) {
        AuthenticatedUser principal = SecurityUtils.requireAuthenticated();
        return service.create(principal.userId(), principal.tenantId(), request);
    }

    @GetMapping
    public ConversationPageResponse list(@RequestParam(defaultValue = "1") @Min(1) long page,
                                         @RequestParam(defaultValue = "20") @Min(1) @Max(100) long size) {
        AuthenticatedUser principal = SecurityUtils.requireAuthenticated();
        return service.list(principal.userId(), principal.tenantId(), page, size);
    }

    @GetMapping("/{id}")
    public ConversationDetailResponse detail(@PathVariable java.util.UUID id) {
        AuthenticatedUser principal = SecurityUtils.requireAuthenticated();
        return service.detail(id, principal.userId(), principal.tenantId());
    }
}
