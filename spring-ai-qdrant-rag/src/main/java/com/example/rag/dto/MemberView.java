package com.example.rag.dto;

import java.time.LocalDateTime;
import java.util.UUID;

/** 租户成员视图（OWNER/ADMIN 管理面）。 */
public record MemberView(
        UUID userId,
        String username,
        String email,
        String displayName,
        String userStatus,
        String role,
        String memberStatus,
        LocalDateTime joinedAt) {
}
