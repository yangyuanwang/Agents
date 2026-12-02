package com.example.rag.controller;

import com.example.rag.common.ApiResponse;
import com.example.rag.dto.KbMemberCreateRequest;
import com.example.rag.dto.KbMemberRoleUpdateRequest;
import com.example.rag.dto.KbMemberView;
import com.example.rag.security.AuthenticatedUser;
import com.example.rag.security.SecurityUtils;
import com.example.rag.service.KnowledgeBaseMemberService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/** KB 成员管理（NEW-KB-1）：GET/POST/PATCH/DELETE /api/knowledge-bases/{id}/members[/{userId}]。 */
@RestController
@RequestMapping("/api/knowledge-bases/{id}/members")
public class KnowledgeBaseMemberController {

    private final KnowledgeBaseMemberService service;

    public KnowledgeBaseMemberController(KnowledgeBaseMemberService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<List<KbMemberView>> list(@PathVariable UUID id) {
        AuthenticatedUser p = SecurityUtils.requireAuthenticated();
        return ApiResponse.ok(service.list(p.userId(), p.tenantId(), id));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<KbMemberView> grant(@PathVariable UUID id,
                                           @Valid @RequestBody KbMemberCreateRequest request) {
        AuthenticatedUser p = SecurityUtils.requireAuthenticated();
        return ApiResponse.ok(service.grant(p.userId(), p.tenantId(), id, request));
    }

    @PatchMapping("/{userId}")
    public ApiResponse<KbMemberView> updateRole(@PathVariable UUID id, @PathVariable UUID userId,
                                                @Valid @RequestBody KbMemberRoleUpdateRequest request) {
        AuthenticatedUser p = SecurityUtils.requireAuthenticated();
        return ApiResponse.ok(service.updateRole(p.userId(), p.tenantId(), id, userId, request));
    }

    @DeleteMapping("/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@PathVariable UUID id, @PathVariable UUID userId) {
        AuthenticatedUser p = SecurityUtils.requireAuthenticated();
        service.revoke(p.userId(), p.tenantId(), id, userId);
    }
}
