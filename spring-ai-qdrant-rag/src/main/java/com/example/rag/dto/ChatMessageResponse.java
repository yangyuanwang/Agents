package com.example.rag.dto;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public record ChatMessageResponse(
        UUID id,
        long sequenceNo,
        String role,
        String content,
        String status,
        String modelName,
        String errorCode,
        LocalDateTime createdAt,
        LocalDateTime completedAt,
        List<CitationResponse> citations
) {
}