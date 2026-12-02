package com.example.rag.service;

import com.example.rag.config.ProcessingProperties;
import com.example.rag.dto.ChatCitationEvent;
import com.example.rag.dto.ChatDeltaEvent;
import com.example.rag.dto.ChatDoneEvent;
import com.example.rag.dto.ChatErrorEvent;
import com.example.rag.dto.ChatMessageStartEvent;
import com.example.rag.dto.ChatStreamRequest;
import com.example.rag.dto.VectorSearchResult;
import com.example.rag.persistence.entity.ChatMessageEntity;
import com.example.rag.persistence.entity.ChatSessionEntity;
import com.example.rag.persistence.entity.ChunkEntity;
import com.example.rag.persistence.entity.DocumentEntity;
import com.example.rag.persistence.entity.DocumentVersionEntity;
import com.example.rag.persistence.entity.EmbeddingProfileEntity;
import com.example.rag.persistence.entity.KnowledgeBaseEntity;
import com.example.rag.persistence.mapper.ChunkMapper;
import com.example.rag.persistence.mapper.DocumentMapper;
import com.example.rag.persistence.mapper.DocumentVersionMapper;
import com.example.rag.service.processing.EmbeddingProfileService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Chat/RAG 流式生成。
 *
 * <p>链路：JWT Principal → 会话/KB 归属与 KB 授权校验 → 用户消息落库 → 当前 KB 的 ACTIVE Embedding Profile
 * → VectorService.searchKnowledgeBase（Qdrant filter 由服务端拼 tenant/KB/profile）→ RetrievalGate
 * 以 MySQL 复核 → 逐个切片再核对文档/版本/租户关系 → 组装提示词 → 当前 ChatModel 流式生成
 * → 完整生成后在同一事务写助手消息和 citation。</p>
 *
 * <p>SSE 事件名固定为 message_start / delta / citation / done / error（ADR-008）。字段是本实现
 * 对“已确认事件名”的最小补充，已写入契约文档；没有实现断线恢复、事件去重、取消、部分答案持久化，
 * 这些在 ADR-008 中仍是 PENDING。模型失败或客户端断开时不会落 COMPLETED 的助手消息，也不会
 * 伪造 done。</p>
 *
 * <p>安全边界（ADR-002/003）：tenantId/userId 来自 JWT Principal；授权经 AccessControlService
 * 实时校验 TenantMember 与 KB 成员角色。</p>
 */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    private static final int DEFAULT_TOP_K = 5;
    private static final int MAX_SOURCES = 10;
    private static final int MAX_CONTEXT_CHARS = 12_000;
    private static final int EXCERPT_MAX = 1_000;
    private static final int ERROR_MESSAGE_MAX = 500;
    private static final long SSE_TIMEOUT_MS = 300_000L;

    private static final String SYSTEM_PROMPT = """
            你是一个严谨的企业知识库助手。只能依据用户消息中给出的“参考资料”回答。
            规则：
            1. 不得编造参考资料中不存在的事实、数字、链接或文档名。
            2. 引用资料时使用方括号编号，例如 [1]、[2]，编号必须与资料编号一致。
            3. 如果参考资料不足以回答，直接说明“根据现有资料无法回答”，并指出缺少什么信息。
            4. 回答使用与用户问题相同的语言，简洁清晰。
            """;

    private final ConversationService conversations;
    private final AccessControlService access;
    private final VectorService vectors;
    private final EmbeddingProfileService profiles;
    private final ProcessingProperties processingProperties;
    private final ChunkMapper chunks;
    private final DocumentVersionMapper versions;
    private final DocumentMapper documents;
    private final ChatModel chatModel;
    private final TaskExecutor chatStreamExecutor;

    public ChatService(ConversationService conversations, AccessControlService access, VectorService vectors,
                       EmbeddingProfileService profiles, ProcessingProperties processingProperties,
                       ChunkMapper chunks, DocumentVersionMapper versions, DocumentMapper documents,
                       ChatModel chatModel, @Qualifier("chatStreamExecutor") TaskExecutor chatStreamExecutor) {
        this.conversations = conversations;
        this.access = access;
        this.vectors = vectors;
        this.profiles = profiles;
        this.processingProperties = processingProperties;
        this.chunks = chunks;
        this.versions = versions;
        this.documents = documents;
        this.chatModel = chatModel;
        this.chatStreamExecutor = chatStreamExecutor;
    }

    /**
     * 同步完成身份/资源校验和用户消息落库，再把生成放到后台线程。
     * 校验失败时返回普通 HTTP 错误（由 ApiExceptionHandler 统一成既有错误体），
     * 只有流开始后的失败才走 SSE error 事件。
     */
    public SseEmitter startStream(UUID userId, UUID tenantId, ChatStreamRequest request) {
        ChatSessionEntity session = conversations.requireAccessible(
                request.conversationId(), tenantId, userId);
        // Chat 需要 KB 访问授权（矩阵：检索/Chat VIEWER+，ACL-01）
        access.requireKnowledgeBaseAccess(userId, tenantId, session.getKnowledgeBaseId(),
                AccessControlService.KB_VIEWER);
        KnowledgeBaseEntity knowledgeBase = access.requireKnowledgeBase(session.getKnowledgeBaseId(), tenantId);
        ChatMessageEntity userMessage = conversations.appendUserMessage(session.getId(), request.message().trim());
        UUID assistantMessageId = UUID.randomUUID();

        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        StreamState state = new StreamState();
        emitter.onTimeout(() -> {
            log.info("SSE 超时，停止生成 conversationId={} messageId={}", session.getId(), assistantMessageId);
            state.clientGone.set(true);
            state.dispose();
            state.complete(emitter);
        });
        emitter.onError(error -> {
            log.info("SSE 连接异常，停止生成 conversationId={} messageId={}: {}",
                    session.getId(), assistantMessageId, error.getMessage());
            state.clientGone.set(true);
            state.dispose();
        });
        emitter.onCompletion(() -> {
            if (!state.completed.get()) {
                // 客户端在生成过程中断开：不写助手消息（部分答案持久化仍是 ADR-008 PENDING）。
                state.clientGone.set(true);
                state.dispose();
            }
        });

        int topK = request.topK() == null ? DEFAULT_TOP_K : request.topK();
        chatStreamExecutor.execute(() -> runStream(session, knowledgeBase, userMessage, assistantMessageId,
                request.message().trim(), topK, emitter, state));
        return emitter;
    }

    private void runStream(ChatSessionEntity session, KnowledgeBaseEntity knowledgeBase,
                           ChatMessageEntity userMessage, UUID assistantMessageId, String question, int topK,
                           SseEmitter emitter, StreamState state) {
        if (!send(emitter, state, "message_start",
                new ChatMessageStartEvent(assistantMessageId, session.getId(), ConversationService.ROLE_ASSISTANT))) {
            return;
        }

        List<Source> sources;
        PromptBuild prompt;
        try {
            sources = retrieve(session, knowledgeBase, question, topK);
            prompt = buildPrompt(question, sources);
        } catch (RuntimeException e) {
            log.error("RAG 检索失败 conversationId={} messageId={}", session.getId(), assistantMessageId, e);
            fail(emitter, state, assistantMessageId, "RETRIEVAL_FAILED",
                    "检索失败：" + safeMessage(e));
            return;
        }

        for (int i = 0; i < prompt.sources().size(); i++) {
            Source source = prompt.sources().get(i);
            if (!send(emitter, state, "citation", new ChatCitationEvent(assistantMessageId, i + 1,
                    source.documentId(), source.documentVersionId(), source.chunkId(), source.score(),
                    source.title(), source.excerpt(), source.locator()))) {
                return;
            }
        }

        streamModel(session.getId(), assistantMessageId, prompt.sources(), prompt.userPrompt(), emitter, state);
    }

    /**
     * 检索复用 VectorService.searchKnowledgeBase：租户/KB/Embedding Profile 过滤在 Qdrant 端，
     * 之后由 RetrievalGate 回 MySQL 复核索引、版本和删除状态。这里再做一次文档/版本归属校验，
     * 确保 citation 只包含当前租户、当前 KB、当前可用版本的切片。
     */
    private List<Source> retrieve(ChatSessionEntity session, KnowledgeBaseEntity knowledgeBase,
                                  String question, int topK) {
        EmbeddingProfileEntity profile = profiles.peekActive(knowledgeBase.getId());
        if (profile == null) {
            log.info("知识库 {} 没有 ACTIVE embedding profile，本次不做向量检索", knowledgeBase.getId());
            return List.of();
        }
        String configuredCollection = processingProperties.getProfile().getCollectionName();
        if (!configuredCollection.equals(profile.getCollectionName())) {
            throw new IllegalStateException("Embedding profile " + profile.getId() + " expects collection "
                    + profile.getCollectionName() + " but the configured VectorStore writes " + configuredCollection
                    + "; multi-collection routing is not implemented (ADR-007 PENDING)");
        }
        List<VectorSearchResult> hits = vectors.searchKnowledgeBase(question, session.getTenantId().toString(),
                knowledgeBase.getId().toString(), profile.getId().toString(), topK);
        List<Source> result = new ArrayList<>(Math.min(hits.size(), MAX_SOURCES));
        for (VectorSearchResult hit : hits) {
            Source source = resolveSource(hit, session, knowledgeBase);
            if (source != null) {
                result.add(source);
                if (result.size() >= MAX_SOURCES) break;
            }
        }
        return result;
    }

    private Source resolveSource(VectorSearchResult hit, ChatSessionEntity session, KnowledgeBaseEntity knowledgeBase) {
        Map<String, Object> metadata = hit.metadata();
        UUID chunkId = uuid(metadata, "chunkId");
        if (chunkId == null) {
            // 早期 /api/vector/add 的演示片段没有切片归属，不能作为可审计引用。
            return null;
        }
        UUID expectedVersionId = uuid(metadata, "documentVersionId");
        UUID expectedDocumentId = uuid(metadata, "documentId");

        ChunkEntity chunk = chunks.selectById(chunkId);
        if (chunk == null) return null;
        DocumentVersionEntity version = versions.selectById(chunk.getDocumentVersionId());
        if (version == null) return null;
        DocumentEntity document = documents.selectById(version.getDocumentId());
        if (document == null) return null;

        if (document.getDeletedAt() != null || "DELETED".equals(document.getStatus())) return null;
        if (!session.getTenantId().equals(document.getTenantId())) return null;
        if (!knowledgeBase.getId().equals(document.getKnowledgeBaseId())) return null;
        if (!session.getTenantId().equals(version.getTenantId())) return null;
        if (version.getStatus() == null || "DELETED".equals(version.getStatus())
                || "CANCELLED".equals(version.getStatus())) return null;
        if (document.getActiveVersionId() != null && !document.getActiveVersionId().equals(version.getId())) return null;
        if (expectedVersionId != null && !expectedVersionId.equals(version.getId())) return null;
        if (expectedDocumentId != null && !expectedDocumentId.equals(document.getId())) return null;

        String content = chunk.getContent();
        if (content == null || content.isBlank()) content = hit.content();
        if (content == null || content.isBlank()) return null;

        String title = document.getDisplayName();
        if (title == null || title.isBlank()) title = "未命名文档";
        String locator = "versionNo=" + version.getVersionNo() + "; chunkIndex=" + chunk.getChunkIndex();
        String excerpt = content.length() <= EXCERPT_MAX ? content : content.substring(0, EXCERPT_MAX);
        return new Source(document.getId(), version.getId(), chunk.getId(), hit.score(), title, content, excerpt, locator);
    }

    /** 引用编号与提示词里的编号一致；超长上下文按资料顺序截断，未进入提示词的资料不会发 citation。 */
    private PromptBuild buildPrompt(String question, List<Source> sources) {
        StringBuilder userPrompt = new StringBuilder();
        userPrompt.append("用户问题：\n").append(question).append("\n\n可用参考资料：\n");
        List<Source> used = new ArrayList<>();
        int usedChars = 0;
        for (Source source : sources) {
            int rank = used.size() + 1;
            String header = "[" + rank + "] 文档《" + source.title() + "》，定位：" + source.locator() + "\n";
            int remaining = MAX_CONTEXT_CHARS - usedChars - header.length();
            if (remaining <= 0) break;
            String body = source.content();
            if (body.length() > remaining) body = body.substring(0, remaining);
            userPrompt.append(header).append(body).append("\n\n");
            usedChars += header.length() + body.length() + 2;
            used.add(source);
        }
        if (used.isEmpty()) {
            userPrompt.append("（本次检索没有命中任何可用切片）\n\n");
        }
        userPrompt.append("请按系统要求回答，并用 [编号] 标注引用来源。");
        return new PromptBuild(used, userPrompt.toString());
    }

    private void streamModel(UUID sessionId, UUID assistantMessageId, List<Source> usedSources,
                             String userPrompt, SseEmitter emitter, StreamState state) {
        Prompt prompt = new Prompt(List.of(new SystemMessage(SYSTEM_PROMPT), new UserMessage(userPrompt)));
        StringBuilder answer = new StringBuilder();
        Flux<ChatResponse> stream;
        try {
            stream = chatModel.stream(prompt);
        } catch (RuntimeException e) {
            log.error("模型调用未启动 sessionId={} messageId={}", sessionId, assistantMessageId, e);
            fail(emitter, state, assistantMessageId, "MODEL_FAILED", "模型调用失败：" + safeMessage(e));
            return;
        }

        Disposable subscription = stream.subscribe(
                response -> {
                    String text = textOf(response);
                    if (text == null || text.isEmpty()) return;
                    if (state.clientGone.get()) return;
                    answer.append(text);
                    if (!send(emitter, state, "delta", new ChatDeltaEvent(assistantMessageId, text))) {
                        state.dispose();
                    }
                },
                error -> {
                    log.error("模型流式生成失败 sessionId={} messageId={}", sessionId, assistantMessageId, error);
                    fail(emitter, state, assistantMessageId, "MODEL_FAILED", "模型生成失败：" + safeMessage(error));
                },
                () -> {
                    if (!state.terminal.compareAndSet(false, true)) return;
                    if (state.clientGone.get()) {
                        state.complete(emitter);
                        return;
                    }
                    String content = answer.toString();
                    if (content.isBlank()) {
                        send(emitter, state, "error", new ChatErrorEvent(assistantMessageId, "MODEL_FAILED",
                                "模型没有返回任何内容"));
                        state.complete(emitter);
                        return;
                    }
                    try {
                        List<ConversationService.CitationDraft> drafts = new ArrayList<>(usedSources.size());
                        for (Source source : usedSources) {
                            drafts.add(new ConversationService.CitationDraft(source.documentId(),
                                    source.documentVersionId(), source.chunkId(), source.title(),
                                    source.excerpt(), source.locator()));
                        }
                        conversations.completeAssistantMessage(sessionId, assistantMessageId, content,
                                modelName(), drafts);
                    } catch (RuntimeException e) {
                        log.error("助手消息持久化失败 sessionId={} messageId={}", sessionId, assistantMessageId, e);
                        // onComplete 已置 terminal，不能再走 fail 的 CAS；直接发 error 并结束。
                        send(emitter, state, "error", new ChatErrorEvent(assistantMessageId, "PERSIST_FAILED",
                                "回答已生成但持久化失败，未保存助手消息：" + safeMessage(e)));
                        state.complete(emitter);
                        return;
                    }
                    send(emitter, state, "done", new ChatDoneEvent(assistantMessageId,
                            ConversationService.MESSAGE_COMPLETED));
                    state.complete(emitter);
                });
        state.subscription.set(subscription);
        if (state.clientGone.get()) subscription.dispose();
    }

    private boolean send(SseEmitter emitter, StreamState state, String event, Object data) {
        if (state.clientGone.get() || state.completed.get()) return false;
        try {
            emitter.send(SseEmitter.event().name(event).data(data, MediaType.APPLICATION_JSON));
            return true;
        } catch (IOException | IllegalStateException e) {
            log.info("SSE 发送失败（客户端可能已断开）event={}: {}", event, e.getMessage());
            state.clientGone.set(true);
            state.dispose();
            return false;
        }
    }

    private void fail(SseEmitter emitter, StreamState state, UUID messageId, String code, String message) {
        if (!state.terminal.compareAndSet(false, true)) return;
        state.dispose();
        if (!state.clientGone.get()) {
            send(emitter, state, "error", new ChatErrorEvent(messageId, code, message));
        }
        state.complete(emitter);
    }

    private String textOf(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) return null;
        return response.getResult().getOutput().getText();
    }

    private String modelName() {
        try {
            ChatOptions options = chatModel.getDefaultOptions();
            return options == null ? null : options.getModel();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private UUID uuid(Map<String, Object> metadata, String key) {
        if (metadata == null) return null;
        Object value = metadata.get(key);
        if (value == null) return null;
        try {
            return UUID.fromString(value.toString());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private String safeMessage(Throwable throwable) {
        if (throwable == null) return "未知错误";
        String message = throwable.getMessage();
        if (message == null || message.isBlank()) message = throwable.getClass().getSimpleName();
        return message.length() <= ERROR_MESSAGE_MAX ? message : message.substring(0, ERROR_MESSAGE_MAX);
    }

    private record Source(UUID documentId, UUID documentVersionId, UUID chunkId, double score,
                          String title, String content, String excerpt, String locator) {
    }

    private record PromptBuild(List<Source> sources, String userPrompt) {
    }

    private static final class StreamState {
        private final AtomicBoolean clientGone = new AtomicBoolean();
        private final AtomicBoolean terminal = new AtomicBoolean();
        private final AtomicBoolean completed = new AtomicBoolean();
        private final AtomicReference<Disposable> subscription = new AtomicReference<>();

        private void dispose() {
            Disposable disposable = subscription.get();
            if (disposable != null) disposable.dispose();
        }

        private void complete(SseEmitter emitter) {
            if (!completed.compareAndSet(false, true)) return;
            try {
                emitter.complete();
            } catch (RuntimeException ignored) {
                // 连接已被容器关闭时忽略。
            }
        }
    }
}