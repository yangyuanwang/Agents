package com.example.rag;

import com.example.rag.persistence.entity.ChatSessionEntity;
import com.example.rag.persistence.mapper.ChatSessionMapper;
import com.example.rag.service.ConversationService;
import com.example.rag.support.IntegrationTestCleanup;
import com.example.rag.support.TestAuthSupport;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 会话生命周期集成测试（FR-CHAT-02）：删除、改名、标题默认取首问、幂等与越权。
 *
 * <p>只依赖真实 MySQL，不写 Qdrant 点、不调用模型；HTTP 层用 MockMvc + 真实 JWT 身份，
 * 标题默认规则通过注入 ConversationService 直接验证 appendUserMessage 的真实代码路径。
 * 夹具按独立 tag 前缀隔离，@BeforeEach 兜底清理残留、@AfterEach 精确清理自身数据。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class ConversationLifecycleIntegrationTest {

    private static final String TAG_PREFIX = "chat-life-it-";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.processing.enabled", () -> "false");
        registry.add("spring.ai.vectorstore.qdrant.initialize-schema", () -> "false");
        registry.add("spring.ai.openai.api-key", () -> "test-placeholder");
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired ConversationService conversations;
    @Autowired ChatSessionMapper sessions;

    UUID user, tenant, kb, otherUser, otherTenant;
    String tag;

    @BeforeEach
    void fixture() {
        IntegrationTestCleanup.cleanByPrefix(jdbc, TAG_PREFIX);
        tag = TAG_PREFIX + UUID.randomUUID();
        user = UUID.randomUUID();
        tenant = UUID.randomUUID();
        kb = UUID.randomUUID();
        otherUser = UUID.randomUUID();
        otherTenant = UUID.randomUUID();
        createUserTenantMembership(user, tenant, tag);
        createUserTenantMembership(otherUser, otherTenant, tag + "-other");
        jdbc.update("INSERT INTO knowledge_base (id,tenant_id,name,status,created_by,created_at,updated_at,is_deleted) "
                + "VALUES (?,?,?,?,?,NOW(3),NOW(3),0)", s(kb), s(tenant), tag, "ACTIVE", s(user));
        TestAuthSupport.useToken(user, tenant);
    }

    @AfterEach
    void cleanup() {
        TestAuthSupport.clear();
        jdbc.update("DELETE FROM chat_message WHERE session_id IN (SELECT id FROM chat_session WHERE tenant_id IN (?,?))",
                s(tenant), s(otherTenant));
        jdbc.update("DELETE FROM chat_session WHERE tenant_id IN (?,?)", s(tenant), s(otherTenant));
        jdbc.update("DELETE FROM audit_log WHERE tenant_id IN (?,?)", s(tenant), s(otherTenant));
        jdbc.update("DELETE FROM knowledge_base WHERE id=?", s(kb));
        jdbc.update("DELETE FROM tenant_member WHERE tenant_id IN (?,?)", s(tenant), s(otherTenant));
        jdbc.update("DELETE FROM tenant WHERE id IN (?,?)", s(tenant), s(otherTenant));
        jdbc.update("DELETE FROM `user` WHERE id IN (?,?)", s(user), s(otherUser));
    }

    @Test
    void deleteIsLogicalAndImmediatelyHidden() throws Exception {
        UUID conversationId = createConversation("会话A");

        mvc.perform(delete("/api/conversations/" + conversationId))
                .andExpect(status().isNoContent());

        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM chat_session WHERE id=? AND status='DELETED' AND deleted_at IS NOT NULL",
                Integer.class, s(conversationId)));
        mvc.perform(get("/api/conversations/" + conversationId)).andExpect(status().isNotFound());
        mvc.perform(get("/api/conversations"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));
    }

    @Test
    void deleteIsIdempotent() throws Exception {
        UUID conversationId = createConversation("会话B");
        mvc.perform(delete("/api/conversations/" + conversationId)).andExpect(status().isNoContent());
        mvc.perform(delete("/api/conversations/" + conversationId)).andExpect(status().isNoContent());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE action='CHAT_SESSION_DELETE' AND resource_id=?",
                Integer.class, s(conversationId)));
    }

    @Test
    void deleteByOtherUserOrTenantReturnsNotFound() throws Exception {
        UUID conversationId = createConversation("会话C");

        mvc.perform(delete("/api/conversations/" + conversationId)
                        .with(TestAuthSupport.bearer(otherUser, tenant)))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/conversations/" + conversationId)
                        .with(TestAuthSupport.bearer(otherUser, otherTenant)))
                .andExpect(status().isNotFound());
        // 越权失败不得改动会话状态
        assertEquals("ACTIVE", jdbc.queryForObject("SELECT status FROM chat_session WHERE id=?", String.class, s(conversationId)));
    }

    @Test
    void renameUpdatesTitleAndHonorsBoundary() throws Exception {
        UUID conversationId = createConversation("旧标题");

        mvc.perform(patch("/api/conversations/" + conversationId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("title", "新标题"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("新标题"));
        assertEquals("新标题", jdbc.queryForObject("SELECT title FROM chat_session WHERE id=?", String.class, s(conversationId)));

        mvc.perform(patch("/api/conversations/" + conversationId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("title", ""))))
                .andExpect(status().isBadRequest());
        String tooLong = "x".repeat(256);
        mvc.perform(patch("/api/conversations/" + conversationId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("title", tooLong))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void renameByIdOtherUserReturnsNotFound() throws Exception {
        UUID conversationId = createConversation("会话D");
        mvc.perform(patch("/api/conversations/" + conversationId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .with(TestAuthSupport.bearer(otherUser, tenant))
                        .content(json.writeValueAsString(Map.of("title", "篡改"))))
                .andExpect(status().isNotFound());
    }

    @Test
    void firstQuestionSetsDefaultTitleToFirstFiftyChars() {
        UUID conversationId = createConversationViaService();
        String question = "这是一段超过五十个字符的问题，用来验证会话标题默认取首条问题前五十个字符的规则是否生效abcdefghijklmnopqrstuvwxyz";

        conversations.appendUserMessage(conversationId, question);

        ChatSessionEntity updated = sessions.selectById(conversationId);
        assertNotNull(updated);
        assertEquals(question.substring(0, 50), updated.getTitle());
        // 首条消息落库后会话更新时间应被刷新
        assertNotNull(updated.getUpdatedAt());
    }

    @Test
    void explicitTitleIsNotOverriddenByFirstQuestion() {
        UUID conversationId = createConversationViaServiceWithTitle("自定义标题");
        conversations.appendUserMessage(conversationId, "第一句提问，不应覆盖用户显式指定的标题");
        assertEquals("自定义标题", sessions.selectById(conversationId).getTitle());
    }

    private UUID createConversation(String title) throws Exception {
        String body = json.writeValueAsString(Map.of("knowledgeBaseId", s(kb), "title", title));
        String response = mvc.perform(post("/api/conversations")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(json.readTree(response).get("id").asText());
    }

    private UUID createConversationViaService() {
        return createConversationViaServiceWithTitle(null);
    }

    private UUID createConversationViaServiceWithTitle(String title) {
        var request = new com.example.rag.dto.ConversationCreateRequest(kb, title);
        var response = conversations.create(user, tenant, request);
        return response.id();
    }

    private void createUserTenantMembership(UUID userId, UUID tenantId, String name) {
        jdbc.update("INSERT INTO `user` (id,username,email,password_hash,display_name,status,created_at,updated_at) "
                        + "VALUES (?,?,?,?,?,?,NOW(3),NOW(3))",
                s(userId), name, name + "@test.invalid", "test", name, "ACTIVE");
        jdbc.update("INSERT INTO tenant (id,name,status,created_at,updated_at) VALUES (?,?,?,NOW(3),NOW(3))",
                s(tenantId), name, "ACTIVE");
        jdbc.update("INSERT INTO tenant_member (id,tenant_id,user_id,role,status,joined_at,created_at,updated_at) "
                        + "VALUES (?,?,?,?,?,NOW(3),NOW(3),NOW(3))",
                s(UUID.randomUUID()), s(tenantId), s(userId), "OWNER", "ACTIVE");
    }

    private static String s(UUID value) {
        return value.toString();
    }
}
