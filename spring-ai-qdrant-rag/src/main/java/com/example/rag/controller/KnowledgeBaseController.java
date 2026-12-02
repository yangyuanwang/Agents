package com.example.rag.controller;

import com.example.rag.dto.*;
import com.example.rag.service.KnowledgeBaseService;
import com.example.rag.security.AuthenticatedUser;
import com.example.rag.security.SecurityUtils;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

/** 知识库接口。tenantId/createdBy 从 JWT Principal 解析（ADR-002/003）。 */
@RestController @Validated @RequestMapping("/api/knowledge-bases")
public class KnowledgeBaseController {
    private final KnowledgeBaseService service;
    public KnowledgeBaseController(KnowledgeBaseService service){this.service=service;}
    @PostMapping @ResponseStatus(HttpStatus.CREATED)
    public KnowledgeBaseResponse create(@Valid @RequestBody KnowledgeBaseCreateRequest req){
        AuthenticatedUser principal = SecurityUtils.requireAuthenticated();
        return service.create(principal.userId(), principal.tenantId(), req);
    }
    @GetMapping
    public KnowledgeBasePageResponse list(@RequestParam(defaultValue="1") @Min(1) long page,@RequestParam(defaultValue="20") @Min(1) @Max(100) long size){
        AuthenticatedUser principal = SecurityUtils.requireAuthenticated();
        return service.list(principal.userId(), principal.tenantId(), page, size);
    }
    @GetMapping("/{id}")
    public KnowledgeBaseResponse get(@PathVariable UUID id){
        AuthenticatedUser principal = SecurityUtils.requireAuthenticated();
        return service.get(principal.userId(), principal.tenantId(), id);
    }
    @PutMapping("/{id}")
    public KnowledgeBaseResponse update(@PathVariable UUID id,@Valid @RequestBody KnowledgeBaseUpdateRequest req){
        AuthenticatedUser principal = SecurityUtils.requireAuthenticated();
        return service.update(principal.userId(), principal.tenantId(), id, req);
    }
    @DeleteMapping("/{id}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id){
        AuthenticatedUser principal = SecurityUtils.requireAuthenticated();
        service.delete(principal.userId(), principal.tenantId(), id);
    }
}
