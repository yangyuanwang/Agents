package com.example.rag;

import com.example.rag.persistence.entity.UserEntity;
import com.example.rag.persistence.FlywayBootstrapIntegrationTest.TestDatabase;
import com.example.rag.persistence.mapper.UserMapper;
import com.example.rag.support.IntegrationTestCleanup;
import com.example.rag.support.TestAuthSupport;
import com.fasterxml.jackson.databind.JsonNode;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.annotation.DirtiesContext;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * TEN-01 集成测试（NEW-TEN-1..3）：租户管理（SYSTEM_ADMIN）、成员邀请/接受/角色/移除、
 * OWNER 转让不变式与活动租户切换。真实 MySQL。
 */
@SpringBootTest(properties = {"spring.autoconfigure.exclude=org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreAutoConfiguration",
        "spring.ai.openai.api-key=test-placeholder", "app.processing.enabled=false"})
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "S1_FLYWAY_TEST_URL", matches = "jdbc:mysql://.*")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class TenantManagementApiIntegrationTest {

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
                isolatedDatabase = TestDatabase.create("s1_03_tenant_");
                isolatedDatabase.applyCurrentSnapshot();
                isolatedDatabase.flyway().baseline();
            } catch (Exception e) {
                throw new IllegalStateException("Could not prepare isolated S1-03 tenant schema", e);
            }
        }
        return isolatedDatabase;
    }

    @MockBean VectorStore vectorStore;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserMapper users;
    @Autowired PasswordEncoder passwordEncoder;

    String tag;
    UUID admin, owner, memberToInvite;

    @BeforeEach
    void fixture() {
        IntegrationTestCleanup.cleanByPrefix(jdbc, "tenant-it-");
        tag = "tenant-it-" + UUID.randomUUID();
        admin = UUID.randomUUID();
        owner = UUID.randomUUID();
        memberToInvite = UUID.randomUUID();
        insertUser(admin, tag + "-admin", "SYSTEM_ADMIN");
        insertUser(owner, tag + "-owner", null);
        insertUser(memberToInvite, tag + "-invitee", null);
    }

    @AfterEach
    void cleanup() {
        TestAuthSupport.clear();
        jdbc.update("DELETE FROM audit_log WHERE tenant_id IN (SELECT t.id FROM tenant t WHERE t.name LIKE ?) OR actor_user_id IN (?,?,?)",
                tag + "%", str(admin), str(owner), str(memberToInvite));
        jdbc.update("DELETE FROM tenant_member WHERE tenant_id LIKE '%' AND user_id IN (?,?,?)", str(admin), str(owner), str(memberToInvite));
        jdbc.update("DELETE FROM tenant WHERE name LIKE ?", tag + "%");
        jdbc.update("DELETE FROM `user` WHERE id IN (?,?,?)", str(admin), str(owner), str(memberToInvite));
    }

    @Test
    void tenantLifecycleMembershipAndOwnerTransfer() throws Exception {
        String adminToken = TestAuthSupport.tokenFor(admin, null);
        String ownerToken = TestAuthSupport.tokenFor(owner, null);

        // 非系统管理员不能创建租户（DR-02/06）
        mvc.perform(post("/api/admin/tenants").header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + tag + "\",\"slug\":\"" + tag + "\",\"ownerUserId\":\"" + owner + "\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));

        // 缺少首个 OWNER 的创建请求被参数校验拦截（ADR-017：不允许产生无主租户）
        mvc.perform(post("/api/admin/tenants").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + tag + "-no-owner\",\"slug\":\"" + tag + "-no-owner\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("请求参数校验失败"));

        // NEW-TEN-1 创建租户并指定首个 OWNER
        MvcResult created = mvc.perform(post("/api/admin/tenants").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + tag + "\",\"slug\":\"" + tag + "\",\"ownerUserId\":\"" + owner + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.slug").value(tag))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andReturn();
        UUID tenantId = UUID.fromString(json.readTree(created.getResponse().getContentAsString())
                .get("data").get("id").asText());

        // slug 重复 409
        mvc.perform(post("/api/admin/tenants").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + tag + "-2\",\"slug\":\"" + tag + "\",\"ownerUserId\":\"" + owner + "\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SLUG_EXISTS"));

        // OWNER 可以看到自己的成员关系并切换活动租户（换发 access token）
        mvc.perform(get("/api/tenants").header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].tenantId").value(str(tenantId)))
                .andExpect(jsonPath("$.data[0].role").value("OWNER"));
        MvcResult switched = mvc.perform(post("/api/tenants/" + tenantId + "/switch").header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tenantId").value(str(tenantId)))
                .andReturn();
        String switchedToken = json.readTree(switched.getResponse().getContentAsString())
                .get("data").get("accessToken").asText();
        // 换发的 token 带 tid，可访问业务接口（此处用 /api/tenants 校验）
        mvc.perform(get("/api/tenants").header("Authorization", "Bearer " + switchedToken))
                .andExpect(status().isOk());
        // 非成员切换被拒绝（memberToInvite 尚未加入）
        mvc.perform(post("/api/tenants/" + tenantId + "/switch").header("Authorization", "Bearer " + TestAuthSupport.tokenFor(memberToInvite, null)))
                .andExpect(status().isForbidden());

        // NEW-TEN-2 邀请成员：一次性令牌 7 日有效；角色仅 ADMIN/MEMBER
        mvc.perform(post("/api/tenants/" + tenantId + "/members").header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + tag + "-invitee@test.invalid\",\"role\":\"OWNER\"}"))
                .andExpect(status().isBadRequest());
        MvcResult invited = mvc.perform(post("/api/tenants/" + tenantId + "/members").header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + tag + "-invitee@test.invalid\",\"role\":\"MEMBER\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.member.memberStatus").value("INVITED"))
                .andExpect(jsonPath("$.data.invitationToken").isNotEmpty())
                .andReturn();
        String invitationToken = json.readTree(invited.getResponse().getContentAsString())
                .get("data").get("invitationToken").asText();

        // 未接受邀请前不能切换
        mvc.perform(post("/api/tenants/" + tenantId + "/switch").header("Authorization", "Bearer " + TestAuthSupport.tokenFor(memberToInvite, null)))
                .andExpect(status().isForbidden());

        // 被邀请人接受邀请 -> ACTIVE
        mvc.perform(post("/api/tenants/" + tenantId + "/invitations/" + invitationToken + "/accept")
                        .header("Authorization", "Bearer " + TestAuthSupport.tokenFor(memberToInvite, null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.memberStatus").value("ACTIVE"));
        // 令牌一次性：再次接受 404
        mvc.perform(post("/api/tenants/" + tenantId + "/invitations/" + invitationToken + "/accept")
                        .header("Authorization", "Bearer " + TestAuthSupport.tokenFor(memberToInvite, null)))
                .andExpect(status().isNotFound());

        // MEMBER 没有 KB 之外的成员管理权
        mvc.perform(get("/api/tenants/" + tenantId + "/members").header("Authorization", "Bearer " + TestAuthSupport.tokenFor(memberToInvite, tenantId)))
                .andExpect(status().isForbidden());

        // 角色调整 ADMIN；OWNER 角色不能直接修改
        mvc.perform(patch("/api/tenants/" + tenantId + "/members/" + memberToInvite).header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"ADMIN\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.role").value("ADMIN"));
        mvc.perform(patch("/api/tenants/" + tenantId + "/members/" + owner).header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"MEMBER\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OWNER_INVARIANT"));

        // 最后 OWNER 不可移除
        mvc.perform(delete("/api/tenants/" + tenantId + "/members/" + owner).header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OWNER_INVARIANT"));

        // NEW-TEN-3 OWNER 转让：非 OWNER 发起 403；OWNER 发起成功后角色互换
        mvc.perform(post("/api/tenants/" + tenantId + "/owner-transfer").header("Authorization", "Bearer " + TestAuthSupport.tokenFor(memberToInvite, tenantId))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"newOwnerUserId\":\"" + memberToInvite + "\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/tenants/" + tenantId + "/owner-transfer").header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"newOwnerUserId\":\"" + memberToInvite + "\"}"))
                .andExpect(status().isOk());
        MvcResult members = mvc.perform(get("/api/tenants/" + tenantId + "/members").header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk()).andReturn();
        JsonNode memberRows = json.readTree(members.getResponse().getContentAsString()).get("data");
        assertEquals("OWNER", findByUserId(memberRows, memberToInvite).get("role").asText());
        assertEquals("ADMIN", findByUserId(memberRows, owner).get("role").asText());

        // 被移除成员失去切换资格
        mvc.perform(delete("/api/tenants/" + tenantId + "/members/" + owner).header("Authorization", "Bearer " + TestAuthSupport.tokenFor(memberToInvite, tenantId)))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/tenants/" + tenantId + "/switch").header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isForbidden());
    }

    private JsonNode findByUserId(JsonNode members, UUID userId) {
        for (JsonNode row : members) {
            if (str(userId).equals(row.get("userId").asText())) return row;
        }
        throw new AssertionError("member row missing: " + userId);
    }

    private void insertUser(UUID id, String name, String systemRole) {
        LocalDateTime n = LocalDateTime.now();
        UserEntity u = new UserEntity();
        u.setId(id);
        u.setUsername(name);
        u.setEmail(name + "@test.invalid");
        u.setPasswordHash(passwordEncoder.encode("Passw0rd!Strong1"));
        u.setDisplayName(name);
        u.setStatus("ACTIVE");
        u.setForcePasswordChange(false);
        u.setFailedLoginCount(0);
        u.setSystemRole(systemRole);
        u.setCreatedAt(n);
        u.setUpdatedAt(n);
        users.insert(u);
    }

    private static String str(UUID value) {
        return value.toString();
    }
}
