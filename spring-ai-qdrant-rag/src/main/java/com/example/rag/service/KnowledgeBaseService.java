package com.example.rag.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.example.rag.dto.*;
import com.example.rag.persistence.entity.KnowledgeBaseEntity;
import com.example.rag.persistence.entity.KnowledgeBaseMemberEntity;
import com.example.rag.persistence.mapper.KnowledgeBaseMapper;
import com.example.rag.persistence.mapper.KnowledgeBaseMemberMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 知识库管理。身份与授权（ADR-002/003、DR-07）：
 * tenantId/createdBy 从 JWT Principal 解析；创建需租户 OWNER/ADMIN，创建者自动成为 KB_ADMIN；
 * 列表对 OWNER/ADMIN 返回全租户 KB，对 MEMBER 仅返回显式授权的 KB；
 * 读取需 KB VIEWER+，更新/删除需 KB_ADMIN（或租户 OWNER/ADMIN 直通）。
 */
@Service
public class KnowledgeBaseService {
    private final KnowledgeBaseMapper mapper;
    private final KnowledgeBaseMemberMapper memberMapper;
    private final AccessControlService access;
    private final AuditLogService auditLog;

    public KnowledgeBaseService(KnowledgeBaseMapper mapper, KnowledgeBaseMemberMapper memberMapper,
                                AccessControlService access, AuditLogService auditLog) {
        this.mapper = mapper;
        this.memberMapper = memberMapper;
        this.access = access;
        this.auditLog = auditLog;
    }

    @Transactional
    public KnowledgeBaseResponse create(UUID userId, UUID tenantId, KnowledgeBaseCreateRequest request) {
        access.requireTenantRole(userId, tenantId, AccessControlService.ROLE_ADMIN);
        LocalDateTime now=LocalDateTime.now(); KnowledgeBaseEntity e=new KnowledgeBaseEntity();
        e.setId(UUID.randomUUID()); e.setTenantId(tenantId); e.setCreatedBy(userId);
        e.setName(request.name()); e.setDescription(request.description()); e.setStatus("ACTIVE");
        e.setCreatedAt(now); e.setUpdatedAt(now); e.setIsDeleted(0); mapper.insert(e);
        // DR-07：KB 创建者默认 KB_ADMIN
        KnowledgeBaseMemberEntity member = new KnowledgeBaseMemberEntity();
        member.setId(UUID.randomUUID());
        member.setTenantId(tenantId);
        member.setKnowledgeBaseId(e.getId());
        member.setUserId(userId);
        member.setRole(AccessControlService.KB_ADMIN);
        member.setStatus("ACTIVE");
        member.setCreatedBy(userId);
        member.setCreatedAt(now);
        member.setUpdatedAt(now);
        memberMapper.insert(member);
        auditLog.record(userId, tenantId, "KB_CREATED", "KNOWLEDGE_BASE", e.getId(),
                java.util.Map.of("creatorRole", AccessControlService.KB_ADMIN));
        return response(e);
    }
    @Transactional(readOnly=true)
    public KnowledgeBasePageResponse list(UUID userId, UUID tenantId, long page, long size) {
        AccessControlService.TenantScope scope = access.requireTenantMembership(userId, tenantId);
        boolean tenantWide = AccessControlService.roleRank(scope.role()) >= AccessControlService.roleRank(AccessControlService.ROLE_ADMIN);
        Page<KnowledgeBaseEntity> p;
        if (tenantWide) {
            p = mapper.selectPage(new Page<>(page,size), new LambdaQueryWrapper<KnowledgeBaseEntity>()
                    .eq(KnowledgeBaseEntity::getTenantId,tenantId).orderByDesc(KnowledgeBaseEntity::getUpdatedAt));
        } else {
            // MEMBER 只能看见显式授权的 KB（ACL-01）
            List<UUID> authorizedIds = memberMapper.selectList(new LambdaQueryWrapper<KnowledgeBaseMemberEntity>()
                            .eq(KnowledgeBaseMemberEntity::getTenantId, tenantId)
                            .eq(KnowledgeBaseMemberEntity::getUserId, userId)
                            .eq(KnowledgeBaseMemberEntity::getStatus, "ACTIVE"))
                    .stream().map(KnowledgeBaseMemberEntity::getKnowledgeBaseId).toList();
            if (authorizedIds.isEmpty()) {
                return new KnowledgeBasePageResponse(List.of(), 0, page, size);
            }
            p = mapper.selectPage(new Page<>(page,size), new LambdaQueryWrapper<KnowledgeBaseEntity>()
                    .eq(KnowledgeBaseEntity::getTenantId,tenantId)
                    .in(KnowledgeBaseEntity::getId,authorizedIds)
                    .orderByDesc(KnowledgeBaseEntity::getUpdatedAt));
        }
        return new KnowledgeBasePageResponse(p.getRecords().stream().map(this::response).toList(),p.getTotal(),page,size);
    }
    @Transactional(readOnly=true)
    public KnowledgeBaseResponse get(UUID userId, UUID tenantId, UUID id) {
        access.requireKnowledgeBaseAccess(userId, tenantId, id, AccessControlService.KB_VIEWER);
        return response(require(id));
    }
    @Transactional
    public KnowledgeBaseResponse update(UUID userId, UUID tenantId, UUID id, KnowledgeBaseUpdateRequest req) {
        access.requireKnowledgeBaseAccess(userId, tenantId, id, AccessControlService.KB_ADMIN);
        KnowledgeBaseEntity e=require(id); e.setName(req.name());e.setDescription(req.description());e.setUpdatedAt(LocalDateTime.now());
        mapper.updateById(e);
        auditLog.record(userId, tenantId, "KB_UPDATED", "KNOWLEDGE_BASE", id, java.util.Map.of());
        return response(e);
    }
    @Transactional
    public void delete(UUID userId, UUID tenantId, UUID id) {
        access.requireKnowledgeBaseAccess(userId, tenantId, id, AccessControlService.KB_ADMIN);
        require(id); LocalDateTime now=LocalDateTime.now();
        mapper.update(null,new LambdaUpdateWrapper<KnowledgeBaseEntity>().eq(KnowledgeBaseEntity::getId,id)
                .set(KnowledgeBaseEntity::getIsDeleted,1).set(KnowledgeBaseEntity::getDeletedAt,now)
                .set(KnowledgeBaseEntity::getUpdatedAt,now));
        auditLog.record(userId, tenantId, "KB_DELETED", "KNOWLEDGE_BASE", id, java.util.Map.of()); }
    private KnowledgeBaseEntity require(UUID id) { KnowledgeBaseEntity e=mapper.selectById(id);if(e==null)throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Knowledge base not found");return e; }
    private KnowledgeBaseResponse response(KnowledgeBaseEntity e) { return new KnowledgeBaseResponse(e.getId(),e.getTenantId(),e.getName(),e.getDescription(),e.getStatus(),e.getCreatedBy(),e.getCreatedAt(),e.getUpdatedAt()); }
}
