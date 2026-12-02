package com.example.rag.dto;

import jakarta.validation.constraints.Size;

/** SYSTEM_ADMIN 修改用户：展示名与启停状态（删除走 DELETE）。 */
public record AdminUserUpdateRequest(
        @Size(max = 150) String displayName,
        String status) {
}
