package com.example.rag.dto;

import java.util.List;

public record ConversationPageResponse(
        List<ConversationResponse> items,
        long total,
        long page,
        long size
) {
}