package com.example.rag.security;

import com.example.rag.persistence.entity.UserEntity;
import com.example.rag.persistence.mapper.UserMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Bearer Token 过滤器：解析 JWT → 每请求核对 user 状态（禁用/删除用户即刻拒绝，ADR-002）→
 * 注入 {@link AuthenticatedUser} Principal。失败时写统一错误 envelope。
 */
public class JwtAuthenticationFilter extends OncePerRequestFilter {
    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtService jwtService;
    private final UserMapper userMapper;
    private final ObjectMapper objectMapper;

    public JwtAuthenticationFilter(JwtService jwtService, UserMapper userMapper, ObjectMapper objectMapper) {
        this.jwtService = jwtService;
        this.userMapper = userMapper;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        java.util.List<String> headers = java.util.Collections.list(request.getHeaders("Authorization"));
        if (headers.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        // 正常请求只有一个 Authorization 头；出现多个（代理拼接/测试环境）时从最后一个往前找
        // 可验证的 Bearer 值（后加入者优先，允许显式头覆盖默认注入）
        for (int i = headers.size() - 1; i >= 0; i--) {
            String header = headers.get(i);
            if (header == null || !header.startsWith(BEARER_PREFIX)) continue;
            try {
                Claims claims = jwtService.parse(header.substring(BEARER_PREFIX.length()));
                UUID userId = UUID.fromString(claims.getSubject());
                String tenantClaim = claims.get(JwtService.CLAIM_TENANT, String.class);
                UUID tenantId = tenantClaim == null ? null : UUID.fromString(tenantClaim);
                UserEntity user = userMapper.selectById(userId);
                boolean active = user != null && user.getDeletedAt() == null && "ACTIVE".equals(user.getStatus());
                if (!active) {
                    writeError(response, HttpStatus.UNAUTHORIZED, "TOKEN_REVOKED", "账号不可用或已被禁用");
                    return;
                }
                AuthenticatedUser principal = new AuthenticatedUser(userId, tenantId);
                java.util.List<SimpleGrantedAuthority> authorities =
                        "SYSTEM_ADMIN".equals(user.getSystemRole())
                                ? java.util.List.of(new SimpleGrantedAuthority("ROLE_SYSTEM_ADMIN"))
                                : java.util.List.of();
                UsernamePasswordAuthenticationToken authentication =
                        new UsernamePasswordAuthenticationToken(principal, null, authorities);
                authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                SecurityContextHolder.getContext().setAuthentication(authentication);
                chain.doFilter(request, response);
                return;
            } catch (JwtException | IllegalArgumentException ignored) {
                // 该头不可用，尝试下一个；全部失败时按未认证拒绝
            }
        }
        writeError(response, HttpStatus.UNAUTHORIZED, "TOKEN_INVALID", "访问令牌无效或已过期");
    }

    private void writeError(HttpServletResponse response, HttpStatus status, String code, String message)
            throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        Map<String, Object> body = Map.of(
                "timestamp", Instant.now().toString(),
                "code", code,
                "message", message,
                "traceId", MDC.get("traceId") == null ? "" : MDC.get("traceId"));
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }
}
