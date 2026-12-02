package com.example.rag.dto;

import java.time.LocalDateTime;
import java.util.UUID;

/** 租户管理视图（SYSTEM_ADMIN）。 */
public record TenantAdminView(
        UUID id,
        String name,
        String slug,
        String status,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
