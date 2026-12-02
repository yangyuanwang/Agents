package com.example.rag.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** SYSTEM_ADMIN 创建用户（baseline 域 1/2）。username/email 至少一项；password 缺省时生成一次性初始密码。 */
public record AdminUserCreateRequest(
        @Size(max = 100) String username,
        @Size(max = 254) String email,
        @NotBlank @Size(max = 150) String displayName,
        @Size(min = 12, max = 128) String password) {
}
