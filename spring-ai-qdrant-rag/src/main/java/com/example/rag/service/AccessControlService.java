package com.example.rag.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.rag.common.BusinessException;
import com.example.rag.common.ErrorCode;
import com.example.rag.persistence.entity.*;
import com.example.rag.persistence.mapper.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * 服务端授权统一入口（ACL-01 / ADR-001~003）。
 * 总则：先要求有效身份 → 校验 TenantMember ACTIVE → 校验资源租户归属 → KB 资源再校验
 * KnowledgeBaseMember。OWNER/ADMIN 对租户所有 KB 有管理权；MEMBER 必须显式 KB 授权；
 * 角色与成员状态每次访问实时查库（FK 不构成授权保障），任何一层拒绝即拒绝。
 */
@Service
public class AccessControlService {
    public static final String ROLE_OWNER = "OWNER";
    public static final String ROLE_ADMIN = "ADMIN";
    public static final String ROLE_MEMBER = "MEMBER";
    public static final String KB_ADMIN = "KB_ADMIN";
    public static final String KB_EDITOR = "EDITOR";
    public static final String KB_VIEWER = "VIEWER";
    public static final String SYSTEM_ADMIN = "SYSTEM_ADMIN";

    private final UserMapper users;
    private final TenantMapper tenants;
    private final TenantMemberMapper tenantMembers;
    private final KnowledgeBaseMapper knowledgeBases;
    private final KnowledgeBaseMemberMapper kbMembers;
    private final DocumentMapper documents;
    private final AuditLogService auditLog;

    public AccessControlService(UserMapper users, TenantMapper tenants, TenantMemberMapper tenantMembers,
                                KnowledgeBaseMapper knowledgeBases, KnowledgeBaseMemberMapper kbMembers,
                                DocumentMapper documents, AuditLogService auditLog) {
        this.users = users;
        this.tenants = tenants;
        this.tenantMembers = tenantMembers;
        this.knowledgeBases = knowledgeBases;
        this.kbMembers = kbMembers;
        this.documents = documents;
        this.auditLog = auditLog;
    }

    public record TenantScope(TenantEntity tenant, TenantMemberEntity membership) {
        public String role() { return membership.getRole(); }
    }

    /** KB 访问结果：effectiveRole 为 OWNER/ADMIN（租户级直通）或 KB_ADMIN/EDITOR/VIEWER。 */
    public record KbScope(KnowledgeBaseEntity knowledgeBase, String effectiveRole) {}

    public UserEntity requireActiveUser(UUID userId) {
        UserEntity user = users.selectById(userId);
        if (user == null || user.getDeletedAt() != null || !"ACTIVE".equals(user.getStatus())) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED, "账号不可用或已被禁用");
        }
        return user;
    }

    public boolean isSystemAdmin(UserEntity user) {
        return user != null && SYSTEM_ADMIN.equals(user.getSystemRole());
    }

    public UserEntity requireSystemAdmin(UUID userId) {
        UserEntity user = requireActiveUser(userId);
        if (!isSystemAdmin(user)) {
            auditLog.recordDenied(userId, null, "SYSTEM_ADMIN_ACCESS_DENIED", "GLOBAL", null);
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "SYSTEM_ADMIN role required");
        }
        return user;
    }

    /** 租户存在且 ACTIVE、用户为其 ACTIVE 成员（任意角色）。 */
    @Transactional(readOnly = true)
    public TenantScope requireTenantMembership(UUID userId, UUID tenantId) {
        return requireTenantRole(userId, tenantId, ROLE_MEMBER);
    }

    /** 租户 ACTIVE 成员且角色不低于 minimum（OWNER>ADMIN>MEMBER）。 */
    @Transactional(readOnly = true)
    public TenantScope requireTenantRole(UUID userId, UUID tenantId, String minimum) {
        TenantEntity tenant = tenants.selectById(tenantId);
        if (tenant == null || tenant.getDeletedAt() != null || !"ACTIVE".equals(tenant.getStatus())) {
            if (tenant != null) {
                auditLog.recordDenied(userId, tenantId, "TENANT_ACCESS_DENIED", "TENANT", tenantId);
            }
            throw new BusinessException(ErrorCode.NOT_FOUND, "Tenant not found");
        }
        TenantMemberEntity membership = tenantMembers.selectOne(new LambdaQueryWrapper<TenantMemberEntity>()
                .eq(TenantMemberEntity::getTenantId, tenantId)
                .eq(TenantMemberEntity::getUserId, userId)
                .eq(TenantMemberEntity::getStatus, "ACTIVE"));
        if (membership == null) {
            // 非成员按 403 报告；对象存在与否不泄露（租户存在性对非成员不可见时用 404，见资源级方法）
            auditLog.recordDenied(userId, tenantId, "TENANT_ACCESS_DENIED", "TENANT", tenantId);
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "Active tenant membership is required");
        }
        if (roleRank(membership.getRole()) < roleRank(minimum)) {
            auditLog.recordDenied(userId, tenantId, "TENANT_ROLE_DENIED", "TENANT", tenantId);
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "Tenant role " + minimum + " or above is required");
        }
        return new TenantScope(tenant, membership);
    }

    /** KB 存在、属于该租户且 ACTIVE；否则 404（防枚举，资源对调用方不可见）。is_deleted 由 @TableLogic 自动过滤。 */
    @Transactional(readOnly = true)
    public KnowledgeBaseEntity requireKnowledgeBase(UUID kbId, UUID tenantId) {
        return requireKnowledgeBase(null, kbId, tenantId);
    }

    private KnowledgeBaseEntity requireKnowledgeBase(UUID userId, UUID kbId, UUID tenantId) {
        KnowledgeBaseEntity kb = knowledgeBases.selectById(kbId);
        if (kb == null || kb.getDeletedAt() != null || !"ACTIVE".equals(kb.getStatus()) || !tenantId.equals(kb.getTenantId())) {
            if (kb != null) {
                auditLog.recordDenied(userId, tenantId, "KB_SCOPE_DENIED", "KNOWLEDGE_BASE", kbId);
            }
            throw new BusinessException(ErrorCode.NOT_FOUND, "Knowledge base not found");
        }
        return kb;
    }

    /**
     * KB 级访问：先租户成员校验，再按租户角色直通（OWNER/ADMIN 全权）或 KB 显式授权。
     * minimum 取 KB_ADMIN/EDITOR/VIEWER 之一（rank: KB_ADMIN>EDITOR>VIEWER）。
     */
    @Transactional(readOnly = true)
    public KbScope requireKnowledgeBaseAccess(UUID userId, UUID tenantId, UUID kbId, String minimum) {
        TenantScope tenantScope = requireTenantMembership(userId, tenantId);
        KnowledgeBaseEntity kb = requireKnowledgeBase(userId, kbId, tenantId);
        if (roleRank(tenantScope.role()) >= roleRank(ROLE_ADMIN)) {
            return new KbScope(kb, KB_ADMIN);
        }
        KnowledgeBaseMemberEntity membership = kbMembers.selectOne(new LambdaQueryWrapper<KnowledgeBaseMemberEntity>()
                .eq(KnowledgeBaseMemberEntity::getKnowledgeBaseId, kbId)
                .eq(KnowledgeBaseMemberEntity::getUserId, userId)
                .eq(KnowledgeBaseMemberEntity::getStatus, "ACTIVE"));
        if (membership == null) {
            auditLog.recordDenied(userId, tenantId, "KB_ACCESS_DENIED", "KNOWLEDGE_BASE", kbId);
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "Knowledge base access is required");
        }
        if (kbRoleRank(membership.getRole()) < kbRoleRank(minimum)) {
            auditLog.recordDenied(userId, tenantId, "KB_ROLE_DENIED", "KNOWLEDGE_BASE", kbId);
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "Knowledge base role " + minimum + " or above is required");
        }
        return new KbScope(kb, membership.getRole());
    }

    /** 文档级访问：按文档所属 KB 校验（createVersion/activate 等只有 documentId 入参的端点使用）。 */
    @Transactional(readOnly = true)
    public DocumentEntity requireDocumentAccess(UUID userId, UUID tenantId, UUID documentId, String minimum) {
        DocumentEntity document = documents.selectById(documentId);
        if (document == null || document.getDeletedAt() != null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "Document not found");
        }
        requireKnowledgeBaseAccess(userId, tenantId, document.getKnowledgeBaseId(), minimum);
        return document;
    }

    public static int roleRank(String role) {
        return switch (role == null ? "" : role) {
            case ROLE_OWNER -> 3;
            case ROLE_ADMIN -> 2;
            case ROLE_MEMBER -> 1;
            default -> 0;
        };
    }

    public static int kbRoleRank(String role) {
        return switch (role == null ? "" : role) {
            case KB_ADMIN -> 3;
            case KB_EDITOR -> 2;
            case KB_VIEWER -> 1;
            default -> 0;
        };
    }
}
