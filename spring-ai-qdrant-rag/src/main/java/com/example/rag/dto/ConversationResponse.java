package com.example.rag.dto;

import java.time.LocalDateTime;
import java.util.UUID;

public record ConversationResponse(
        UUID id,
        UUID tenantId,
        UUID userId,
        UUID knowledgeBaseId,
        String title,
        String status,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
}