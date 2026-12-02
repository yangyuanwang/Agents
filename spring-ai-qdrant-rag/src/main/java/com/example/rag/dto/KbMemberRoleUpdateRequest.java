package com.example.rag.dto;

import jakarta.validation.constraints.NotBlank;

/** 调整 KB 成员角色（幂等 PUT 语义，NEW-KB-1）。 */
public record KbMemberRoleUpdateRequest(@NotBlank String role) {
}
