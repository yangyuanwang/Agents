package com.example.rag.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/** SYSTEM_ADMIN 创建租户（NEW-TEN-1）。ownerUserId 必填：指定首个 OWNER，避免创建后无主的租户（ADR-017）。 */
public record AdminTenantCreateRequest(
        @NotBlank @Size(max = 160) String name,
        @NotBlank @Size(max = 100) @Pattern(regexp = "^[a-z0-9][a-z0-9-]{0,99}$", message = "slug 仅允许小写字母/数字/连字符") String slug,
        @NotNull(message = "必须指定首个 OWNER") UUID ownerUserId) {
}
