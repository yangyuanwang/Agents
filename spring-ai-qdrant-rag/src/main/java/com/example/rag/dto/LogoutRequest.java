package com.example.rag.dto;

/**
 * NEW-AUTH-3 注销请求：撤销该 refresh 令牌所在的设备族。
 * refreshToken 允许为空：为空时服务端回退读取 Cookie（rag_refresh），否则仅清 Cookie。
 */
public record LogoutRequest(String refreshToken) {
}
