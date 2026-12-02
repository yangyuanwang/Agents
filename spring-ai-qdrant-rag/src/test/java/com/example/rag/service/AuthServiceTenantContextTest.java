package com.example.rag.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.example.rag.common.BusinessException;
import com.example.rag.common.ErrorCode;
import com.example.rag.config.SecurityProperties;
import com.example.rag.dto.LoginRequest;
import com.example.rag.dto.RefreshRequest;
import com.example.rag.persistence.entity.AuthRefreshTokenEntity;
import com.example.rag.persistence.entity.TenantEntity;
import com.example.rag.persistence.entity.TenantMemberEntity;
import com.example.rag.persistence.entity.UserEntity;
import com.example.rag.persistence.mapper.AuthRefreshTokenMapper;
import com.example.rag.persistence.mapper.TenantMapper;
import com.example.rag.persistence.mapper.TenantMemberMapper;
import com.example.rag.persistence.mapper.UserMapper;
import com.example.rag.security.JwtService;
import com.example.rag.security.LoginRateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuthServiceTenantContextTest {

    private final UserMapper users = mock(UserMapper.class);
    private final TenantMapper tenants = mock(TenantMapper.class);
    private final TenantMemberMapper tenantMembers = mock(TenantMemberMapper.class);
    private final AuthRefreshTokenMapper refreshTokens = mock(AuthRefreshTokenMapper.class);
    private final PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
    private final JwtService jwtService = mock(JwtService.class);
    private final LoginRateLimiter rateLimiter = mock(LoginRateLimiter.class);
    private final AuthStateService stateService = mock(AuthStateService.class);
    private final SecurityProperties properties = new SecurityProperties();
    private final AuthService service = new AuthService(users, tenants, tenantMembers, refreshTokens,
            passwordEncoder, jwtService, properties, rateLimiter, stateService);

    @BeforeEach
    void resetMocks() {
        org.mockito.Mockito.reset(users, tenants, tenantMembers, refreshTokens, passwordEncoder,
                jwtService, rateLimiter, stateService);
    }

    @Test
    void loginSkipsDisabledTenantAndBindsFirstActiveTenant() {
        UUID userId = UUID.randomUUID();
        UUID disabledTenantId = UUID.randomUUID();
        UUID activeTenantId = UUID.randomUUID();
        UserEntity user = activeUser(userId);
        when(users.selectOne(any(Wrapper.class))).thenReturn(user);
        when(passwordEncoder.matches("Strong!Password1", "hash")).thenReturn(true);
        when(tenantMembers.selectList(any(Wrapper.class))).thenReturn(List.of(
                activeMember(userId, disabledTenantId), activeMember(userId, activeTenantId)));
        when(tenants.selectById(disabledTenantId)).thenReturn(tenant(disabledTenantId, "DISABLED"));
        when(tenants.selectById(activeTenantId)).thenReturn(tenant(activeTenantId, "ACTIVE"));
        when(jwtService.issueAccessToken(userId, activeTenantId)).thenReturn("access-token");

        service.login(new LoginRequest("user", "Strong!Password1"), "127.0.0.1",
                mock(HttpServletRequest.class), mock(HttpServletResponse.class));

        verify(jwtService).issueAccessToken(userId, activeTenantId);
        verify(jwtService, never()).issueAccessToken(userId, disabledTenantId);
    }

    @Test
    void refreshForDisabledOnlyTenantIsRejectedWithoutConsumingRefreshToken() {
        UUID userId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        UUID tokenId = UUID.randomUUID();
        UUID familyId = UUID.randomUUID();
        String rawToken = "active-refresh-token";

        AuthRefreshTokenEntity token = new AuthRefreshTokenEntity();
        token.setId(tokenId);
        token.setUserId(userId);
        token.setFamilyId(familyId);
        token.setTokenHash(AuthService.sha256Hex(rawToken));
        token.setStatus("ACTIVE");
        token.setExpiresAt(LocalDateTime.now().plusDays(1));
        when(refreshTokens.selectOne(any(Wrapper.class))).thenReturn(token);
        when(users.selectById(userId)).thenReturn(activeUser(userId));
        when(tenantMembers.selectList(any(Wrapper.class))).thenReturn(List.of(activeMember(userId, tenantId)));
        when(tenants.selectById(tenantId)).thenReturn(tenant(tenantId, "DISABLED"));

        BusinessException error = assertThrows(BusinessException.class, () -> service.refresh(
                new RefreshRequest(rawToken), mock(HttpServletRequest.class), mock(HttpServletResponse.class)));

        assertEquals(ErrorCode.TOKEN_REVOKED, error.getErrorCode());
        verify(refreshTokens, never()).update(isNull(), any(Wrapper.class));
        verify(stateService, never()).revokeFamily(eq(familyId), any(LocalDateTime.class));
    }

    private static UserEntity activeUser(UUID id) {
        UserEntity user = new UserEntity();
        user.setId(id);
        user.setUsername("user");
        user.setPasswordHash("hash");
        user.setStatus("ACTIVE");
        return user;
    }

    private static TenantMemberEntity activeMember(UUID userId, UUID tenantId) {
        TenantMemberEntity member = new TenantMemberEntity();
        member.setId(UUID.randomUUID());
        member.setUserId(userId);
        member.setTenantId(tenantId);
        member.setStatus("ACTIVE");
        member.setCreatedAt(LocalDateTime.now());
        return member;
    }

    private static TenantEntity tenant(UUID id, String status) {
        TenantEntity tenant = new TenantEntity();
        tenant.setId(id);
        tenant.setStatus(status);
        return tenant;
    }
}
