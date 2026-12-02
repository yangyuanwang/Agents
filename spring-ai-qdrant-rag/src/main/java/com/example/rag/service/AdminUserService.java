package com.example.rag.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.example.rag.common.BusinessException;
import com.example.rag.common.ErrorCode;
import com.example.rag.dto.*;
import com.example.rag.persistence.entity.TenantMemberEntity;
import com.example.rag.persistence.entity.UserEntity;
import com.example.rag.persistence.mapper.TenantMemberMapper;
import com.example.rag.persistence.mapper.UserMapper;
import com.example.rag.service.AuthStateService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 全局用户管理（SYSTEM_ADMIN，baseline 域 2）。公开注册不存在（DR-02）；
 * 创建/重置下发一次性初始密码并强制改密；禁用/删除撤销全部 refresh。
 */
@Service
public class AdminUserService {
    private static final String STATUS_ACTIVE = "ACTIVE";
    private static final String STATUS_DISABLED = "DISABLED";
    private static final String STATUS_DELETED = "DELETED";

    private final UserMapper users;
    private final TenantMemberMapper tenantMembers;
    private final AuthService authService;
    private final AuthStateService stateService;
    private final AccessControlService accessControl;
    private final AuditLogService auditLog;

    public AdminUserService(UserMapper users, TenantMemberMapper tenantMembers,
                            AuthService authService, AuthStateService stateService,
                            AccessControlService accessControl, AuditLogService auditLog) {
        this.users = users;
        this.tenantMembers = tenantMembers;
        this.authService = authService;
        this.stateService = stateService;
        this.accessControl = accessControl;
        this.auditLog = auditLog;
    }

    @Transactional(readOnly = true)
    public UserPageResponse page(UUID operatorId, long page, long size) {
        accessControl.requireSystemAdmin(operatorId);
        Page<UserEntity> result = users.selectPage(Page.of(page, size),
                new LambdaQueryWrapper<UserEntity>()
                        .isNull(UserEntity::getDeletedAt)
                        .orderByDesc(UserEntity::getCreatedAt));
        List<AdminUserView> items = result.getRecords().stream().map(AdminUserService::view).toList();
        return new UserPageResponse(items, result.getTotal(), page, size);
    }

    @Transactional
    public AdminUserView create(UUID operatorId, AdminUserCreateRequest request, StringBuilder oneTimePasswordOut) {
        accessControl.requireSystemAdmin(operatorId);
        String username = request.username() == null ? null : request.username().trim();
        String email = request.email() == null ? null : request.email().trim();
        if ((username == null || username.isBlank()) && (email == null || email.isBlank())) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "username 与 email 至少提供一项");
        }
        if (username != null && users.selectCount(new LambdaQueryWrapper<UserEntity>().eq(UserEntity::getUsername, username)) > 0
                || email != null && users.selectCount(new LambdaQueryWrapper<UserEntity>().eq(UserEntity::getEmail, email)) > 0) {
            throw new BusinessException(ErrorCode.IDENTIFIER_EXISTS, "用户名或邮箱已存在");
        }
        String rawPassword = request.password() != null ? request.password() : authService.generateInitialPassword();
        LocalDateTime now = LocalDateTime.now();
        UserEntity user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setUsername(username);
        user.setEmail(email);
        user.setPasswordHash(authService.encodePassword(rawPassword));
        user.setDisplayName(request.displayName().trim());
        user.setStatus(STATUS_ACTIVE);
        user.setForcePasswordChange(true);
        user.setFailedLoginCount(0);
        user.setCreatedAt(now);
        user.setUpdatedAt(now);
        users.insert(user);
        oneTimePasswordOut.append(rawPassword);
        auditLog.record(operatorId, null, "USER_CREATED", "USER", user.getId(),
                java.util.Map.of("status", STATUS_ACTIVE));
        return view(user);
    }

    @Transactional
    public AdminUserView update(UUID operatorId, UUID userId, AdminUserUpdateRequest request) {
        accessControl.requireSystemAdmin(operatorId);
        UserEntity user = requireUser(userId);
        if (request.displayName() != null && !request.displayName().isBlank()) {
            user.setDisplayName(request.displayName().trim());
        }
        if (request.status() != null) {
            String status = request.status().trim();
            if (!STATUS_ACTIVE.equals(status) && !STATUS_DISABLED.equals(status)) {
                throw new BusinessException(ErrorCode.INVALID_INPUT, "status 仅支持 ACTIVE/DISABLED");
            }
            if (!status.equals(user.getStatus())) {
                user.setStatus(status);
                // 禁用即刻拒绝新请求：撤销全部 refresh + 过滤器每请求核对状态（ADR-002）
                stateService.revokeAllForUser(userId, LocalDateTime.now());
            }
        }
        user.setUpdatedAt(LocalDateTime.now());
        users.updateById(user);
        auditLog.record(operatorId, null, "USER_UPDATED", "USER", userId,
                java.util.Map.of("status", user.getStatus()));
        return view(user);
    }

    @Transactional
    public void delete(UUID operatorId, UUID userId) {
        accessControl.requireSystemAdmin(operatorId);
        UserEntity user = requireUser(userId);
        // 先要求 OWNER 转让（baseline 域 2：删除用户先移除成员且检查 OWNER 转让）
        Long ownerCount = tenantMembers.selectCount(new LambdaQueryWrapper<TenantMemberEntity>()
                .eq(TenantMemberEntity::getUserId, userId)
                .eq(TenantMemberEntity::getRole, AccessControlService.ROLE_OWNER)
                .eq(TenantMemberEntity::getStatus, STATUS_ACTIVE));
        if (ownerCount != null && ownerCount > 0) {
            throw new BusinessException(ErrorCode.OWNER_INVARIANT, "该用户仍是某个租户的 OWNER，请先完成转让");
        }
        LocalDateTime now = LocalDateTime.now();
        user.setStatus(STATUS_DELETED);
        user.setDeletedAt(now);
        user.setUpdatedAt(now);
        users.updateById(user);
        stateService.revokeAllForUser(userId, now);
        auditLog.record(operatorId, null, "USER_DELETED", "USER", userId,
                java.util.Map.of("status", STATUS_DELETED));
    }

    @Transactional
    public OneTimePasswordResponse resetPassword(UUID operatorId, UUID userId) {
        accessControl.requireSystemAdmin(operatorId);
        UserEntity user = requireUser(userId);
        String rawPassword = authService.generateInitialPassword();
        LocalDateTime now = LocalDateTime.now();
        user.setPasswordHash(authService.encodePassword(rawPassword));
        user.setForcePasswordChange(true);
        user.setUpdatedAt(now);
        users.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<UserEntity>()
                .eq(UserEntity::getId, userId)
                .set(UserEntity::getPasswordHash, user.getPasswordHash())
                .set(UserEntity::getForcePasswordChange, true)
                .set(UserEntity::getFailedLoginCount, 0)
                .set(UserEntity::getLockedUntil, null)
                .set(UserEntity::getUpdatedAt, now));
        stateService.revokeAllForUser(userId, now);
        auditLog.record(operatorId, null, "USER_PASSWORD_RESET", "USER", userId,
                java.util.Map.of("forcePasswordChange", true));
        return new OneTimePasswordResponse(rawPassword);
    }

    /** 当前登录用户的可见信息（非管理员视角，无分页）。 */
    @Transactional(readOnly = true)
    public AdminUserView get(UUID operatorId, UUID userId) {
        accessControl.requireSystemAdmin(operatorId);
        return view(requireUser(userId));
    }

    private UserEntity requireUser(UUID userId) {
        UserEntity user = users.selectById(userId);
        if (user == null || user.getDeletedAt() != null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "User not found");
        }
        return user;
    }

    static AdminUserView view(UserEntity user) {
        return new AdminUserView(user.getId(), user.getUsername(), user.getEmail(), user.getDisplayName(),
                user.getStatus(), Boolean.TRUE.equals(user.getForcePasswordChange()),
                AccessControlService.SYSTEM_ADMIN.equals(user.getSystemRole()), user.getCreatedAt());
    }
}
