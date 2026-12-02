package com.example.rag.controller;

import com.example.rag.common.ApiResponse;
import com.example.rag.dto.*;
import com.example.rag.service.AdminUserService;
import com.example.rag.security.AuthenticatedUser;
import com.example.rag.security.SecurityUtils;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

/**
 * 全局用户管理（SYSTEM_ADMIN，baseline 域 2 / NEW-AUTH 之外的管理面）。
 */
@RestController
@Validated
@RequestMapping("/api/admin/users")
public class AdminUserController {

    private final AdminUserService service;

    public AdminUserController(AdminUserService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<UserPageResponse> list(@RequestParam(defaultValue = "1") @Min(1) long page,
                                              @RequestParam(defaultValue = "20") @Min(1) @Max(100) long size) {
        return ApiResponse.ok(service.page(currentUserId(), page, size));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<CreatedUser> create(@Valid @RequestBody AdminUserCreateRequest request) {
        StringBuilder oneTimePassword = new StringBuilder();
        AdminUserView view = service.create(currentUserId(), request, oneTimePassword);
        // 一次性初始密码只在此响应出现一次；data 为 {user, oneTimePassword}
        return new ApiResponse<>(ApiResponse.CODE_OK, "ok",
                new CreatedUser(view, oneTimePassword.toString()),
                com.example.rag.common.TraceIdFilter.currentTraceId());
    }

    @PatchMapping("/{id}")
    public ApiResponse<AdminUserView> update(@PathVariable java.util.UUID id,
                                             @Valid @RequestBody AdminUserUpdateRequest request) {
        return ApiResponse.ok(service.update(currentUserId(), id, request));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable java.util.UUID id) {
        service.delete(currentUserId(), id);
    }

    @PostMapping("/{id}/reset-password")
    public ApiResponse<OneTimePasswordResponse> resetPassword(@PathVariable java.util.UUID id) {
        return ApiResponse.ok(service.resetPassword(currentUserId(), id));
    }

    private java.util.UUID currentUserId() {
        AuthenticatedUser principal = SecurityUtils.requireAuthenticated();
        return principal.userId();
    }

    /** 创建用户响应：用户视图 + 一次性初始密码（仅本次返回）。 */
    public record CreatedUser(AdminUserView user, String oneTimePassword) {
    }
}
