package com.example.rag.dto;

import java.util.UUID;

/** 当前用户在某个租户的成员关系视图（NEW-AUTH-4 me）。 */
public record MembershipView(
        UUID tenantId,
        String tenantName,
        String tenantSlug,
        String role,
        String status) {
}
