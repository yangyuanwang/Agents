package com.example.rag;

import com.example.rag.persistence.entity.TenantMemberEntity;
import com.example.rag.persistence.entity.TenantEntity;
import com.example.rag.persistence.entity.UserEntity;
import com.example.rag.persistence.mapper.TenantMapper;
import com.example.rag.persistence.mapper.TenantMemberMapper;
import com.example.rag.persistence.mapper.UserMapper;
import com.example.rag.persistence.FlywayBootstrapIntegrationTest.TestDatabase;
import com.example.rag.security.JwtService;
import com.example.rag.service.AuthService;
import com.example.rag.support.IntegrationTestCleanup;
import com.example.rag.support.TestAuthSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * AUTH-01 集成测试（NEW-AUTH-1..5 + 全局用户管理）：真实 MySQL，不 Mock 认证链路。
 * 覆盖登录/刷新轮换与重用检测/注销/改密/锁定/系统管理员边界。
 */
@SpringBootTest(properties = {"spring.autoconfigure.exclude=org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreAutoConfiguration",
        "spring.ai.openai.api-key=test-placeholder"})
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "S1_FLYWAY_TEST_URL", matches = "jdbc:mysql://.*")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AuthIntegrationTest {

    private static TestDatabase isolatedDatabase;

    @BeforeAll
    static void prepareIsolatedDatabase() {
        isolatedDatabase();
    }

    @AfterAll
    static void closeIsolatedDatabase() throws Exception {
        if (isolatedDatabase != null) isolatedDatabase.close();
    }

    /** 锁定用例需要连续失败 10+ 次，关闭登录限流（429）以免干扰 401/423 断言。 */
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestDatabase database = isolatedDatabase();
        registry.add("spring.datasource.url", database::jdbcUrl);
        registry.add("spring.datasource.username", database::username);
        registry.add("spring.datasource.password", database::password);
        registry.add("app.security.login-rate-limit.max-requests-per-minute", () -> "1000");
    }

    private static synchronized TestDatabase isolatedDatabase() {
        if (isolatedDatabase == null) {
            try {
                isolatedDatabase = TestDatabase.create("s1_02_auth_");
                isolatedDatabase.applyCurrentSnapshot();
                isolatedDatabase.flyway().baseline();
            } catch (Exception e) {
                throw new IllegalStateException("Could not prepare isolated S1-02 MySQL schema", e);
            }
        }
        return isolatedDatabase;
    }

    @MockBean VectorStore vectorStore;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserMapper users;
    @Autowired TenantMapper tenants;
    @Autowired TenantMemberMapper tenantMembers;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired JwtService jwtService;

    String tag;
    UUID user, tenant, admin;

    @BeforeEach
    void fixture() {
        IntegrationTestCleanup.cleanByPrefix(jdbc, "auth-it-");
        tag = "auth-it-" + UUID.randomUUID();
        user = UUID.randomUUID();
        admin = UUID.randomUUID();
        insertUser(user, tag, "Passw0rd!Strong1");
        insertSystemAdmin(admin, tag + "-admin");
        TestAuthSupport.useRawToken("placeholder-not-used-in-this-test");
        // 本测试类用显式 token；清掉默认身份，匿名行为也要覆盖
        TestAuthSupport.clear();
    }

    @AfterEach
    void cleanup() {
        TestAuthSupport.clear();
        jdbc.update("DELETE FROM audit_log WHERE tenant_id IN (SELECT t.id FROM tenant t WHERE t.name LIKE ?) OR actor_user_id IN (?,?)",
                tag + "%", str(user), str(admin));
        jdbc.update("DELETE FROM auth_refresh_token WHERE user_id IN (?,?)", str(user), str(admin));
        jdbc.update("DELETE FROM tenant_member WHERE tenant_id IN (SELECT t.id FROM tenant t WHERE t.name LIKE ?)", tag + "%");
        jdbc.update("DELETE FROM tenant WHERE id IN (SELECT t.id FROM (SELECT id FROM tenant WHERE name LIKE ?) t)", tag + "%");
        jdbc.update("DELETE FROM `user` WHERE id IN (?,?)", str(user), str(admin));
    }

    @Test
    void loginRefreshLogoutMeAndChangePasswordLifecycle() throws Exception {
        // NEW-AUTH-1 登录：envelope + 双令牌 + 用户视图
        MvcResult login = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"" + tag.toUpperCase() + "\",\"password\":\"Passw0rd!Strong1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.data.refreshToken").isNotEmpty())
                .andExpect(jsonPath("$.data.user.username").value(tag))
                .andExpect(jsonPath("$.data.user.forcePasswordChange").value(false))
                .andReturn();
        JsonNode loginBody = json.readTree(login.getResponse().getContentAsString());
        String accessToken = loginBody.get("data").get("accessToken").asText();
        String refreshToken = loginBody.get("data").get("refreshToken").asText();
        assertTrue(login.getResponse().containsHeader("Set-Cookie"), "refresh cookie must be set for session restore");

        // NEW-AUTH-4 me： memberships 为空（未加入租户）
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.user.id").value(str(user)))
                .andExpect(jsonPath("$.data.memberships").isEmpty());

        // 错误密码/未知账号统一 401 INVALID_CREDENTIALS（不泄露账号存在性）
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"" + tag + "\",\"password\":\"Wrong!Password1\"}"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"no-such-" + tag + "@test.invalid\",\"password\":\"Wrong!Password1\"}"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));

        // NEW-AUTH-2 刷新轮换：旧令牌换新对
        MvcResult refreshed = mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                .andExpect(status().isOk()).andReturn();
        JsonNode refreshedBody = json.readTree(refreshed.getResponse().getContentAsString());
        String refreshedToken = refreshedBody.get("data").get("refreshToken").asText();
        assertNotEquals(refreshToken, refreshedToken, "refresh must rotate");

        // 重用检测：已轮换的旧令牌再次出现 -> 409 TOKEN_REUSE，设备族撤销
        mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TOKEN_REUSE"));
        // 族内新令牌同样被连坐撤销：再次出现按重用处理（409 TOKEN_REUSE）
        mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refreshedToken + "\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TOKEN_REUSE"));

        // NEW-AUTH-5 改密：弱密码 422，成功 204 并撤销全部 refresh
        mvc.perform(post("/api/auth/change-password").header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"Passw0rd!Strong1\",\"newPassword\":\"short1A!\"}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("WEAK_PASSWORD"));
        mvc.perform(post("/api/auth/change-password").header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"Passw0rd!Strong1\",\"newPassword\":\"Newer!Password2\"}"))
                .andExpect(status().isNoContent());
        // 重新登录拿新 refresh，改密后旧 refresh 全部失效
        String newRefresh = loginAgain(tag, "Newer!Password2");
        mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + newRefresh + "\"}"))
                .andExpect(status().isOk());
        assertEquals(1, countActiveRefresh(user), "改密前的 refresh 应已全部撤销，只保留改密后登录的一族");

        // NEW-AUTH-3 注销：撤销设备族，重复注销幂等 200
        mvc.perform(post("/api/auth/logout").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + newRefresh + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value(true));
        mvc.perform(post("/api/auth/logout").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + newRefresh + "\"}"))
                .andExpect(status().isOk());
        // 注销后同族令牌再次出现按重用处理（409）
        mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + newRefresh + "\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TOKEN_REUSE"));
        assertEquals(0, countActiveRefresh(user));

        // 未认证访问受保护接口 -> 401 envelope
        mvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void disabledTenantBlocksRefreshAndTenantRequestsUntilRestored() throws Exception {
        String schema = jdbc.queryForObject("SELECT DATABASE()", String.class);
        org.junit.jupiter.api.Assumptions.assumeTrue(schema != null && schema.startsWith("s1_02_"),
                "租户停用回归测试只允许在 s1_02_ 隔离 schema 运行");

        tenant = UUID.randomUUID();
        LocalDateTime now = LocalDateTime.now();
        TenantEntity tenantEntity = new TenantEntity();
        tenantEntity.setId(tenant);
        tenantEntity.setName(tag + "-tenant");
        tenantEntity.setSlug(tag + "-tenant");
        tenantEntity.setStatus("ACTIVE");
        tenantEntity.setCreatedAt(now);
        tenantEntity.setUpdatedAt(now);
        tenants.insert(tenantEntity);

        TenantMemberEntity membership = new TenantMemberEntity();
        membership.setId(UUID.randomUUID());
        membership.setTenantId(tenant);
        membership.setUserId(user);
        membership.setRole("OWNER");
        membership.setStatus("ACTIVE");
        membership.setJoinedAt(now);
        membership.setCreatedAt(now);
        membership.setUpdatedAt(now);
        tenantMembers.insert(membership);

        MvcResult login = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"" + tag + "\",\"password\":\"Passw0rd!Strong1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty())
                .andReturn();
        JsonNode loginBody = json.readTree(login.getResponse().getContentAsString());
        String accessToken = loginBody.get("data").get("accessToken").asText();
        String refreshToken = loginBody.get("data").get("refreshToken").asText();
        String adminToken = TestAuthSupport.tokenFor(admin, null);

        // ACTIVE 租户下，成员可访问租户 API 且 Refresh 正常轮换。
        mvc.perform(get("/api/tenants/" + tenant + "/members").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk());
        MvcResult activeRefresh = mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                .andExpect(status().isOk()).andReturn();
        refreshToken = json.readTree(activeRefresh.getResponse().getContentAsString())
                .get("data").get("refreshToken").asText();

        // SYSTEM_ADMIN 停用租户后，普通租户请求及 Refresh 立即被拒绝；拒绝不消耗 Refresh。
        mvc.perform(patch("/api/admin/tenants/" + tenant).header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"DISABLED\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("DISABLED"));
        mvc.perform(get("/api/tenants/" + tenant + "/members").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("TOKEN_REVOKED"));
        assertEquals(1, countActiveRefresh(user), "租户暂停只阻断 refresh，不撤销用户设备族");

        // 全局身份仍可完成认证，但不能把已停用租户写入新登录的 JWT 上下文。
        MvcResult disabledTenantLogin = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"" + tag + "\",\"password\":\"Passw0rd!Strong1\"}"))
                .andExpect(status().isOk()).andReturn();
        String disabledTenantAccessToken = json.readTree(disabledTenantLogin.getResponse().getContentAsString())
                .get("data").get("accessToken").asText();
        assertNull(jwtService.parse(disabledTenantAccessToken).get(JwtService.CLAIM_TENANT, String.class));
        mvc.perform(get("/api/tenants/" + tenant + "/members")
                        .header("Authorization", "Bearer " + disabledTenantAccessToken))
                .andExpect(status().isNotFound());

        // 未知租户与跨租户成员访问仍分别拒绝。
        mvc.perform(post("/api/tenants/" + UUID.randomUUID() + "/switch")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isNotFound());
        UUID otherTenantId = UUID.randomUUID();
        TenantEntity otherTenant = new TenantEntity();
        otherTenant.setId(otherTenantId);
        otherTenant.setName(tag + "-other-tenant");
        otherTenant.setSlug(tag + "-other-tenant");
        otherTenant.setStatus("ACTIVE");
        otherTenant.setCreatedAt(now);
        otherTenant.setUpdatedAt(now);
        tenants.insert(otherTenant);
        mvc.perform(post("/api/tenants/" + otherTenantId + "/switch")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isForbidden());

        // 恢复租户后 ACTIVE 成员恢复访问；暂停期间未消费的 Refresh 可正常轮换。
        mvc.perform(patch("/api/admin/tenants/" + tenant).header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ACTIVE\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ACTIVE"));
        mvc.perform(get("/api/tenants/" + tenant + "/members").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk());
        MvcResult restoredRefresh = mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                .andExpect(status().isOk()).andReturn();
        assertNotEquals(refreshToken, json.readTree(restoredRefresh.getResponse().getContentAsString())
                .get("data").get("refreshToken").asText());

        // 租户 ACTIVE 不能覆盖独立的成员状态。
        jdbc.update("UPDATE tenant_member SET status='REMOVED' WHERE tenant_id=? AND user_id=?", str(tenant), str(user));
        mvc.perform(get("/api/tenants/" + tenant + "/members").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isForbidden());
        jdbc.update("UPDATE tenant_member SET status='ACTIVE' WHERE tenant_id=? AND user_id=?", str(tenant), str(user));
        mvc.perform(get("/api/tenants/" + tenant + "/members").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk());
    }

    @Test
    void refreshAndLogoutFallBackToHttpOnlyCookieWhenBodyBlank() throws Exception {
        // 前端契约：refresh 令牌以 HttpOnly Cookie 下发，body 可为空（此前 body 空串会 400，静默刷新必然失败）
        MvcResult login = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"" + tag.toUpperCase() + "\",\"password\":\"Passw0rd!Strong1\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String refreshToken = json.readTree(login.getResponse().getContentAsString())
                .get("data").get("refreshToken").asText();

        // body 留空 + Cookie 携带令牌 -> 刷新成功且轮换（与登录 Set-Cookie 同名 rag_refresh）
        MvcResult refreshed = mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"\"}")
                        .cookie(new Cookie(AuthService.REFRESH_COOKIE, refreshToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty())
                .andReturn();
        String rotatedToken = json.readTree(refreshed.getResponse().getContentAsString())
                .get("data").get("refreshToken").asText();
        assertNotEquals(refreshToken, rotatedToken, "cookie 路径的刷新同样必须轮换");

        // body 和 Cookie 都缺失 -> 401 TOKEN_REVOKED
        mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("TOKEN_REVOKED"));

        // logout 走 Cookie：撤销当前族并清 Cookie
        mvc.perform(post("/api/auth/logout").contentType(MediaType.APPLICATION_JSON)
                        .content("{}")
                        .cookie(new Cookie(AuthService.REFRESH_COOKIE, rotatedToken)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value(true));
        assertEquals(0, countActiveRefresh(user), "cookie 注销后该族 refresh 应全部撤销");
    }

    @Test
    void consecutiveFailuresLockAccountTemporarily() throws Exception {
        for (int i = 0; i < 9; i++) {
            mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"identifier\":\"" + tag + "\",\"password\":\"Wrong!Password" + i + "\"}"))
                    .andExpect(status().isUnauthorized());
        }
        // 第 10 次失败触发锁定；此后正确密码也返回 423（DR-03：10 次/15 分钟锁 15 分钟）
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"" + tag + "\",\"password\":\"Wrong!Password-last\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"" + tag + "\",\"password\":\"Passw0rd!Strong1\"}"))
                .andExpect(status().isLocked()).andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"));
        Integer locked = jdbc.queryForObject("SELECT locked_until IS NOT NULL FROM `user` WHERE id=?", Integer.class, str(user));
        assertEquals(1, locked);
    }

    @Test
    void adminUserManagementRequiresSystemAdminAndCreatesOneTimePassword() throws Exception {
        String adminToken = TestAuthSupport.tokenFor(admin, null);
        String userToken = TestAuthSupport.tokenFor(user, null);

        // 非系统管理员 403
        mvc.perform(get("/api/admin/users").header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        // 无身份 401
        mvc.perform(get("/api/admin/users")).andExpect(status().isUnauthorized());

        // SYSTEM_ADMIN 创建用户：一次性初始密码只出现一次，forcePasswordChange=true
        String newTag = tag + "-created";
        MvcResult created = mvc.perform(post("/api/admin/users").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + newTag + "\",\"email\":\"" + newTag + "@test.invalid\",\"displayName\":\"创建用户\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.user.forcePasswordChange").value(true))
                .andExpect(jsonPath("$.data.oneTimePassword").isNotEmpty())
                .andReturn();
        JsonNode body = json.readTree(created.getResponse().getContentAsString());
        String oneTimePassword = body.get("data").get("oneTimePassword").asText();
        UUID createdId = UUID.fromString(body.get("data").get("user").get("id").asText());

        // 用户名/邮箱重复 -> 409
        mvc.perform(post("/api/admin/users").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + newTag + "\",\"displayName\":\"重复\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("IDENTIFIER_EXISTS"));

        // 初始密码可登录；密码策略不满足时由 encodePassword 拒绝（422）
        MvcResult login = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"" + newTag + "\",\"password\":\"" + oneTimePassword + "\"}"))
                .andExpect(status().isOk()).andReturn();
        assertTrue(json.readTree(login.getResponse().getContentAsString())
                .get("data").get("user").get("forcePasswordChange").asBoolean());
        String createdRefreshToken = json.readTree(login.getResponse().getContentAsString())
                .get("data").get("refreshToken").asText();

        // 禁用用户即刻拒绝（过滤器每请求核对状态，ADR-002）
        mvc.perform(patch("/api/admin/users/" + createdId).header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"DISABLED\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("DISABLED"));
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + TestAuthSupport.tokenFor(createdId, null)))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + createdRefreshToken + "\"}"))
                // 管理员禁用用户已撤销该设备族；再次提交撤销令牌按既有契约视为重放。
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TOKEN_REUSE"));
        // 删除用户（无 OWNER 成员关系，允许）
        mvc.perform(delete("/api/admin/users/" + createdId).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNoContent());
        jdbc.update("DELETE FROM auth_refresh_token WHERE user_id=?", str(createdId));
        jdbc.update("DELETE FROM `user` WHERE id=?", str(createdId));
    }

    // ------------------------------------------------------------------ helpers

    private String loginAgain(String identifier, String password) throws Exception {
        MvcResult result = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"" + identifier + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk()).andReturn();
        return json.readTree(result.getResponse().getContentAsString()).get("data").get("refreshToken").asText();
    }

    private int countActiveRefresh(UUID userId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM auth_refresh_token WHERE user_id=? AND status='ACTIVE'", Integer.class, str(userId));
        return count == null ? 0 : count;
    }

    private void insertUser(UUID id, String name, String rawPassword) {
        LocalDateTime n = LocalDateTime.now();
        UserEntity u = new UserEntity();
        u.setId(id);
        u.setUsername(name);
        u.setEmail(name + "@test.invalid");
        u.setPasswordHash(passwordEncoder.encode(rawPassword));
        u.setDisplayName(name);
        u.setStatus("ACTIVE");
        u.setForcePasswordChange(false);
        u.setFailedLoginCount(0);
        u.setCreatedAt(n);
        u.setUpdatedAt(n);
        users.insert(u);
    }

    private void insertSystemAdmin(UUID id, String name) {
        insertUser(id, name, "Admin!Passw0rd9");
        jdbc.update("UPDATE `user` SET system_role='SYSTEM_ADMIN' WHERE id=?", str(id));
    }

    private static String str(UUID value) {
        return value.toString();
    }
}
