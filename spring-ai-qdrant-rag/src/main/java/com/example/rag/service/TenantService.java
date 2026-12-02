package com.example.rag.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.example.rag.common.BusinessException;
import com.example.rag.common.ErrorCode;
import com.example.rag.dto.*;
import com.example.rag.persistence.entity.TenantEntity;
import com.example.rag.persistence.entity.TenantMemberEntity;
import com.example.rag.persistence.entity.UserEntity;
import com.example.rag.persistence.mapper.TenantMapper;
import com.example.rag.persistence.mapper.TenantMemberMapper;
import com.example.rag.persistence.mapper.UserMapper;
import com.example.rag.security.JwtService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 租户与成员管理（TEN-01 / NEW-TEN-1..3）。
 * 授权：SYSTEM_ADMIN 管理租户元数据；成员管理仅 OWNER/ADMIN；OWNER 转让仅 OWNER；
 * 每-租户恰一名 ACTIVE OWNER；最后 OWNER 不可移除/降级（OWNER_INVARIANT）。
 * 邀请为一次性令牌（SHA-256 哈希落库），7 日失效；V1 无邮件服务，被邀请邮箱必须已存在用户。
 */
@Service
public class TenantService {
    private static final String STATUS_ACTIVE = "ACTIVE";
    private static final String STATUS_DISABLED = "DISABLED";
    private static final String STATUS_DELETED = "DELETED";
    private static final String MEMBER_STATUS_ACTIVE = "ACTIVE";
    private static final String MEMBER_STATUS_INVITED = "INVITED";
    private static final String MEMBER_STATUS_REMOVED = "REMOVED";

    private final TenantMapper tenants;
    private final TenantMemberMapper tenantMembers;
    private final UserMapper users;
    private final AccessControlService access;
    private final JwtService jwtService;
    private final AuditLogService auditLog;

    public TenantService(TenantMapper tenants, TenantMemberMapper tenantMembers, UserMapper users,
                         AccessControlService access, JwtService jwtService, AuditLogService auditLog) {
        this.tenants = tenants;
        this.tenantMembers = tenantMembers;
        this.users = users;
        this.access = access;
        this.jwtService = jwtService;
        this.auditLog = auditLog;
    }

    // ------------------------------------------------------- SYSTEM_ADMIN 管理面

    @Transactional
    public TenantAdminView create(UUID operatorId, AdminTenantCreateRequest request) {
        access.requireSystemAdmin(operatorId);
        if (request.ownerUserId() == null) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "ownerUserId 必填");
        }
        if (tenants.selectCount(new LambdaQueryWrapper<TenantEntity>().eq(TenantEntity::getSlug, request.slug())) > 0) {
            throw new BusinessException(ErrorCode.SLUG_EXISTS, "slug 已存在: " + request.slug());
        }
        LocalDateTime now = LocalDateTime.now();
        TenantEntity tenant = new TenantEntity();
        tenant.setId(UUID.randomUUID());
        tenant.setName(request.name().trim());
        tenant.setSlug(request.slug());
        tenant.setStatus(STATUS_ACTIVE);
        tenant.setCreatedAt(now);
        tenant.setUpdatedAt(now);
        tenants.insert(tenant);
        UserEntity owner = users.selectById(request.ownerUserId());
        if (owner == null || owner.getDeletedAt() != null || !MEMBER_STATUS_ACTIVE.equals(owner.getStatus())) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "指定的 owner 用户不存在");
        }
        insertMember(tenant.getId(), owner.getId(), AccessControlService.ROLE_OWNER, MEMBER_STATUS_ACTIVE, null, now);
        auditLog.record(operatorId, tenant.getId(), "TENANT_CREATED", "TENANT", tenant.getId(),
                java.util.Map.of("ownerUserId", owner.getId().toString()));
        return toView(tenant);
    }

    @Transactional(readOnly = true)
    public TenantAdminPageResponse page(UUID operatorId, long page, long size) {
        access.requireSystemAdmin(operatorId);
        Page<TenantEntity> result = tenants.selectPage(Page.of(page, size),
                new LambdaQueryWrapper<TenantEntity>().isNull(TenantEntity::getDeletedAt)
                        .orderByDesc(TenantEntity::getCreatedAt));
        return new TenantAdminPageResponse(result.getRecords().stream().map(this::toView).toList(),
                result.getTotal(), page, size);
    }

    @Transactional
    public TenantAdminView update(UUID operatorId, UUID tenantId, AdminTenantUpdateRequest request) {
        access.requireSystemAdmin(operatorId);
        TenantEntity tenant = requireTenant(tenantId);
        if (request.name() != null && !request.name().isBlank()) {
            tenant.setName(request.name().trim());
        }
        if (request.status() != null) {
            String status = request.status().trim();
            if (!STATUS_ACTIVE.equals(status) && !STATUS_DISABLED.equals(status)) {
                throw new BusinessException(ErrorCode.INVALID_INPUT, "status 仅支持 ACTIVE/DISABLED");
            }
            tenant.setStatus(status);
        }
        tenant.setUpdatedAt(LocalDateTime.now());
        tenants.updateById(tenant);
        auditLog.record(operatorId, tenantId, "TENANT_UPDATED", "TENANT", tenantId,
                java.util.Map.of("status", tenant.getStatus()));
        return toView(tenant);
    }

    @Transactional
    public void delete(UUID operatorId, UUID tenantId) {
        access.requireSystemAdmin(operatorId);
        TenantEntity tenant = requireTenant(tenantId);
        LocalDateTime now = LocalDateTime.now();
        tenant.setStatus(STATUS_DELETED);
        tenant.setDeletedAt(now);
        tenant.setUpdatedAt(now);
        tenants.updateById(tenant);
        // 异步业务清理仍是后续治理范围（baseline 域 9）；这里先保证软删除立即生效
        auditLog.record(operatorId, tenantId, "TENANT_DELETED", "TENANT", tenantId,
                java.util.Map.of("status", STATUS_DELETED));
    }

    // ------------------------------------------------------------ 用户租户视角

    @Transactional(readOnly = true)
    public List<MembershipView> myTenants(UUID userId) {
        List<MembershipView> result = new ArrayList<>();
        for (TenantMemberEntity member : tenantMembers.selectList(new LambdaQueryWrapper<TenantMemberEntity>()
                .eq(TenantMemberEntity::getUserId, userId)
                .ne(TenantMemberEntity::getStatus, MEMBER_STATUS_REMOVED)
                .orderByAsc(TenantMemberEntity::getCreatedAt))) {
            TenantEntity tenant = tenants.selectById(member.getTenantId());
            if (tenant == null || tenant.getDeletedAt() != null) continue;
            result.add(new MembershipView(tenant.getId(), tenant.getName(), tenant.getSlug(),
                    member.getRole(), member.getStatus()));
        }
        return result;
    }

    /** 校验 ACTIVE 成员关系并换发含新 tid 的 access token（refresh 不变）。 */
    @Transactional(readOnly = true)
    public SwitchTenantResponse switchTenant(UUID userId, UUID tenantId) {
        access.requireTenantMembership(userId, tenantId);
        return new SwitchTenantResponse(tenantId, jwtService.issueAccessToken(userId, tenantId),
                jwtService.getAccessTokenSeconds());
    }

    // ------------------------------------------------------------- 成员管理

    @Transactional(readOnly = true)
    public List<MemberView> listMembers(UUID operatorId, UUID tenantId) {
        requireTenantManager(operatorId, tenantId);
        List<MemberView> result = new ArrayList<>();
        for (TenantMemberEntity member : tenantMembers.selectList(new LambdaQueryWrapper<TenantMemberEntity>()
                .eq(TenantMemberEntity::getTenantId, tenantId)
                .ne(TenantMemberEntity::getStatus, MEMBER_STATUS_REMOVED)
                .orderByAsc(TenantMemberEntity::getCreatedAt))) {
            result.add(toMemberView(member));
        }
        return result;
    }

    @Transactional
    public MemberInviteResponse invite(UUID operatorId, UUID tenantId, MemberInviteRequest request) {
        requireTenantManager(operatorId, tenantId);
        String role = request.role().trim();
        if (!AccessControlService.ROLE_ADMIN.equals(role) && !AccessControlService.ROLE_MEMBER.equals(role)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "邀请角色仅支持 ADMIN/MEMBER");
        }
        String email = AuthService.normalizeIdentifier(request.email());
        UserEntity invitee = users.selectOne(new LambdaQueryWrapper<UserEntity>().eq(UserEntity::getEmail, email));
        if (invitee == null || invitee.getDeletedAt() != null) {
            // V1 无邮件服务：只邀请已存在用户；不存在时报 404，不代建身份
            throw new BusinessException(ErrorCode.NOT_FOUND, "该邮箱没有对应的用户，请先由管理员创建账号");
        }
        TenantMemberEntity existing = tenantMembers.selectOne(new LambdaQueryWrapper<TenantMemberEntity>()
                .eq(TenantMemberEntity::getTenantId, tenantId)
                .eq(TenantMemberEntity::getUserId, invitee.getId()));
        if (existing != null && !MEMBER_STATUS_REMOVED.equals(existing.getStatus())) {
            throw new BusinessException(ErrorCode.ALREADY_MEMBER, "该用户已是本租户成员");
        }
        LocalDateTime now = LocalDateTime.now();
        String token = AuthService.newToken();
        if (existing == null) {
            insertMember(tenantId, invitee.getId(), role, MEMBER_STATUS_INVITED, operatorId, now);
            existing = tenantMembers.selectOne(new LambdaQueryWrapper<TenantMemberEntity>()
                    .eq(TenantMemberEntity::getTenantId, tenantId)
                    .eq(TenantMemberEntity::getUserId, invitee.getId()));
            existing.setInvitationTokenHash(AuthService.sha256Hex(token));
            existing.setInvitationExpiresAt(now.plusDays(7));
            existing.setUpdatedAt(now);
            tenantMembers.updateById(existing);
        } else {
            // 曾被移除的成员重新邀请
            existing.setRole(role);
            existing.setStatus(MEMBER_STATUS_INVITED);
            existing.setInvitedBy(operatorId);
            existing.setInvitationTokenHash(AuthService.sha256Hex(token));
            existing.setInvitationExpiresAt(now.plusDays(7));
            existing.setUpdatedAt(now);
            tenantMembers.updateById(existing);
        }
        auditLog.record(operatorId, tenantId, "TENANT_MEMBER_INVITED", "TENANT_MEMBER", invitee.getId(),
                java.util.Map.of("role", role));
        return new MemberInviteResponse(toMemberView(existing), token, existing.getInvitationExpiresAt());
    }

    @Transactional
    public MemberView updateRole(UUID operatorId, UUID tenantId, UUID userId, MemberRoleUpdateRequest request) {
        requireTenantManager(operatorId, tenantId);
        String role = request.role().trim();
        if (!AccessControlService.ROLE_ADMIN.equals(role) && !AccessControlService.ROLE_MEMBER.equals(role)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "角色仅支持 ADMIN/MEMBER；OWNER 变更请走 owner-transfer");
        }
        TenantMemberEntity member = requireMember(tenantId, userId);
        if (AccessControlService.ROLE_OWNER.equals(member.getRole())) {
            throw new BusinessException(ErrorCode.OWNER_INVARIANT, "OWNER 角色只能通过 owner-transfer 变更");
        }
        member.setRole(role);
        member.setUpdatedAt(LocalDateTime.now());
        tenantMembers.updateById(member);
        auditLog.record(operatorId, tenantId, "TENANT_MEMBER_ROLE_UPDATED", "TENANT_MEMBER", userId,
                java.util.Map.of("role", role));
        return toMemberView(member);
    }

    @Transactional
    public void removeMember(UUID operatorId, UUID tenantId, UUID userId) {
        requireTenantManager(operatorId, tenantId);
        TenantMemberEntity member = requireMember(tenantId, userId);
        if (AccessControlService.ROLE_OWNER.equals(member.getRole())) {
            throw new BusinessException(ErrorCode.OWNER_INVARIANT, "不能移除 OWNER，请先完成 owner-transfer");
        }
        LocalDateTime now = LocalDateTime.now();
        tenantMembers.update(null, new LambdaUpdateWrapper<TenantMemberEntity>()
                .eq(TenantMemberEntity::getId, member.getId())
                .set(TenantMemberEntity::getStatus, MEMBER_STATUS_REMOVED)
                .set(TenantMemberEntity::getInvitationTokenHash, null)
                .set(TenantMemberEntity::getInvitationExpiresAt, null)
                .set(TenantMemberEntity::getUpdatedAt, now));
        auditLog.record(operatorId, tenantId, "TENANT_MEMBER_REMOVED", "TENANT_MEMBER", userId,
                java.util.Map.of("status", MEMBER_STATUS_REMOVED));
    }

    /** 被邀请人凭一次性令牌接受邀请（NEW-AUTH-4 身份 + 令牌校验）。 */
    @Transactional
    public MemberView acceptInvitation(UUID userId, UUID tenantId, String token) {
        TenantMemberEntity member = tenantMembers.selectOne(new LambdaQueryWrapper<TenantMemberEntity>()
                .eq(TenantMemberEntity::getTenantId, tenantId)
                .eq(TenantMemberEntity::getUserId, userId));
        requireActiveTenantForInvitation(tenantId);
        if (member == null || member.getInvitationTokenHash() == null
                || !member.getInvitationTokenHash().equals(AuthService.sha256Hex(token))) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "邀请不存在或已失效");
        }
        if (member.getInvitationExpiresAt() == null || member.getInvitationExpiresAt().isBefore(LocalDateTime.now())) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "邀请已过期，请联系租户管理员重新邀请");
        }
        member.setStatus(MEMBER_STATUS_ACTIVE);
        LocalDateTime now = LocalDateTime.now();
        member.setJoinedAt(now);
        member.setUpdatedAt(now);
        // 令牌一次性：激活后清空（updateById 跳过 null 字段，须显式 set）
        tenantMembers.update(null, new LambdaUpdateWrapper<TenantMemberEntity>()
                .eq(TenantMemberEntity::getId, member.getId())
                .set(TenantMemberEntity::getStatus, MEMBER_STATUS_ACTIVE)
                .set(TenantMemberEntity::getJoinedAt, now)
                .set(TenantMemberEntity::getInvitationTokenHash, null)
                .set(TenantMemberEntity::getInvitationExpiresAt, null)
                .set(TenantMemberEntity::getUpdatedAt, now));
        auditLog.record(userId, tenantId, "TENANT_INVITATION_ACCEPTED", "TENANT_MEMBER", userId,
                java.util.Map.of("status", MEMBER_STATUS_ACTIVE));
        return toMemberView(member);
    }

    /** OWNER 转让（NEW-TEN-3）：单事务内旧 OWNER 降为 ADMIN、新 OWNER 激活。 */
    @Transactional
    public void transferOwnership(UUID operatorId, UUID tenantId, UUID newOwnerUserId) {
        access.requireTenantRole(operatorId, tenantId, AccessControlService.ROLE_OWNER);
        if (operatorId.equals(newOwnerUserId)) {
            throw new BusinessException(ErrorCode.OWNER_INVARIANT, "新 OWNER 不能是自己");
        }
        TenantMemberEntity currentOwner = requireMember(tenantId, operatorId);
        if (!AccessControlService.ROLE_OWNER.equals(currentOwner.getRole())) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "仅 OWNER 可以发起转让");
        }
        TenantMemberEntity newOwner = requireMember(tenantId, newOwnerUserId);
        if (MEMBER_STATUS_REMOVED.equals(newOwner.getStatus())) {
            throw new BusinessException(ErrorCode.OWNER_INVARIANT, "新 OWNER 必须是本租户有效成员");
        }
        LocalDateTime now = LocalDateTime.now();
        currentOwner.setRole(AccessControlService.ROLE_ADMIN);
        currentOwner.setUpdatedAt(now);
        tenantMembers.updateById(currentOwner);
        newOwner.setRole(AccessControlService.ROLE_OWNER);
        newOwner.setStatus(MEMBER_STATUS_ACTIVE);
        newOwner.setJoinedAt(newOwner.getJoinedAt() == null ? now : newOwner.getJoinedAt());
        newOwner.setInvitationTokenHash(null);
        newOwner.setInvitationExpiresAt(null);
        newOwner.setUpdatedAt(now);
        tenantMembers.updateById(newOwner);
        // 每租户恰一名 ACTIVE OWNER 的不变式由此保持
        auditLog.record(operatorId, tenantId, "TENANT_OWNER_TRANSFERRED", "TENANT_MEMBER", newOwnerUserId,
                java.util.Map.of("previousOwnerUserId", operatorId.toString()));
    }

    // ------------------------------------------------------------------ 内部

    private void insertMember(UUID tenantId, UUID userId, String role, String status, UUID invitedBy,
                              LocalDateTime now) {
        TenantMemberEntity member = new TenantMemberEntity();
        member.setId(UUID.randomUUID());
        member.setTenantId(tenantId);
        member.setUserId(userId);
        member.setRole(role);
        member.setStatus(status);
        member.setInvitedBy(invitedBy);
        member.setJoinedAt(MEMBER_STATUS_ACTIVE.equals(status) ? now : null);
        member.setCreatedAt(now);
        member.setUpdatedAt(now);
        tenantMembers.insert(member);
    }

    private void requireTenantManager(UUID operatorId, UUID tenantId) {
        access.requireTenantRole(operatorId, tenantId, AccessControlService.ROLE_ADMIN);
    }

    private void requireActiveTenantForInvitation(UUID tenantId) {
        TenantEntity tenant = tenants.selectById(tenantId);
        if (tenant == null || tenant.getDeletedAt() != null || !STATUS_ACTIVE.equals(tenant.getStatus())) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "Tenant not found");
        }
    }

    private TenantEntity requireTenant(UUID tenantId) {
        TenantEntity tenant = tenants.selectById(tenantId);
        if (tenant == null || tenant.getDeletedAt() != null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "Tenant not found");
        }
        return tenant;
    }

    private TenantMemberEntity requireMember(UUID tenantId, UUID userId) {
        TenantMemberEntity member = tenantMembers.selectOne(new LambdaQueryWrapper<TenantMemberEntity>()
                .eq(TenantMemberEntity::getTenantId, tenantId)
                .eq(TenantMemberEntity::getUserId, userId)
                .ne(TenantMemberEntity::getStatus, MEMBER_STATUS_REMOVED));
        if (member == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "Member not found");
        }
        return member;
    }

    private MemberView toMemberView(TenantMemberEntity member) {
        UserEntity user = users.selectById(member.getUserId());
        return new MemberView(member.getUserId(),
                user == null ? null : user.getUsername(),
                user == null ? null : user.getEmail(),
                user == null ? null : user.getDisplayName(),
                user == null ? null : user.getStatus(),
                member.getRole(), member.getStatus(), member.getJoinedAt());
    }

    private TenantAdminView toView(TenantEntity tenant) {
        return new TenantAdminView(tenant.getId(), tenant.getName(), tenant.getSlug(), tenant.getStatus(),
                tenant.getCreatedAt(), tenant.getUpdatedAt());
    }
}
