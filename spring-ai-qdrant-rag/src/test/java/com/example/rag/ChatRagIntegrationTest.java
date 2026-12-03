package com.example.rag;

import com.example.rag.persistence.entity.EmbeddingProfileEntity;
import com.example.rag.service.VectorService;
import com.example.rag.support.IntegrationTestCleanup;
import com.example.rag.support.TestAuthSupport;
import com.example.rag.service.processing.EmbeddingProfileService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Chat/RAG 真实链路测试：真实 MySQL + 真实 Qdrant + 已配置的 Ollama embedding/chat。
 *
 * <p>测试自建独立 tenant/user/KB/document/version/chunk，只删除自己创建的这些行和
 * 自己写入的单个 Qdrant point；不触碰其他业务数据。需要 Ollama 已拉取
 * spring.ai.ollama.chat.options.model（默认取 qwen2.5:0.5b，可用 OLLAMA_CHAT_MODEL 覆盖）。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class ChatRagIntegrationTest {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.ai.openai.api-key", () -> "test-placeholder");
        registry.add("app.processing.enabled", () -> "false");
        registry.add("spring.ai.vectorstore.qdrant.initialize-schema", () -> "false");
        registry.add("spring.ai.ollama.chat.options.model",
                () -> System.getenv().getOrDefault("OLLAMA_CHAT_MODEL", "qwen2.5:0.5b"));
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired VectorStore vectorStore;
    @Autowired VectorService vectors;
    @Autowired EmbeddingProfileService profiles;
    @Value("${spring.ai.ollama.chat.options.model}") String chatModelName;

    String tag;
    UUID user, tenant, kb, otherUser, otherTenant;
    UUID file, document, version, chunk, version2;
    UUID conversationId;
    String question;
    EmbeddingProfileEntity profile;
    boolean pointWritten;

    @BeforeEach
    void fixture() {
        // 兜底清理上次进程被杀死时残留的同前缀夹具，再创建本次夹具
        IntegrationTestCleanup.cleanByPrefix(jdbc, "chat-rag-it-");
        tag = "chat-rag-it-" + UUID.randomUUID();
        user = UUID.randomUUID();
        tenant = UUID.randomUUID();
        kb = UUID.randomUUID();
        otherUser = UUID.randomUUID();
        otherTenant = UUID.randomUUID();
        createUserTenantMembership(user, tenant, tag);
        createUserTenantMembership(otherUser, otherTenant, tag + "-other");
        jdbc.update("INSERT INTO knowledge_base (id,tenant_id,name,status,created_by,created_at,updated_at,is_deleted) "
                + "VALUES (?,?,?,?,?,NOW(3),NOW(3),0)", str(kb), str(tenant), tag, "ACTIVE", str(user));

        file = UUID.randomUUID();
        document = UUID.randomUUID();
        version = UUID.randomUUID();
        chunk = UUID.randomUUID();
        question = "What is the launch code in " + tag + "?";
        String content = tag + " is the private launch document. The launch code is 8842. "
                + "Only this knowledge base may answer the question.";
        jdbc.update("INSERT INTO file_object (id,tenant_id,storage_key,sha256,byte_size,media_type,storage_status,created_at,updated_at) "
                        + "VALUES (?,?,?,UNHEX(SHA2(?,256)),?,?,?,NOW(3),NOW(3))",
                str(file), str(tenant), tag + "/file", tag, 12L, "text/plain", "AVAILABLE");
        jdbc.update("INSERT INTO document (id,tenant_id,knowledge_base_id,display_name,status,created_by,created_at,updated_at) "
                        + "VALUES (?,?,?,?,?,?,NOW(3),NOW(3))",
                str(document), str(tenant), str(kb), tag + " document", "ACTIVE", str(user));
        jdbc.update("INSERT INTO document_version (id,document_id,version_no,tenant_id,source_file_id,source_sha256,media_type,byte_size,"
                        + "original_filename,status,activated_at,created_by,created_at) "
                        + "VALUES (?,?,?,?,?,UNHEX(SHA2(?,256)),?,?,?,?,NOW(3),?,NOW(3))",
                str(version), str(document), 1, str(tenant), str(file), tag, "text/plain", 12L,
                "launch.txt", "COMPLETED", str(user));
        // DR-12：检索只命中活动版本，fixture 版本必须先激活（版本行先于活动指针写入以满足 FK）
        jdbc.update("UPDATE document SET active_version_id=? WHERE id=?", str(version), str(document));
        jdbc.update("INSERT INTO chunk (id,document_version_id,chunk_index,content,content_sha256,token_count,created_at) "
                        + "VALUES (?,?,?,?,UNHEX(SHA2(?,256)),?,NOW(3))",
                str(chunk), str(version), 0, content, content, Math.max(1, content.length() / 4));

        profile = profiles.requireForKnowledgeBase(kb);
        jdbc.update("INSERT INTO chunk_vector (chunk_id,embedding_profile_id,index_status,last_indexed_at,created_at,updated_at) "
                        + "VALUES (?,?,?,NOW(3),NOW(3),NOW(3))",
                str(chunk), str(profile.getId()), "INDEXED");
        vectorStore.add(List.of(Document.builder().id(str(chunk)).text(content).metadata(payload(content)).build()));
        pointWritten = true;
        TestAuthSupport.useToken(user, tenant);
    }

    @AfterEach
    void cleanup() {
        TestAuthSupport.clear();
        if (pointWritten) {
            try {
                vectorStore.delete(List.of(str(chunk)));
            } catch (RuntimeException ignored) {
                // 测试清理不应掩盖断言失败；point id 是本次随机 UUID，不会误删其他数据。
            }
        }
        if (tenant != null) {
            jdbc.update("DELETE c FROM citation c JOIN chat_message m ON m.id=c.message_id "
                    + "JOIN chat_session s ON s.id=m.session_id WHERE s.tenant_id=?", str(tenant));
            jdbc.update("DELETE m FROM chat_message m JOIN chat_session s ON s.id=m.session_id WHERE s.tenant_id=?", str(tenant));
            jdbc.update("DELETE FROM chat_session WHERE tenant_id=?", str(tenant));
        }
        if (version2 != null) {
            jdbc.update("DELETE FROM document_version WHERE id=?", str(version2));
        }
        // fixture 把 version 设为活动版本（DR-12 语义），清理时先清活动指针再删版本行
        if (document != null) jdbc.update("UPDATE document SET active_version_id=NULL WHERE id=?", str(document));
        if (chunk != null) jdbc.update("DELETE FROM chunk_vector WHERE chunk_id=?", str(chunk));
        if (chunk != null) jdbc.update("DELETE FROM chunk WHERE id=?", str(chunk));
        if (version != null) jdbc.update("DELETE FROM document_version WHERE id=?", str(version));
        if (document != null) jdbc.update("DELETE FROM document WHERE id=?", str(document));
        if (file != null) jdbc.update("DELETE FROM file_object WHERE id=?", str(file));
        if (kb != null) jdbc.update("DELETE FROM knowledge_base WHERE id=?", str(kb));
        // 越权/401 用例会写 audit_log（recordDenied），audit_log.tenant_id 有外键指向 tenant，须先于 tenant 清理。
        if (tenant != null) jdbc.update("DELETE FROM audit_log WHERE tenant_id=?", str(tenant));
        if (tenant != null) jdbc.update("DELETE FROM tenant_member WHERE tenant_id=?", str(tenant));
        if (tenant != null) jdbc.update("DELETE FROM tenant WHERE id=?", str(tenant));
        if (user != null) jdbc.update("DELETE FROM `user` WHERE id=?", str(user));
        if (otherTenant != null) jdbc.update("DELETE FROM audit_log WHERE tenant_id=?", str(otherTenant));
        if (otherTenant != null) jdbc.update("DELETE FROM tenant_member WHERE tenant_id=?", str(otherTenant));
        if (otherTenant != null) jdbc.update("DELETE FROM tenant WHERE id=?", str(otherTenant));
        if (otherUser != null) jdbc.update("DELETE FROM `user` WHERE id=?", str(otherUser));
    }

    @Test
    void realChatStreamPersistsMessagesAndCitationsAndHonorsRetrievalGates() throws Exception {
        // 1. 创建会话：真实写 chat_session（身份来自 JWT Principal）
        String createBody = json.writeValueAsString(Map.of(
                "knowledgeBaseId", str(kb), "title", tag + " conversation"));
        MvcResult created = mvc.perform(post("/api/conversations").contentType(MediaType.APPLICATION_JSON).content(createBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.tenantId").value(str(tenant)))
                .andExpect(jsonPath("$.userId").value(str(user)))
                .andExpect(jsonPath("$.knowledgeBaseId").value(str(kb)))
                .andReturn();
        conversationId = UUID.fromString(json.readTree(created.getResponse().getContentAsString()).get("id").asText());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM chat_session WHERE id=?", Integer.class, str(conversationId)));

        // 2. 列表包含刚创建的会话
        mvc.perform(get("/api/conversations").param("page", "1").param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(str(conversationId)));

        // 3. 真实 SSE：message_start -> citation* -> delta* -> done
        String streamBody = json.writeValueAsString(Map.of(
                "conversationId", str(conversationId), "message", question, "topK", 5));
        MvcResult pending = mvc.perform(post("/api/chat/stream")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM_VALUE)
                        .content(streamBody))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted())
                .andReturn();
        pending.getAsyncResult(180_000);
        MvcResult completed = mvc.perform(asyncDispatch(pending)).andExpect(status().isOk()).andReturn();
        String body = completed.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(completed.getResponse().getContentType().contains("text/event-stream"));
        List<Sse> events = parseSse(body);

        assertEquals("message_start", events.get(0).event());
        assertEquals("ASSISTANT", events.get(0).data().get("role").asText());
        String assistantId = events.get(0).data().get("messageId").asText();
        long citations = events.stream().filter(e -> e.event().equals("citation")).count();
        assertTrue(citations >= 1, "real retrieval must emit citation");
        assertTrue(events.stream().anyMatch(e -> e.event().equals("delta")));
        assertEquals("done", events.get(events.size() - 1).event());
        assertEquals("COMPLETED", events.get(events.size() - 1).data().get("status").asText());
        assertTrue(events.stream().noneMatch(e -> e.event().equals("error")));

        Sse citation = events.stream().filter(e -> e.event().equals("citation")).findFirst().orElseThrow();
        assertEquals(str(chunk), citation.data().get("chunkId").asText());
        assertEquals(str(document), citation.data().get("documentId").asText());
        assertEquals(str(version), citation.data().get("documentVersionId").asText());
        assertEquals(tag + " document", citation.data().get("documentTitleSnapshot").asText());
        assertTrue(citation.data().get("score").asDouble() > 0);

        String answer = String.join("", events.stream().filter(e -> e.event().equals("delta"))
                .map(e -> e.data().get("delta").asText()).toList());
        assertFalse(answer.isBlank());

        // 4. MySQL 与 SSE 一致：用户消息 + COMPLETED 助手消息 + citation 快照
        List<Map<String, Object>> messages = jdbc.queryForList(
                "SELECT id,sequence_no,role,content,status,model_name FROM chat_message WHERE session_id=? ORDER BY sequence_no",
                str(conversationId));
        assertEquals(2, messages.size());
        assertEquals("USER", messages.get(0).get("role"));
        assertEquals(question, messages.get(0).get("content"));
        assertEquals("ASSISTANT", messages.get(1).get("role"));
        assertEquals(answer, messages.get(1).get("content"));
        assertEquals("COMPLETED", messages.get(1).get("status"));
        assertEquals(chatModelName, messages.get(1).get("model_name"));
        assertEquals(assistantId, messages.get(1).get("id").toString());

        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT c.`rank`,c.document_id,c.document_version_id,c.chunk_id,c.document_title_snapshot,c.excerpt_snapshot "
                        + "FROM citation c WHERE c.message_id=? ORDER BY c.`rank`", assistantId);
        assertEquals(citations, rows.size());
        assertEquals(str(document), rows.get(0).get("document_id"));
        assertEquals(str(version), rows.get(0).get("document_version_id"));
        assertEquals(str(chunk), rows.get(0).get("chunk_id"));
        assertTrue(rows.get(0).get("excerpt_snapshot").toString().contains("8842"));

        // 5. 详情接口返回同样的消息与引用（不含 SSE 的 score，因为表没有该列）
        mvc.perform(get("/api/conversations/" + conversationId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(2))
                .andExpect(jsonPath("$.messages[0].role").value("USER"))
                .andExpect(jsonPath("$.messages[1].role").value("ASSISTANT"))
                .andExpect(jsonPath("$.messages[1].citations.length()").value((int) citations))
                .andExpect(jsonPath("$.messages[1].citations[0].chunkId").value(str(chunk)));

        // 6. 越权/不存在资源：其他用户（另一租户身份）与不存在的资源统一 404
        String otherToken = TestAuthSupport.tokenFor(otherUser, otherTenant);
        mvc.perform(get("/api/conversations/" + conversationId).header("Authorization", "Bearer " + otherToken))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/conversations/" + UUID.randomUUID()))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/chat/stream").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("conversationId", str(UUID.randomUUID()), "message", "hi"))))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/chat/stream").contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + otherToken)
                        .content(json.writeValueAsString(Map.of("conversationId", str(conversationId), "message", "hi"))))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/conversations").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("knowledgeBaseId", str(UUID.randomUUID())))))
                .andExpect(status().isNotFound());
        // 未认证请求 401
        mvc.perform(get("/api/conversations/" + conversationId).header("Authorization", ""))
                .andExpect(status().isUnauthorized());

        // 7. 身份边界：tenant/user 存在但没有 ACTIVE TenantMember -> 403
        UUID lonerTenant = UUID.randomUUID();
        UUID lonerUser = UUID.randomUUID();
        try {
            createUserTenant(lonerUser, lonerTenant, tag + "-loner");
            mvc.perform(post("/api/conversations").contentType(MediaType.APPLICATION_JSON)
                            .header("Authorization", "Bearer " + TestAuthSupport.tokenFor(lonerUser, lonerTenant))
                            .content(json.writeValueAsString(Map.of("knowledgeBaseId", str(kb)))))
                    .andExpect(status().isForbidden());
        } finally {
            // 403 用例触发 recordDenied 写 audit_log，其 tenant_id 外键指向 tenant，须先清理。
            jdbc.update("DELETE FROM audit_log WHERE tenant_id=?", str(lonerTenant));
            jdbc.update("DELETE FROM tenant_member WHERE tenant_id=?", str(lonerTenant));
            jdbc.update("DELETE FROM tenant WHERE id=?", str(lonerTenant));
            jdbc.update("DELETE FROM `user` WHERE id=?", str(lonerUser));
        }

        // 8. 检索门禁：租户/KB 过滤 + 索引状态 + 删除 + 非活动版本
        assertTrue(hitIds().contains(str(chunk)), "fixture chunk must be retrievable");
        assertTrue(search(str(otherTenant), str(kb)).isEmpty(), "tenant filter");
        assertTrue(search(str(tenant), UUID.randomUUID().toString()).isEmpty(), "knowledge base filter");

        jdbc.update("UPDATE chunk_vector SET index_status='DISABLED' WHERE chunk_id=?", str(chunk));
        try {
            assertTrue(hitIds().isEmpty(), "DISABLED index must not be retrieved");
        } finally {
            jdbc.update("UPDATE chunk_vector SET index_status='INDEXED' WHERE chunk_id=?", str(chunk));
        }

        jdbc.update("UPDATE document SET status='DELETED',deleted_at=NOW(3) WHERE id=?", str(document));
        try {
            assertTrue(hitIds().isEmpty(), "deleted document must not be retrieved");
        } finally {
            jdbc.update("UPDATE document SET status='ACTIVE',deleted_at=NULL WHERE id=?", str(document));
        }

        jdbc.update("UPDATE document_version SET status='DELETED' WHERE id=?", str(version));
        try {
            assertTrue(hitIds().isEmpty(), "deleted version must not be retrieved");
        } finally {
            jdbc.update("UPDATE document_version SET status='COMPLETED' WHERE id=?", str(version));
        }

        version2 = UUID.randomUUID();
        jdbc.update("INSERT INTO document_version (id,document_id,version_no,tenant_id,source_file_id,source_sha256,media_type,byte_size,"
                        + "original_filename,status,created_by,created_at) "
                        + "VALUES (?,?,?,?,?,UNHEX(SHA2(?,256)),?,?,?,?,?,NOW(3))",
                str(version2), str(document), 2, str(tenant), str(file), tag + "-v2", "text/plain", 12L,
                "launch-v2.txt", "COMPLETED", str(user));
        jdbc.update("UPDATE document SET active_version_id=? WHERE id=?", str(version2), str(document));
        try {
            assertTrue(hitIds().isEmpty(), "non-active version must not be retrieved when active_version_id is set");
        } finally {
            jdbc.update("UPDATE document SET active_version_id=NULL WHERE id=?", str(document));
        }

        // DR-12：从未激活过版本的文档（active_version_id IS NULL）零结果
        assertTrue(hitIds().isEmpty(), "un-activated document must not be retrieved (DR-12)");
        // 恢复活动版本后可再次检索
        jdbc.update("UPDATE document SET active_version_id=? WHERE id=?", str(version), str(document));
        assertTrue(hitIds().contains(str(chunk)), "active version is retrievable again");
    }

    private List<String> hitIds() {
        return vectors.searchKnowledgeBase(question, str(tenant), str(kb), str(profile.getId()), 5)
                .stream().map(hit -> hit.id()).toList();
    }

    private List<String> search(String searchTenant, String searchKb) {
        return vectors.searchKnowledgeBase(question, searchTenant, searchKb, str(profile.getId()), 5)
                .stream().map(hit -> hit.id()).toList();
    }

    private Map<String, Object> payload(String content) {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("tenantId", str(tenant));
        metadata.put("knowledgeBaseId", str(kb));
        metadata.put("documentId", str(document));
        metadata.put("documentVersionId", str(version));
        metadata.put("chunkId", str(chunk));
        metadata.put("chunkIndex", 0);
        metadata.put("embeddingProfileId", str(profile.getId()));
        metadata.put("category", "document");
        metadata.put("sourceType", "DOCUMENT_VERSION");
        metadata.put("documentTitle", tag + " document");
        metadata.put("indexStatus", "INDEXED");
        metadata.put("fixtureSha256", Integer.toHexString(content.hashCode()));
        return metadata;
    }

    private void createUserTenantMembership(UUID userId, UUID tenantId, String name) {
        createUserTenant(userId, tenantId, name);
        jdbc.update("INSERT INTO tenant_member (id,tenant_id,user_id,role,status,joined_at,created_at,updated_at) "
                        + "VALUES (?,?,?,?,?,NOW(3),NOW(3),NOW(3))",
                str(UUID.randomUUID()), str(tenantId), str(userId), "OWNER", "ACTIVE");
    }

    private void createUserTenant(UUID userId, UUID tenantId, String name) {
        jdbc.update("INSERT INTO `user` (id,username,email,password_hash,display_name,status,created_at,updated_at) "
                        + "VALUES (?,?,?,?,?,?,NOW(3),NOW(3))",
                str(userId), name, name + "@test.invalid", "test", name, "ACTIVE");
        jdbc.update("INSERT INTO tenant (id,name,status,created_at,updated_at) VALUES (?,?,?,NOW(3),NOW(3))",
                str(tenantId), name, "ACTIVE");
    }

    private static List<Sse> parseSse(String body) throws Exception {
        List<Sse> events = new ArrayList<>();
        ObjectMapper mapper = new ObjectMapper();
        for (String block : body.replace("\r\n", "\n").split("\n\n")) {
            String event = null;
            StringBuilder data = new StringBuilder();
            for (String line : block.split("\n")) {
                if (line.startsWith("event:")) event = line.substring(6).trim();
                else if (line.startsWith("data:")) data.append(line.substring(5));
            }
            if (event != null && !data.isEmpty()) {
                events.add(new Sse(event, mapper.readTree(data.toString())));
            }
        }
        return events;
    }

    private record Sse(String event, JsonNode data) {
    }

    private static String str(UUID value) {
        return value.toString();
    }
}