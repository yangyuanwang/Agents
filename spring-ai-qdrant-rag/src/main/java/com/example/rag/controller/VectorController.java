package com.example.rag.controller;

import com.example.rag.dto.*;
import com.example.rag.service.AccessControlService;
import com.example.rag.service.VectorService;
import com.example.rag.security.AuthenticatedUser;
import com.example.rag.security.SecurityUtils;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import java.util.List;

/**
 * 向量接口。租户范围由 JWT Principal 决定（ADR-002/003）：
 * add 写 Qdrant payload，仅租户 OWNER/ADMIN；search 需 ACTIVE 租户成员。
 */
@RestController
@RequestMapping("/api/vector")
public class VectorController {
    private final VectorService service;
    private final AccessControlService access;
    public VectorController(VectorService service, AccessControlService access) {
        this.service = service; this.access = access;
    }
    @PostMapping("/add") @ResponseStatus(HttpStatus.CREATED)
    public AddResponse add(@Valid @RequestBody VectorAddRequest request) {
        AuthenticatedUser p = SecurityUtils.requireAuthenticated();
        access.requireTenantRole(p.userId(), p.tenantId(), AccessControlService.ROLE_ADMIN);
        service.add(request, p.tenantId());
        return new AddResponse(request.id(), "stored");
    }
    @PostMapping("/search")
    public List<VectorSearchResult> search(@Valid @RequestBody VectorSearchRequest request) {
        AuthenticatedUser p = SecurityUtils.requireAuthenticated();
        access.requireKnowledgeBaseAccess(p.userId(), p.tenantId(), request.knowledgeBaseId(), AccessControlService.KB_VIEWER);
        return service.search(request, p.tenantId());
    }
    public record AddResponse(String id, String status) {}
}
