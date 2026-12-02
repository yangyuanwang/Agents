package com.example.rag.security;

import java.util.UUID;

/**
 * 可信 Principal：经 JWT 验证后的用户与当前活动租户。
 * 租户/KB 级授权不在此处判定（角色在数据库里，由 AccessControlService 每请求实时校验）。
 */
public record AuthenticatedUser(UUID userId, UUID tenantId) {
    public AuthenticatedUser withTenant(UUID newTenantId) {
        return new AuthenticatedUser(userId, newTenantId);
    }
}
