package com.example.rag.dto;

import java.util.List;

/** NEW-AUTH-4：当前登录用户与全部租户成员关系。 */
public record MeResponse(AuthUserView user, List<MembershipView> memberships) {
}
