package com.example.rag.dto;

import java.util.UUID;

/** 登录/刷新/me 返回的用户视图；不回传任何凭据或哈希。 */
public record AuthUserView(
        UUID id,
        String username,
        String email,
        String displayName,
        boolean forcePasswordChange,
        boolean systemAdmin) {
}
