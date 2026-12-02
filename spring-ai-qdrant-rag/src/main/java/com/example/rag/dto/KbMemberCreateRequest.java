package com.example.rag.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/** 授予 KB 成员：role ∈ KB_ADMIN/EDITOR/VIEWER；用户须为本租户成员。 */
public record KbMemberCreateRequest(@NotNull UUID userId, @NotBlank String role) {
}
