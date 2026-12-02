package com.example.rag.controller;

import com.example.rag.common.ApiResponse;
import com.example.rag.dto.AdminTenantCreateRequest;
import com.example.rag.dto.AdminTenantUpdateRequest;
import com.example.rag.dto.TenantAdminPageResponse;
import com.example.rag.dto.TenantAdminView;
import com.example.rag.security.AuthenticatedUser;
import com.example.rag.security.SecurityUtils;
import com.example.rag.service.TenantService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

/** 租户管理（SYSTEM_ADMIN，NEW-TEN-1）。 */
@RestController
@Validated
@RequestMapping("/api/admin/tenants")
public class AdminTenantController {

    private final TenantService service;

    public AdminTenantController(TenantService service) {
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<TenantAdminView> create(@Valid @RequestBody AdminTenantCreateRequest request) {
        return ApiResponse.ok(service.create(currentUserId(), request));
    }

    @GetMapping
    public ApiResponse<TenantAdminPageResponse> list(@RequestParam(defaultValue = "1") @Min(1) long page,
                                                     @RequestParam(defaultValue = "20") @Min(1) @Max(100) long size) {
        return ApiResponse.ok(service.page(currentUserId(), page, size));
    }

    @PatchMapping("/{id}")
    public ApiResponse<TenantAdminView> update(@PathVariable UUID id,
                                               @Valid @RequestBody AdminTenantUpdateRequest request) {
        return ApiResponse.ok(service.update(currentUserId(), id, request));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id) {
        service.delete(currentUserId(), id);
    }

    private UUID currentUserId() {
        AuthenticatedUser principal = SecurityUtils.requireAuthenticated();
        return principal.userId();
    }
}
