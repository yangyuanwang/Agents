package com.example.rag.dto;

import java.util.UUID;

/** POST /api/tenants/{id}/switch：换发包含新 tid claim 的 access token；refresh 令牌不变。 */
public record SwitchTenantResponse(UUID tenantId, String accessToken, int expiresIn) {
}
