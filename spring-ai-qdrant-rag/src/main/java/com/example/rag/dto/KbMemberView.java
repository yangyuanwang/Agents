package com.example.rag.dto;

import java.time.LocalDateTime;
import java.util.UUID;

/** KB 成员视图（NEW-KB-1）。 */
public record KbMemberView(
        UUID id,
        UUID userId,
        String username,
        String displayName,
        String role,
        String status,
        LocalDateTime createdAt) {
}
