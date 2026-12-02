package com.example.rag.security;

import com.example.rag.common.BusinessException;
import com.example.rag.common.ErrorCode;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * 从 SecurityContext 取可信 Principal 的统一入口。所有业务 Controller/Service 由此获取身份，
 * 不得再从请求参数读取 tenantId/userId。
 */
public final class SecurityUtils {
    private SecurityUtils() {}

    public static AuthenticatedUser requireAuthenticated() {
        AuthenticatedUser user = currentOrNull();
        if (user == null) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED, "Authentication is required");
        }
        return user;
    }

    public static AuthenticatedUser currentOrNull() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof AuthenticatedUser user) {
            return user;
        }
        return null;
    }
}
