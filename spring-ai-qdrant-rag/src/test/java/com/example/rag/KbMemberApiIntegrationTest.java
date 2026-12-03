package com.example.rag;

import com.example.rag.persistence.entity.KnowledgeBaseEntity;
import com.example.rag.persistence.entity.TenantEntity;
import com.example.rag.persistence.entity.TenantMemberEntity;
import com.example.rag.persistence.entity.UserEntity;
import com.example.rag.persistence.FlywayBootstrapIntegrationTest.TestDatabase;
import com.example.rag.persistence.mapper.KnowledgeBaseMapper;
import com.example.rag.persistence.mapper.TenantMapper;
import com.example.rag.persistence.mapper.TenantMemberMapper;
import com.example.rag.persistence.mapper.UserMapper;
import com.example.rag.support.IntegrationTestCleanup;
import com.example.rag.support.TestAuthSupport;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.annotation.DirtiesContext;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * ACL-01 / NEW-KB-1 集成测试：KB 成员授权、MEMBER 显式授权边界、权限即时撤销。真实 MySQL。
 */
@SpringBootTest(properties = {"spring.autoconfigure.exclude=org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreAutoConfiguration",
        "spring.ai.openai.api-key=test-placeholder", "app.processing.enabled=false"})
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "S1_FLYWAY_TEST_URL", matches = "jdbc:mysql://.*")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class KbMemberApiIntegrationTest {

    private static TestDatabase isolatedDatabase;

    @BeforeAll
    static void prepareIsolatedDatabase() {
        isolatedDatabase();
    }

    @AfterAll
    static void closeIsolatedDatabase() throws Exception {
        if (isolatedDatabase != null) isolatedDatabase.close();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestDatabase database = isolatedDatabase();
        registry.add("spring.datasource.url", database::jdbcUrl);
        registry.add("spring.datasource.username", database::username);
        registry.add("spring.datasource.password", database::password);
    }

    private static synchronized TestDatabase isolatedDatabase() {
        if (isolatedDatabase == null) {
            try {
                isolatedDatabase = TestDatabase.create("s1_03_kb_");
                isolatedDatabase.applyCurrentSnapshot();
                isolatedDatabase.flyway().baseline();
            } catch (Exception e) {
                throw new IllegalStateException("Could not prepare isolated S1-03 KB schema", e);
            }
        }
        return isolatedDatabase;
    }

    @MockBean VectorStore vectorStore;
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserMapper users;
    @Autowired TenantMapper tenants;
    @Autowired TenantMemberMapper tenantMembers;
    @Autowired KnowledgeBaseMapper kbs;

    String tag;
    UUID owner, viewer, outsider, tenantId, kbId;

    @BeforeEach
    void fixture() {
        IntegrationTestCleanup.cleanByPrefix(jdbc, "kb-member-it-");
        tag = "kb-member-it-" + UUID.randomUUID();
        owner = UUID.randomUUID();
        viewer = UUID.randomUUID();
        outsider = UUID.randomUUID();
        tenantId = UUID.randomUUID();
        kbId = UUID.randomUUID();
        LocalDateTime n = LocalDateTime.now();
        insertUser(owner, tag + "-owner");
        insertUser(viewer, tag + "-member");
        insertUser(outsider, tag + "-outsider");
        TenantEntity t = new TenantEntity();
        t.setId(tenantId); t.setName(tag); t.setStatus("ACTIVE"); t.setCreatedAt(n); t.setUpdatedAt(n);
        tenants.insert(t);
        insertMember(owner, "OWNER", n);
        insertMember(viewer, "MEMBER", n);
        KnowledgeBaseEntity k = new KnowledgeBaseEntity();
        k.setId(kbId); k.setTenantId(tenantId); k.setName(tag); k.setStatus("ACTIVE");
        k.setCreatedBy(owner); k.setCreatedAt(n); k.setUpdatedAt(n); k.setIsDeleted(0);
        kbs.insert(k);
        TestAuthSupport.useToken(owner, tenantId);
    }

    @AfterEach
    void cleanup() {
        TestAuthSupport.clear();
        jdbc.update("DELETE FROM audit_log WHERE tenant_id=? OR actor_user_id IN (?,?,?)",
                str(tenantId), str(owner), str(viewer), str(outsider));
        jdbc.update("DELETE FROM knowledge_base_member WHERE knowledge_base_id=?", str(kbId));
        jdbc.update("DELETE FROM knowledge_base WHERE id=?", str(kbId));
        jdbc.update("DELETE FROM tenant_member WHERE tenant_id=?", str(tenantId));
        jdbc.update("DELETE FROM tenant WHERE id=?", str(tenantId));
        jdbc.update("DELETE FROM `user` WHERE id IN (?,?,?)", str(owner), str(viewer), str(outsider));
    }

    @Test
    void memberGrantRoleUpdateAndImmediateRevocation() throws Exception {
        // MEMBER 在授权前不能读取 KB（403：是成员但无 KB 授权）
        mvc.perform(get("/api/knowledge-bases/" + kbId).with(TestAuthSupport.bearer(viewer, tenantId)))
                .andExpect(status().isForbidden());

        // 授予 VIEWER 后可以读，但不能改
        mvc.perform(post("/api/knowledge-bases/" + kbId + "/members").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + viewer + "\",\"role\":\"VIEWER\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.role").value("VIEWER"));
        mvc.perform(get("/api/knowledge-bases/" + kbId).with(TestAuthSupport.bearer(viewer, tenantId)))
                .andExpect(status().isOk());
        mvc.perform(put("/api/knowledge-bases/" + kbId).with(TestAuthSupport.bearer(viewer, tenantId))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"" + tag + "-x\"}"))
                .andExpect(status().isForbidden());
        // KB 创建（OWNER/ADMIN 专属）MEMBER 也不行
        mvc.perform(post("/api/knowledge-bases").with(TestAuthSupport.bearer(viewer, tenantId))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"" + tag + "-new\"}"))
                .andExpect(status().isForbidden());

        // 重复授予 409；角色升级为 EDITOR 后可更新 KB
        mvc.perform(post("/api/knowledge-bases/" + kbId + "/members").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + viewer + "\",\"role\":\"EDITOR\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ALREADY_MEMBER"));
        mvc.perform(patch("/api/knowledge-bases/" + kbId + "/members/" + viewer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"EDITOR\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.role").value("EDITOR"));
        mvc.perform(put("/api/knowledge-bases/" + kbId).with(TestAuthSupport.bearer(viewer, tenantId))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"" + tag + "-renamed\",\"description\":\"by editor\"}"))
                .andExpect(status().isForbidden());
        // EDITOR 只能写文档域；KB 配置与成员管理仍是 KB_ADMIN 权限
        mvc.perform(get("/api/knowledge-bases/" + kbId + "/members").with(TestAuthSupport.bearer(viewer, tenantId)))
                .andExpect(status().isForbidden());

        // MEMBER 无法管理 KB 成员
        mvc.perform(post("/api/knowledge-bases/" + kbId + "/members").with(TestAuthSupport.bearer(viewer, tenantId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + outsider + "\",\"role\":\"VIEWER\"}"))
                .andExpect(status().isForbidden());

        // 授权给非租户成员 400
        mvc.perform(post("/api/knowledge-bases/" + kbId + "/members").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + outsider + "\",\"role\":\"VIEWER\"}"))
                .andExpect(status().isBadRequest());

        // 非租户成员访问 -> 403（租户存在但对调用方不可枚举时按 403/404）
        mvc.perform(get("/api/knowledge-bases/" + kbId).with(TestAuthSupport.bearer(outsider, tenantId)))
                .andExpect(status().isForbidden());

        // 撤销后立即失去访问（授权每请求实时校验）
        mvc.perform(delete("/api/knowledge-bases/" + kbId + "/members/" + viewer))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/knowledge-bases/" + kbId + "/members/" + viewer))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/knowledge-bases/" + kbId).with(TestAuthSupport.bearer(viewer, tenantId)))
                .andExpect(status().isForbidden());
    }

    private void insertUser(UUID id, String name) {
        LocalDateTime n = LocalDateTime.now();
        UserEntity u = new UserEntity();
        u.setId(id); u.setUsername(name); u.setEmail(name + "@test.invalid");
        u.setPasswordHash("test"); u.setDisplayName(name); u.setStatus("ACTIVE");
        u.setCreatedAt(n); u.setUpdatedAt(n);
        users.insert(u);
    }

    private void insertMember(UUID userId, String role, LocalDateTime n) {
        TenantMemberEntity m = new TenantMemberEntity();
        m.setId(UUID.randomUUID()); m.setTenantId(tenantId); m.setUserId(userId);
        m.setRole(role); m.setStatus("ACTIVE"); m.setJoinedAt(n); m.setCreatedAt(n); m.setUpdatedAt(n);
        tenantMembers.insert(m);
    }

    private static String str(UUID value) {
        return value.toString();
    }
}
