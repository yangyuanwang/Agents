package com.example.rag.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.example.rag.common.BusinessException;
import com.example.rag.common.ErrorCode;
import com.example.rag.config.SecurityProperties;
import com.example.rag.dto.*;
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
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/**
 * 认证服务（AUTH-01 / NEW-AUTH-1..5）。
 * 口径：Access JWT 15 分钟（tid=活动租户）；opaque refresh 30 天、仅存 SHA-256 哈希、
 * 同设备族轮换、重用撤销整族；连续失败锁定（DR-03）；登录失败统一 401 不泄露账号存在性。
 */
@Service
public class AuthService {
    public static final String REFRESH_COOKIE = "rag_refresh";
    public static final String STATUS_ACTIVE = "ACTIVE";

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final int PASSWORD_MIN_LENGTH = 12;

    private final UserMapper users;
    private final TenantMapper tenants;
    private final TenantMemberMapper tenantMembers;
    private final AuthRefreshTokenMapper refreshTokens;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final SecurityProperties properties;
    private final LoginRateLimiter rateLimiter;
    private final AuthStateService stateService;
    private final SecureRandom random = new SecureRandom();

    public AuthService(UserMapper users, TenantMapper tenants, TenantMemberMapper tenantMembers,
                       AuthRefreshTokenMapper refreshTokens, PasswordEncoder passwordEncoder,
                       JwtService jwtService, SecurityProperties properties, LoginRateLimiter rateLimiter,
                       AuthStateService stateService) {
        this.users = users;
        this.tenants = tenants;
        this.tenantMembers = tenantMembers;
        this.refreshTokens = refreshTokens;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.properties = properties;
        this.rateLimiter = rateLimiter;
        this.stateService = stateService;
    }

    @Transactional
    public AuthResponse login(LoginRequest request, String clientIp, HttpServletRequest httpRequest,
                              HttpServletResponse httpResponse) {
        rateLimiter.check(clientIp, request.identifier());
        LocalDateTime now = LocalDateTime.now();
        UserEntity user = findByIdentifier(normalizeIdentifier(request.identifier()));
        // 账号不存在与密码错误同样返回 401，不泄露账号存在性（NEW-AUTH-1）
        if (user == null || user.getDeletedAt() != null || !STATUS_ACTIVE.equals(user.getStatus())) {
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS, "账号或密码不正确");
        }
        if (user.getLockedUntil() != null && user.getLockedUntil().isAfter(now)) {
            throw new BusinessException(ErrorCode.ACCOUNT_LOCKED, "失败次数过多，账号已临时锁定");
        }
        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            // REQUIRES_NEW：失败计数与锁定不随 401 回滚
            stateService.registerLoginFailure(user.getId(), now);
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS, "账号或密码不正确");
        }
        // 成功登录清零失败计数并清除锁定；lockedUntil 置 NULL 必须显式 set（updateById 跳过 null 字段）
        users.update(null, new LambdaUpdateWrapper<UserEntity>()
                .eq(UserEntity::getId, user.getId())
                .set(UserEntity::getFailedLoginCount, 0)
                .set(UserEntity::getLockedUntil, null)
                .set(UserEntity::getUpdatedAt, now));
        return issueTokens(user, httpRequest, httpResponse);
    }

    @Transactional
    public AuthResponse refresh(RefreshRequest request, HttpServletRequest httpRequest,
                                HttpServletResponse httpResponse) {
        LocalDateTime now = LocalDateTime.now();
        String presented = presentedRefreshToken(request.refreshToken(), httpRequest);
        if (presented == null) {
            throw new BusinessException(ErrorCode.TOKEN_REVOKED, "缺少刷新令牌");
        }
        String hash = sha256Hex(presented);
        AuthRefreshTokenEntity row = refreshTokens.selectOne(new LambdaQueryWrapper<AuthRefreshTokenEntity>()
                .eq(AuthRefreshTokenEntity::getTokenHash, hash));
        if (row == null) {
            throw new BusinessException(ErrorCode.TOKEN_REVOKED, "刷新令牌无效");
        }
        if (!STATUS_ACTIVE.equals(row.getStatus())) {
            // 已撤销的令牌再次出现 = 重用（NEW-AUTH-2）：撤销整族并要求重新登录。
            // 并发刷新的落败方也会走到这里（旧令牌刚被轮换），代价是整族失效，与契约语义一致。
            stateService.revokeFamily(row.getFamilyId(), now);
            throw new BusinessException(ErrorCode.TOKEN_REUSE, "刷新令牌已被使用，疑似重放，设备族已撤销");
        }
        if (row.getExpiresAt().isBefore(now)) {
            stateService.revokeFamily(row.getFamilyId(), now);
            throw new BusinessException(ErrorCode.TOKEN_REVOKED, "刷新令牌已过期");
        }
        UserEntity user = users.selectById(row.getUserId());
        if (user == null || user.getDeletedAt() != null || !STATUS_ACTIVE.equals(user.getStatus())) {
            stateService.revokeFamily(row.getFamilyId(), now);
            throw new BusinessException(ErrorCode.TOKEN_REVOKED, "账号不可用");
        }
        TenantContext tenantContext = resolveTenantContext(user.getId());
        if (tenantContext.hasActiveMembership() && tenantContext.activeTenantId() == null
                && !"SYSTEM_ADMIN".equals(user.getSystemRole())) {
            // TenantMember remains ACTIVE while a tenant is disabled. Do not consume the refresh token:
            // if the tenant is restored, this still-valid session can resume for its ACTIVE member.
            throw new BusinessException(ErrorCode.TOKEN_REVOKED, "所属租户当前不可用");
        }
        // 条件更新保证同一令牌并发刷新只有一方成功
        int rotated = refreshTokens.update(null, new LambdaUpdateWrapper<AuthRefreshTokenEntity>()
                .eq(AuthRefreshTokenEntity::getId, row.getId())
                .eq(AuthRefreshTokenEntity::getStatus, STATUS_ACTIVE)
                .set(AuthRefreshTokenEntity::getStatus, "REVOKED")
                .set(AuthRefreshTokenEntity::getRevokedAt, now)
                .set(AuthRefreshTokenEntity::getLastUsedAt, now));
        if (rotated != 1) {
            stateService.revokeFamily(row.getFamilyId(), now);
            throw new BusinessException(ErrorCode.TOKEN_REUSE, "刷新令牌已被使用，设备族已撤销");
        }
        return issueTokens(user, row.getFamilyId(), tenantContext, httpRequest, httpResponse);
    }

    @Transactional
    public boolean logout(LogoutRequest request, HttpServletRequest httpRequest,
                          HttpServletResponse httpResponse) {
        LocalDateTime now = LocalDateTime.now();
        String presented = presentedRefreshToken(request.refreshToken(), httpRequest);
        if (presented != null) {
            String hash = sha256Hex(presented);
            AuthRefreshTokenEntity row = refreshTokens.selectOne(new LambdaQueryWrapper<AuthRefreshTokenEntity>()
                    .eq(AuthRefreshTokenEntity::getTokenHash, hash));
            if (row != null && STATUS_ACTIVE.equals(row.getStatus())) {
                stateService.revokeFamily(row.getFamilyId(), now);
            }
        }
        clearRefreshCookie(httpResponse);
        return true;
    }

    @Transactional(readOnly = true)
    public MeResponse me(UUID userId) {
        UserEntity user = requireActive(userId);
        return new MeResponse(toUserView(user), membershipsOf(userId));
    }

    @Transactional
    public void changePassword(UUID userId, ChangePasswordRequest request) {
        LocalDateTime now = LocalDateTime.now();
        UserEntity user = requireActive(userId);
        if (!passwordEncoder.matches(request.currentPassword(), user.getPasswordHash())) {
            throw new BusinessException(ErrorCode.PASSWORD_MISMATCH, "当前密码不正确");
        }
        validatePasswordPolicy(request.newPassword());
        user.setPasswordHash(passwordEncoder.encode(request.newPassword()));
        user.setForcePasswordChange(false);
        user.setUpdatedAt(now);
        // lockedUntil 置 NULL 必须显式 set（updateById 跳过 null 字段）
        users.update(null, new LambdaUpdateWrapper<UserEntity>()
                .eq(UserEntity::getId, userId)
                .set(UserEntity::getPasswordHash, user.getPasswordHash())
                .set(UserEntity::getForcePasswordChange, false)
                .set(UserEntity::getFailedLoginCount, 0)
                .set(UserEntity::getLockedUntil, null)
                .set(UserEntity::getUpdatedAt, now));
        // 改密撤销全部设备（DR-03）
        stateService.revokeAllForUser(userId, now);
    }

    // ------------------------------------------------------------------ 内部

    private AuthResponse issueTokens(UserEntity user, HttpServletRequest httpRequest,
                                     HttpServletResponse httpResponse) {
        return issueTokens(user, UUID.randomUUID(), resolveTenantContext(user.getId()), httpRequest, httpResponse);
    }

    /** 登录开新设备族；刷新在原族内轮换（reuse 才能连坐整族）。 */
    private AuthResponse issueTokens(UserEntity user, UUID familyId, TenantContext tenantContext,
                                     HttpServletRequest httpRequest, HttpServletResponse httpResponse) {
        UUID userId = user.getId();
        String refreshToken = newToken();
        LocalDateTime now = LocalDateTime.now();
        AuthRefreshTokenEntity row = new AuthRefreshTokenEntity();
        row.setId(UUID.randomUUID());
        row.setUserId(userId);
        row.setFamilyId(familyId);
        row.setTokenHash(sha256Hex(refreshToken));
        row.setStatus(STATUS_ACTIVE);
        row.setExpiresAt(now.plusDays(properties.getRefreshTokenDays()));
        row.setCreatedAt(now);
        refreshTokens.insert(row);
        setRefreshCookie(httpRequest, httpResponse, refreshToken);
        String accessToken = jwtService.issueAccessToken(userId, tenantContext.activeTenantId());
        return new AuthResponse(accessToken, jwtService.getAccessTokenSeconds(), refreshToken, toUserView(user));
    }

    /** Resolve only an ACTIVE, non-deleted tenant for an ACTIVE membership; preserve membership order. */
    private TenantContext resolveTenantContext(UUID userId) {
        List<TenantMemberEntity> activeMembers = tenantMembers.selectList(new LambdaQueryWrapper<TenantMemberEntity>()
                .eq(TenantMemberEntity::getUserId, userId)
                .eq(TenantMemberEntity::getStatus, STATUS_ACTIVE)
                .orderByAsc(TenantMemberEntity::getCreatedAt));
        for (TenantMemberEntity member : activeMembers) {
            TenantEntity tenant = tenants.selectById(member.getTenantId());
            if (tenant != null && tenant.getDeletedAt() == null && STATUS_ACTIVE.equals(tenant.getStatus())) {
                return new TenantContext(tenant.getId(), true);
            }
        }
        return new TenantContext(null, !activeMembers.isEmpty());
    }

    private record TenantContext(UUID activeTenantId, boolean hasActiveMembership) { }

    private List<MembershipView> membershipsOf(UUID userId) {
        List<MembershipView> result = new ArrayList<>();
        for (TenantMemberEntity member : tenantMembers.selectList(new LambdaQueryWrapper<TenantMemberEntity>()
                .eq(TenantMemberEntity::getUserId, userId)
                .ne(TenantMemberEntity::getStatus, "REMOVED")
                .orderByAsc(TenantMemberEntity::getCreatedAt))) {
            TenantEntity tenant = tenants.selectById(member.getTenantId());
            if (tenant == null || tenant.getDeletedAt() != null) continue;
            result.add(new MembershipView(tenant.getId(), tenant.getName(), tenant.getSlug(),
                    member.getRole(), member.getStatus()));
        }
        return result;
    }

    private UserEntity findByIdentifier(String identifier) {
        UserEntity byUsername = users.selectOne(new LambdaQueryWrapper<UserEntity>()
                .eq(UserEntity::getUsername, identifier));
        if (byUsername != null) return byUsername;
        return users.selectOne(new LambdaQueryWrapper<UserEntity>().eq(UserEntity::getEmail, identifier));
    }

    private UserEntity requireActive(UUID userId) {
        UserEntity user = users.selectById(userId);
        if (user == null || user.getDeletedAt() != null || !STATUS_ACTIVE.equals(user.getStatus())) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED, "账号不可用或已被禁用");
        }
        return user;
    }

    /** refresh/logout 的令牌来源：请求体优先，为空回退 Cookie（rag_refresh，登录时下发的 HttpOnly Cookie）；两者都缺失返回 null。 */
    private String presentedRefreshToken(String bodyToken, HttpServletRequest request) {
        if (bodyToken != null && !bodyToken.isBlank()) {
            return bodyToken;
        }
        Cookie[] cookies = request == null ? null : request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (REFRESH_COOKIE.equals(cookie.getName())) {
                String value = cookie.getValue();
                return value == null || value.isBlank() ? null : value;
            }
        }
        return null;
    }

    private void setRefreshCookie(HttpServletRequest request, HttpServletResponse response, String token) {
        Cookie cookie = new Cookie(REFRESH_COOKIE, token);
        cookie.setHttpOnly(true);
        cookie.setAttribute("SameSite", "Lax");
        cookie.setSecure(request.isSecure());
        cookie.setPath("/api/auth");
        cookie.setMaxAge(properties.getRefreshTokenDays() * 24 * 60 * 60);
        response.addCookie(cookie);
    }

    private void clearRefreshCookie(HttpServletResponse response) {
        Cookie cookie = new Cookie(REFRESH_COOKIE, "");
        cookie.setHttpOnly(true);
        cookie.setPath("/api/auth");
        cookie.setMaxAge(0);
        response.addCookie(cookie);
    }

    private void validatePasswordPolicy(String password) {
        if (password == null || password.length() < PASSWORD_MIN_LENGTH) {
            throw new BusinessException(ErrorCode.WEAK_PASSWORD, "密码至少 12 个字符");
        }
        boolean lower = password.chars().anyMatch(Character::isLowerCase);
        boolean upper = password.chars().anyMatch(Character::isUpperCase);
        boolean digit = password.chars().anyMatch(Character::isDigit);
        boolean other = password.chars().anyMatch(c -> !Character.isLetterOrDigit(c));
        int categories = (lower ? 1 : 0) + (upper ? 1 : 0) + (digit ? 1 : 0) + (other ? 1 : 0);
        if (categories < 3) {
            throw new BusinessException(ErrorCode.WEAK_PASSWORD, "密码需包含至少三类字符（大小写/数字/符号）");
        }
    }

    public String generateInitialPassword() {
        // 16 字节随机 → base64url（约 22 字符）+ 固定后缀保证大小写/数字/符号三类齐全（DR-03 策略）
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) + "_Aa9";
    }

    public String encodePassword(String rawPassword) {
        validatePasswordPolicy(rawPassword);
        return passwordEncoder.encode(rawPassword);
    }

    public static AuthUserView toUserView(UserEntity user) {
        return new AuthUserView(user.getId(), user.getUsername(), user.getEmail(), user.getDisplayName(),
                Boolean.TRUE.equals(user.getForcePasswordChange()), "SYSTEM_ADMIN".equals(user.getSystemRole()));
    }

    /** DR-01：trim + NFKC + 大小写不敏感；数据库列 collation 为 CI，此处再统一小写保证确定性。 */
    public static String normalizeIdentifier(String identifier) {
        String trimmed = Normalizer.normalize(identifier == null ? "" : identifier, Normalizer.Form.NFKC).trim();
        return trimmed.toLowerCase();
    }

    public static String newToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
