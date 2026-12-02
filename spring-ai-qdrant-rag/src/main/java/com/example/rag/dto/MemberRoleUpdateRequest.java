package com.example.rag.dto;

import jakarta.validation.constraints.NotBlank;

/** 成员角色调整：仅 ADMIN/MEMBER（OWNER 变更走 owner-transfer）。 */
public record MemberRoleUpdateRequest(@NotBlank String role) {
}
