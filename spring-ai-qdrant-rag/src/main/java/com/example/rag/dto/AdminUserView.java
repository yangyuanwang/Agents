package com.example.rag.dto;

import java.time.LocalDateTime;
import java.util.UUID;

/** 用户管理视图；不含任何凭据。 */
public record AdminUserView(
        UUID id,
        String username,
        String email,
        String displayName,
        String status,
        boolean forcePasswordChange,
        boolean systemAdmin,
        LocalDateTime createdAt) {
}
