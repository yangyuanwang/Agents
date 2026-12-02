package com.example.rag.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

/** NEW-TEN-2 邀请成员：角色仅 ADMIN/MEMBER；被邀请邮箱必须已存在用户（V1 无邮件服务）。 */
public record MemberInviteRequest(
        @NotBlank @Email String email,
        @NotBlank String role) {
}
