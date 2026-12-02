package com.example.rag.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.rag.common.BusinessException;
import com.example.rag.common.ErrorCode;
import com.example.rag.dto.KbMemberCreateRequest;
import com.example.rag.dto.KbMemberRoleUpdateRequest;
import com.example.rag.dto.KbMemberView;
import com.example.rag.persistence.entity.KnowledgeBaseMemberEntity;
import com.example.rag.persistence.entity.TenantMemberEntity;
import com.example.rag.persistence.entity.UserEntity;
import com.example.rag.persistence.mapper.KnowledgeBaseMemberMapper;
import com.example.rag.persistence.mapper.TenantMemberMapper;
import com.example.rag.persistence.mapper.UserMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * KB 成员管理（ACL-01 / NEW-KB-1）。管理权：租户 OWNER/ADMIN 直通或 KB_ADMIN；
 * 角色仅 KB_ADMIN/EDITOR/VIEWER；被授权用户必须已是租户成员（fk_kbm_tm）；
 * 角色变更即时生效（授权每请求实时校验），移除重复返回 204 幂等。
 */
@Service
public class KnowledgeBaseMemberService {
    private static final String MEMBER_STATUS_ACTIVE = "ACTIVE";

    private final KnowledgeBaseMemberMapper members;
    private final TenantMemberMapper tenantMembers;
    private final UserMapper users;
    private final AccessControlService access;
    private final AuditLogService auditLog;

    public KnowledgeBaseMemberService(KnowledgeBaseMemberMapper members, TenantMemberMapper tenantMembers,
                                      UserMapper users, AccessControlService access, AuditLogService auditLog) {
        this.members = members;
        this.tenantMembers = tenantMembers;
        this.users = users;
        this.access = access;
        this.auditLog = auditLog;
    }

    @Transactional(readOnly = true)
    public List<KbMemberView> list(UUID operatorId, UUID tenantId, UUID kbId) {
        access.requireKnowledgeBaseAccess(operatorId, tenantId, kbId, AccessControlService.KB_ADMIN);
        List<KbMemberView> result = new ArrayList<>();
        for (KnowledgeBaseMemberEntity row : members.selectList(new LambdaQueryWrapper<KnowledgeBaseMemberEntity>()
                .eq(KnowledgeBaseMemberEntity::getKnowledgeBaseId, kbId)
                .orderByAsc(KnowledgeBaseMemberEntity::getCreatedAt))) {
            result.add(toView(row));
        }
        return result;
    }

    @Transactional
    public KbMemberView grant(UUID operatorId, UUID tenantId, UUID kbId, KbMemberCreateRequest request) {
        access.requireKnowledgeBaseAccess(operatorId, tenantId, kbId, AccessControlService.KB_ADMIN);
        String role = normalizeRole(request.role());
        UserEntity target = users.selectById(request.userId());
        if (target == null || target.getDeletedAt() != null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "User not found");
        }
        TenantMemberEntity tenantMember = tenantMembers.selectOne(new LambdaQueryWrapper<TenantMemberEntity>()
                .eq(TenantMemberEntity::getTenantId, tenantId)
                .eq(TenantMemberEntity::getUserId, request.userId())
                .ne(TenantMemberEntity::getStatus, "REMOVED"));
        if (tenantMember == null) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "被授权用户必须先加入该租户");
        }
        KnowledgeBaseMemberEntity existing = members.selectOne(new LambdaQueryWrapper<KnowledgeBaseMemberEntity>()
                .eq(KnowledgeBaseMemberEntity::getKnowledgeBaseId, kbId)
                .eq(KnowledgeBaseMemberEntity::getUserId, request.userId()));
        if (existing != null) {
            throw new BusinessException(ErrorCode.ALREADY_MEMBER, "该用户已是 KB 成员，请用 PATCH 调整角色");
        }
        LocalDateTime now = LocalDateTime.now();
        KnowledgeBaseMemberEntity row = new KnowledgeBaseMemberEntity();
        row.setId(UUID.randomUUID());
        row.setTenantId(tenantId);
        row.setKnowledgeBaseId(kbId);
        row.setUserId(request.userId());
        row.setRole(role);
        row.setStatus(MEMBER_STATUS_ACTIVE);
        row.setCreatedBy(operatorId);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        members.insert(row);
        auditLog.record(operatorId, tenantId, "KB_MEMBER_GRANTED", "KNOWLEDGE_BASE_MEMBER", request.userId(),
                java.util.Map.of("knowledgeBaseId", kbId.toString(), "role", role));
        return toView(row);
    }

    @Transactional
    public KbMemberView updateRole(UUID operatorId, UUID tenantId, UUID kbId, UUID userId,
                                   KbMemberRoleUpdateRequest request) {
        access.requireKnowledgeBaseAccess(operatorId, tenantId, kbId, AccessControlService.KB_ADMIN);
        String role = normalizeRole(request.role());
        KnowledgeBaseMemberEntity row = members.selectOne(new LambdaQueryWrapper<KnowledgeBaseMemberEntity>()
                .eq(KnowledgeBaseMemberEntity::getKnowledgeBaseId, kbId)
                .eq(KnowledgeBaseMemberEntity::getUserId, userId));
        if (row == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "KB member not found");
        }
        row.setRole(role);
        row.setUpdatedAt(LocalDateTime.now());
        members.updateById(row);
        auditLog.record(operatorId, tenantId, "KB_MEMBER_ROLE_UPDATED", "KNOWLEDGE_BASE_MEMBER", userId,
                java.util.Map.of("knowledgeBaseId", kbId.toString(), "role", role));
        return toView(row);
    }

    /** 幂等移除：行不存在也返回（204 由 Controller 决定）。 */
    @Transactional
    public void revoke(UUID operatorId, UUID tenantId, UUID kbId, UUID userId) {
        access.requireKnowledgeBaseAccess(operatorId, tenantId, kbId, AccessControlService.KB_ADMIN);
        members.delete(new LambdaQueryWrapper<KnowledgeBaseMemberEntity>()
                .eq(KnowledgeBaseMemberEntity::getKnowledgeBaseId, kbId)
                .eq(KnowledgeBaseMemberEntity::getUserId, userId));
        auditLog.record(operatorId, tenantId, "KB_MEMBER_REVOKED", "KNOWLEDGE_BASE_MEMBER", userId,
                java.util.Map.of("knowledgeBaseId", kbId.toString()));
    }

    private String normalizeRole(String role) {
        String value = role == null ? "" : role.trim().toUpperCase();
        if (!AccessControlService.KB_ADMIN.equals(value) && !AccessControlService.KB_EDITOR.equals(value)
                && !AccessControlService.KB_VIEWER.equals(value)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "KB 角色仅支持 KB_ADMIN/EDITOR/VIEWER");
        }
        return value;
    }

    private KbMemberView toView(KnowledgeBaseMemberEntity row) {
        UserEntity user = users.selectById(row.getUserId());
        return new KbMemberView(row.getId(), row.getUserId(),
                user == null ? null : user.getUsername(),
                user == null ? null : user.getDisplayName(),
                row.getRole(), row.getStatus(), row.getCreatedAt());
    }
}
