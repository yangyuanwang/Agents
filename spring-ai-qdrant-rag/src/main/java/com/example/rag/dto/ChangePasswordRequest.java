package com.example.rag.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** NEW-AUTH-5 改密请求。密码策略（≥12 字符含三类）由服务端校验并返回 422 WEAK_PASSWORD，
 * 这里只做通用的存在性/长度护栏，不与业务错误码竞争。 */
public record ChangePasswordRequest(
        @NotBlank String currentPassword,
        @NotBlank @Size(max = 128) String newPassword) {
}
