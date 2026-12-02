package com.example.rag.dto;

/**
 * NEW-AUTH-1/2 的令牌响应。accessToken/refreshToken 同时以 body 与 HttpOnly Cookie 下发：
 * body 供前端内存保存（不落 localStorage），Cookie 用于页面刷新后静默恢复登录态。
 */
public record AuthResponse(
        String accessToken,
        int expiresIn,
        String refreshToken,
        AuthUserView user) {
}
