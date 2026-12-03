package com.example.rag.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.example.rag.dto.*;
import com.example.rag.persistence.entity.ChatMessageEntity;
import com.example.rag.persistence.entity.ChatSessionEntity;
import com.example.rag.persistence.entity.CitationEntity;
import com.example.rag.persistence.mapper.ChatMessageMapper;
import com.example.rag.persistence.mapper.ChatSessionMapper;
import com.example.rag.persistence.mapper.CitationMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 会话、消息和引用的持久化。
 *
 * <p>身份边界（ADR-002/003）：tenantId/userId 从 JWT Principal 解析，授权统一走
 * {@link AccessControlService}（TenantMember ACTIVE、KB 归属与 KB 级角色实时查库校验）。</p>
 *
 * <p>消息只在完整生成后落一条 COMPLETED 的助手记录；STREAMING/部分答案/失败消息
 * 的持久化语义仍是 ADR-008 PENDING，本实现不自行补规则。用户消息在请求校验通过后
 * 立即落库，因此模型失败不会丢失提问。</p>
 */
@Service
public class ConversationService {

    public static final String SESSION_ACTIVE = "ACTIVE";
    public static final String SESSION_DELETED = "DELETED";
    public static final String ROLE_USER = "USER";
    public static final String ROLE_ASSISTANT = "ASSISTANT";
    public static final String MESSAGE_COMPLETED = "COMPLETED";

    private static final int TITLE_MAX = 255;
    private static final int TITLE_FROM_QUESTION_MAX = 50;
    private static final String DEFAULT_TITLE = "新会话";
    private static final int MODEL_NAME_MAX = 160;
    private static final int ERROR_CODE_MAX = 64;
    private static final int SOURCE_LOCATOR_MAX = 512;

    private final ChatSessionMapper sessions;
    private final ChatMessageMapper messages;
    private final CitationMapper citations;
    private final AccessControlService access;
    private final AuditLogService auditLog;

    public ConversationService(ChatSessionMapper sessions, ChatMessageMapper messages, CitationMapper citations,
                               AccessControlService access, AuditLogService auditLog) {
        this.sessions = sessions;
        this.messages = messages;
        this.citations = citations;
        this.access = access;
        this.auditLog = auditLog;
    }

    /** 引用落库草稿：ID 全部来自真实检索命中并经 MySQL 门禁校验。 */
    public record CitationDraft(UUID documentId, UUID documentVersionId, UUID chunkId,
                                String documentTitleSnapshot, String excerptSnapshot, String sourceLocator) {
    }

    @Transactional
    public ConversationResponse create(UUID userId, UUID tenantId, ConversationCreateRequest request) {
        access.requireKnowledgeBaseAccess(userId, tenantId, request.knowledgeBaseId(),
                AccessControlService.KB_VIEWER);
        LocalDateTime now = LocalDateTime.now();
        ChatSessionEntity session = new ChatSessionEntity();
        session.setId(UUID.randomUUID());
        session.setTenantId(tenantId);
        session.setUserId(userId);
        session.setKnowledgeBaseId(request.knowledgeBaseId());
        session.setTitle(normalizeTitle(request.title()));
        session.setStatus(SESSION_ACTIVE);
        session.setCreatedAt(now);
        session.setUpdatedAt(now);
        sessions.insert(session);
        return response(session);
    }

    @Transactional(readOnly = true)
    public ConversationPageResponse list(UUID userId, UUID tenantId, long page, long size) {
        access.requireTenantMembership(userId, tenantId);
        Page<ChatSessionEntity> result = sessions.selectPage(new Page<>(page, size),
                new LambdaQueryWrapper<ChatSessionEntity>()
                        .eq(ChatSessionEntity::getTenantId, tenantId)
                        .eq(ChatSessionEntity::getUserId, userId)
                        .isNull(ChatSessionEntity::getDeletedAt)
                        .ne(ChatSessionEntity::getStatus, "DELETED")
                        .orderByDesc(ChatSessionEntity::getUpdatedAt));
        List<ConversationResponse> items = new ArrayList<>(result.getRecords().size());
        for (ChatSessionEntity row : result.getRecords()) items.add(response(row));
        return new ConversationPageResponse(items, result.getTotal(), page, size);
    }

    @Transactional(readOnly = true)
    public ConversationDetailResponse detail(UUID sessionId, UUID userId, UUID tenantId) {
        ChatSessionEntity session = requireAccessible(sessionId, tenantId, userId);
        List<ChatMessageEntity> rows = messages.selectList(new LambdaQueryWrapper<ChatMessageEntity>()
                .eq(ChatMessageEntity::getSessionId, sessionId)
                .orderByAsc(ChatMessageEntity::getSequenceNo));
        Map<UUID, List<CitationEntity>> citationsByMessage = loadCitations(rows);
        List<ChatMessageResponse> items = new ArrayList<>(rows.size());
        for (ChatMessageEntity row : rows) {
            List<CitationResponse> cited = new ArrayList<>();
            for (CitationEntity citation : citationsByMessage.getOrDefault(row.getId(), List.of())) {
                cited.add(new CitationResponse(citation.getId(), citation.getRank(), citation.getDocumentId(),
                        citation.getDocumentVersionId(), citation.getChunkId(), citation.getDocumentTitleSnapshot(),
                        citation.getExcerptSnapshot(), citation.getSourceLocator()));
            }
            items.add(new ChatMessageResponse(row.getId(), row.getSequenceNo(), row.getRole(), row.getContent(),
                    row.getStatus(), row.getModelName(), row.getErrorCode(), row.getCreatedAt(),
                    row.getCompletedAt(), cited));
        }
        return new ConversationDetailResponse(session.getId(), session.getTenantId(), session.getUserId(),
                session.getKnowledgeBaseId(), session.getTitle(), session.getStatus(), session.getCreatedAt(),
                session.getUpdatedAt(), items);
    }

    /**
     * 逻辑删除会话（FR-CHAT-02）：写 status=DELETED + deleted_at，立即对查询/详情不可见。
     *
     * <p>鉴权与幂等：仅按 (id, tenantId, userId) 命中本人会话；不属于本人或跨租户一律 404，
     * 避免越权与资源枚举；命中本人但已删除则直接返回（幂等 204，不重复写审计）。</p>
     */
    @Transactional
    public void delete(UUID sessionId, UUID userId, UUID tenantId) {
        ChatSessionEntity session = sessions.selectOne(new LambdaQueryWrapper<ChatSessionEntity>()
                .eq(ChatSessionEntity::getId, sessionId)
                .eq(ChatSessionEntity::getTenantId, tenantId)
                .eq(ChatSessionEntity::getUserId, userId));
        if (session == null) {
            throw notFound("Conversation not found");
        }
        if (SESSION_DELETED.equals(session.getStatus()) || session.getDeletedAt() != null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        session.setStatus(SESSION_DELETED);
        session.setDeletedAt(now);
        session.setUpdatedAt(now);
        sessions.updateById(session);
        auditLog.record(userId, tenantId, "CHAT_SESSION_DELETE", "CHAT_SESSION", sessionId, java.util.Map.of());
    }

    /**
     * 会话改名（FR-CHAT-02）：标题 1..255，仅本人可见的 ACTIVE 会话可改。
     * 参数校验以 Controller 的 @Valid 为准，此处防御性 trim 并复用归属鉴权。
     */
    @Transactional
    public ConversationResponse rename(UUID sessionId, UUID userId, UUID tenantId, String title) {
        ChatSessionEntity session = requireAccessible(sessionId, tenantId, userId);
        String normalized = title == null ? "" : title.trim();
        if (normalized.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Title must not be blank");
        }
        session.setTitle(abbreviate(normalized, TITLE_MAX));
        touch(session, LocalDateTime.now());
        return response(session);
    }

    /**
     * 每次访问都重新校验当前身份：会话归属、ACTIVE TenantMember、KB 授权（VIEWER+）。
     * 任一不满足统一返回 404，避免向调用方泄露其他租户/用户是否拥有该会话。
     */
    @Transactional(readOnly = true)
    public ChatSessionEntity requireAccessible(UUID sessionId, UUID tenantId, UUID userId) {
        ChatSessionEntity session = sessions.selectById(sessionId);
        if (session == null || session.getDeletedAt() != null || !SESSION_ACTIVE.equals(session.getStatus())
                || !tenantId.equals(session.getTenantId()) || !userId.equals(session.getUserId())) {
            throw notFound("Conversation not found");
        }
        access.requireKnowledgeBaseAccess(userId, tenantId, session.getKnowledgeBaseId(),
                AccessControlService.KB_VIEWER);
        return session;
    }

    /** 用户提问先落库；会话行锁保证同一会话的 sequence_no 单调且唯一。 */
    @Transactional
    public ChatMessageEntity appendUserMessage(UUID sessionId, String content) {
        ChatSessionEntity session = lockSession(sessionId);
        LocalDateTime now = LocalDateTime.now();
        ChatMessageEntity message = new ChatMessageEntity();
        message.setId(UUID.randomUUID());
        message.setSessionId(sessionId);
        message.setSequenceNo(nextSequenceNo(sessionId));
        message.setRole(ROLE_USER);
        message.setContent(content);
        message.setStatus(MESSAGE_COMPLETED);
        message.setCreatedAt(now);
        message.setCompletedAt(now);
        messages.insert(message);
        // FR-CHAT-02：会话标题默认取首条问题前 50 字；仅在仍为默认标题时覆盖，尊重创建时显式指定的标题。
        if (DEFAULT_TITLE.equals(session.getTitle())) {
            session.setTitle(abbreviate(content.trim(), TITLE_FROM_QUESTION_MAX));
        }
        touch(session, now);
        return message;
    }

    /**
     * 完整生成结束后在同一事务内写助手消息与引用；失败时整体回滚，不会留下
     * “回答成功但没有引用/没有正文”的半成品。
     */
    @Transactional
    public ChatMessageEntity completeAssistantMessage(UUID sessionId, UUID assistantMessageId, String content,
                                                      String modelName, List<CitationDraft> citationDrafts) {
        ChatSessionEntity session = lockSession(sessionId);
        LocalDateTime now = LocalDateTime.now();
        ChatMessageEntity message = new ChatMessageEntity();
        message.setId(assistantMessageId);
        message.setSessionId(sessionId);
        message.setSequenceNo(nextSequenceNo(sessionId));
        message.setRole(ROLE_ASSISTANT);
        message.setContent(content == null ? "" : content);
        message.setStatus(MESSAGE_COMPLETED);
        message.setModelName(abbreviate(modelName, MODEL_NAME_MAX));
        message.setCreatedAt(now);
        message.setCompletedAt(now);
        messages.insert(message);
        if (citationDrafts != null) {
            int rank = 1;
            for (CitationDraft draft : citationDrafts) {
                CitationEntity citation = new CitationEntity();
                citation.setId(UUID.randomUUID());
                citation.setMessageId(assistantMessageId);
                citation.setRank(rank++);
                citation.setDocumentId(draft.documentId());
                citation.setDocumentVersionId(draft.documentVersionId());
                citation.setChunkId(draft.chunkId());
                citation.setDocumentTitleSnapshot(abbreviate(draft.documentTitleSnapshot(), TITLE_MAX));
                citation.setExcerptSnapshot(draft.excerptSnapshot());
                citation.setSourceLocator(abbreviate(draft.sourceLocator(), SOURCE_LOCATOR_MAX));
                citation.setCreatedAt(now);
                citations.insert(citation);
            }
        }
        touch(session, now);
        return message;
    }

    private Map<UUID, List<CitationEntity>> loadCitations(List<ChatMessageEntity> rows) {
        Map<UUID, List<CitationEntity>> result = new HashMap<>();
        List<UUID> ids = new ArrayList<>();
        for (ChatMessageEntity row : rows) {
            if (ROLE_ASSISTANT.equals(row.getRole())) ids.add(row.getId());
        }
        if (ids.isEmpty()) return result;
        for (CitationEntity citation : citations.selectList(new LambdaQueryWrapper<CitationEntity>()
                .in(CitationEntity::getMessageId, ids)
                .orderByAsc(CitationEntity::getRank))) {
            result.computeIfAbsent(citation.getMessageId(), key -> new ArrayList<>()).add(citation);
        }
        return result;
    }

    private ChatSessionEntity lockSession(UUID sessionId) {
        ChatSessionEntity session = sessions.selectOne(new LambdaQueryWrapper<ChatSessionEntity>()
                .eq(ChatSessionEntity::getId, sessionId).last("FOR UPDATE"));
        if (session == null || session.getDeletedAt() != null || !SESSION_ACTIVE.equals(session.getStatus())) {
            throw notFound("Conversation not found");
        }
        return session;
    }

    private long nextSequenceNo(UUID sessionId) {
        ChatMessageEntity last = messages.selectOne(new LambdaQueryWrapper<ChatMessageEntity>()
                .eq(ChatMessageEntity::getSessionId, sessionId)
                .orderByDesc(ChatMessageEntity::getSequenceNo)
                .last("LIMIT 1"));
        return last == null || last.getSequenceNo() == null ? 1L : last.getSequenceNo() + 1L;
    }

    private void touch(ChatSessionEntity session, LocalDateTime now) {
        session.setUpdatedAt(now);
        sessions.updateById(session);
    }

    private String normalizeTitle(String title) {
        if (title == null || title.isBlank()) return DEFAULT_TITLE;
        String trimmed = title.trim();
        return trimmed.length() <= TITLE_MAX ? trimmed : trimmed.substring(0, TITLE_MAX);
    }

    private String abbreviate(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }

    private ConversationResponse response(ChatSessionEntity session) {
        return new ConversationResponse(session.getId(), session.getTenantId(), session.getUserId(),
                session.getKnowledgeBaseId(), session.getTitle(), session.getStatus(), session.getCreatedAt(),
                session.getUpdatedAt());
    }

    private ResponseStatusException notFound(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }
}