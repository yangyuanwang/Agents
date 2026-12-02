package com.example.rag.controller;

import com.example.rag.common.ApiResponse;
import com.example.rag.dto.*;
import com.example.rag.security.AuthenticatedUser;
import com.example.rag.security.SecurityUtils;
import com.example.rag.service.TenantService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/**
 * 租户与成员接口（TEN-01 / NEW-TEN-2、3）。
 * GET /api/tenants           当前用户的成员租户列表
 * POST /api/tenants/{id}/switch 换发活动租户 access token
 * GET/POST /api/tenants/{id}/members、PATCH/DELETE .../members/{userId}（OWNER/ADMIN）
 * POST /api/tenants/{id}/invitations/{token}/accept（被邀请人）
 * POST /api/tenants/{id}/owner-transfer（仅 OWNER）
 */
@RestController
@RequestMapping("/api/tenants")
public class TenantController {

    private final TenantService service;

    public TenantController(TenantService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<List<MembershipView>> myTenants() {
        return ApiResponse.ok(service.myTenants(currentUserId()));
    }

    @PostMapping("/{id}/switch")
    public ApiResponse<SwitchTenantResponse> switchTenant(@PathVariable UUID id) {
        return ApiResponse.ok(service.switchTenant(currentUserId(), id));
    }

    @GetMapping("/{id}/members")
    public ApiResponse<List<MemberView>> members(@PathVariable UUID id) {
        return ApiResponse.ok(service.listMembers(currentUserId(), id));
    }

    @PostMapping("/{id}/members")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<MemberInviteResponse> invite(@PathVariable UUID id,
                                                    @Valid @RequestBody MemberInviteRequest request) {
        return ApiResponse.ok(service.invite(currentUserId(), id, request));
    }

    @PatchMapping("/{id}/members/{userId}")
    public ApiResponse<MemberView> updateRole(@PathVariable UUID id, @PathVariable UUID userId,
                                              @Valid @RequestBody MemberRoleUpdateRequest request) {
        return ApiResponse.ok(service.updateRole(currentUserId(), id, userId, request));
    }

    @DeleteMapping("/{id}/members/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeMember(@PathVariable UUID id, @PathVariable UUID userId) {
        service.removeMember(currentUserId(), id, userId);
    }

    @PostMapping("/{id}/invitations/{token}/accept")
    public ApiResponse<MemberView> acceptInvitation(@PathVariable UUID id, @PathVariable String token) {
        return ApiResponse.ok(service.acceptInvitation(currentUserId(), id, token));
    }

    @PostMapping("/{id}/owner-transfer")
    public ApiResponse<Boolean> transferOwnership(@PathVariable UUID id,
                                                  @Valid @RequestBody OwnerTransferRequest request) {
        service.transferOwnership(currentUserId(), id, request.newOwnerUserId());
        return ApiResponse.ok(true);
    }

    private UUID currentUserId() {
        AuthenticatedUser principal = SecurityUtils.requireAuthenticated();
        return principal.userId();
    }
}
