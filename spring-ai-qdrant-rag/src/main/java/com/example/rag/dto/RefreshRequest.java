package com.example.rag.dto;

/**
 * NEW-AUTH-2 刷新请求。refreshToken 允许为空：为空时服务端回退读取 Cookie（rag_refresh），
 * 与登录时 HttpOnly Cookie 的下发方式配套；两者都缺失才算缺少令牌。
 */
public record RefreshRequest(String refreshToken) {
}
