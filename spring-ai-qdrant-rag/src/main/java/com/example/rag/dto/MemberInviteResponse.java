package com.example.rag.dto;

import java.time.LocalDateTime;

/** 邀请成功响应：一次性邀请令牌只在响应中出现一次，7 日失效（baseline 域 2）。 */
public record MemberInviteResponse(
        MemberView member,
        String invitationToken,
        LocalDateTime expiresAt) {
}
