package com.example.rag.dto;

import jakarta.validation.constraints.NotBlank;

/** NEW-AUTH-1 登录请求。identifier 为规范化后的邮箱或用户名（trim + 大小写不敏感，DR-01）。 */
public record LoginRequest(
        @NotBlank String identifier,
        @NotBlank String password) {
}
