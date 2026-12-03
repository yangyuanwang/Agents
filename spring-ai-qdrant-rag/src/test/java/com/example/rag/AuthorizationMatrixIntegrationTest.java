package com.example.rag;

import com.example.rag.persistence.FlywayBootstrapIntegrationTest.TestDatabase;
import com.example.rag.persistence.entity.KnowledgeBaseEntity;
import com.example.rag.persistence.entity.KnowledgeBaseMemberEntity;
import com.example.rag.persistence.entity.DocumentEntity;
import com.example.rag.persistence.entity.TenantEntity;
import com.example.rag.persistence.entity.TenantMemberEntity;
import com.example.rag.persistence.entity.UserEntity;
import com.example.rag.service.AuthService;
import com.example.rag.persistence.mapper.KnowledgeBaseMapper;
import com.example.rag.persistence.mapper.KnowledgeBaseMemberMapper;
import com.example.rag.persistence.mapper.DocumentMapper;
import com.example.rag.persistence.mapper.TenantMapper;
import com.example.rag.persistence.mapper.TenantMemberMapper;
import com.example.rag.persistence.mapper.UserMapper;
import com.example.rag.service.AccessControlService;
import com.example.rag.support.TestAuthSupport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.DynamicTest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * S1-03 route authorization evidence. Each protected API mapping is exercised anonymously;
 * management and tenant/KB resource boundaries are then tested against isolated current-schema fixtures.
 */
@SpringBootTest(properties = {
        "spring.autoconfigure.exclude=org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreAutoConfiguration",
        "spring.ai.openai.api-key=test-placeholder",
        "app.processing.enabled=false"})
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "S1_FLYWAY_TEST_URL", matches = "jdbc:mysql://.*")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AuthorizationMatrixIntegrationTest {
    private static TestDatabase isolatedDatabase;

    @BeforeAll
    static void prepareIsolatedDatabase() { isolatedDatabase(); }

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
                isolatedDatabase = TestDatabase.create("s1_03_acl_");
                isolatedDatabase.applyCurrentSnapshot();
                isolatedDatabase.flyway().baseline();
            } catch (Exception e) {
                throw new IllegalStateException("Could not prepare isolated S1-03 authorization schema", e);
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
    @Autowired KnowledgeBaseMapper knowledgeBases;
    @Autowired KnowledgeBaseMemberMapper kbMembers;
    @Autowired DocumentMapper documents;
    @Autowired PasswordEncoder passwordEncoder;

    private UUID ownerA, memberA, systemAdmin, ownerB, tenantA, tenantB, kbA, kbB;
    private UUID invitedUser;

    @BeforeEach
    void fixture() {
        LocalDateTime now = LocalDateTime.now();
        ownerA = UUID.randomUUID(); memberA = UUID.randomUUID();
        systemAdmin = UUID.randomUUID(); ownerB = UUID.randomUUID();
        invitedUser = UUID.randomUUID();
        tenantA = UUID.randomUUID(); tenantB = UUID.randomUUID();
        kbA = UUID.randomUUID(); kbB = UUID.randomUUID();
        insertUser(ownerA, "OWNER", null, now);
        insertUser(memberA, "MEMBER", null, now);
        insertUser(systemAdmin, "SYSTEM_ADMIN", "SYSTEM_ADMIN", now);
        insertUser(ownerB, "OWNER_B", null, now);
        insertUser(invitedUser, "INVITED", null, now);
        insertTenant(tenantA, "tenant-a", now);
        insertTenant(tenantB, "tenant-b", now);
        insertTenantMember(tenantA, ownerA, "OWNER", now);
        insertTenantMember(tenantA, memberA, "MEMBER", now);
        insertTenantMember(tenantB, ownerB, "OWNER", now);
        insertKb(kbA, tenantA, ownerA, now);
        insertKb(kbB, tenantB, ownerB, now);
        insertKbMember(kbA, tenantA, ownerA, now);
        insertKbMember(kbB, tenantB, ownerB, now);
    }

    @TestFactory
    Stream<DynamicTest> everyProtectedApiRouteRequiresAuthentication() {
        List<Route> routes = protectedRoutes();
        assertEquals(48, routes.size(), "route inventory must stay aligned with the 48 protected /api mappings");
        Stream<DynamicTest> api = routes.stream().map(route -> DynamicTest.dynamicTest(
                route.method + " " + route.path + " requires authentication", () -> {
                    var result = mvc.perform(request(route.method, route.path))
                            .andExpect(status().isUnauthorized())
                            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                            .andExpect(header().exists("X-Trace-Id"))
                            .andReturn();
                    String traceId = result.getResponse().getHeader("X-Trace-Id");
                    org.junit.jupiter.api.Assertions.assertEquals(traceId,
                            new com.fasterxml.jackson.databind.ObjectMapper().readTree(result.getResponse().getContentAsString())
                                    .get("traceId").asText());
                }));
        return Stream.concat(api, Stream.of(DynamicTest.dynamicTest("GET /actuator/info requires authentication", () ->
                mvc.perform(get("/actuator/info")).andExpect(status().isUnauthorized()))));
    }

    @Test
    void allGlobalManagementRoutesRejectAnAuthenticatedNonAdministrator() throws Exception {
        var bearer = TestAuthSupport.bearer(memberA, tenantA);
        UUID target = UUID.randomUUID();
        List<MockHttpServletRequestBuilder> requests = List.of(
                post("/api/admin/tenants").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"denied\",\"slug\":\"denied-" + UUID.randomUUID().toString().substring(0, 8)
                                + "\",\"ownerUserId\":\"" + ownerA + "\"}"),
                get("/api/admin/tenants?page=1&size=20"),
                patch("/api/admin/tenants/" + target).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"denied\"}"),
                delete("/api/admin/tenants/" + target),
                get("/api/admin/users?page=1&size=20"),
                post("/api/admin/users").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"denied-" + UUID.randomUUID().toString().substring(0, 8) + "\",\"displayName\":\"Denied\"}"),
                patch("/api/admin/users/" + target).contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"Denied\"}"),
                delete("/api/admin/users/" + target),
                post("/api/admin/users/" + target + "/reset-password")
        );
        for (MockHttpServletRequestBuilder request : requests) {
            mvc.perform(request.with(bearer)).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        }
        assertEquals(9, jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE actor_user_id=? AND outcome='DENIED' AND action='SYSTEM_ADMIN_ACCESS_DENIED'",
                Integer.class, str(memberA)));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE actor_user_id=? AND outcome='DENIED' AND action='SYSTEM_ADMIN_ACCESS_DENIED' AND details IS NOT NULL",
                Integer.class, str(memberA)), "denial audit records must not copy request bodies or credentials");
    }

    @Test
    void systemAdminCanCreateUsersAndOneTimeCredentialsStayOutOfAuditDetails() throws Exception {
        String username = "s1-03-created-" + UUID.randomUUID().toString().substring(0, 8);
        String password = "Secret-Only-In-Response-123!";
        mvc.perform(post("/api/admin/users").with(TestAuthSupport.bearer(systemAdmin, null))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"displayName\":\"Matrix user\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.oneTimePassword").value(password));
        String details = jdbc.queryForObject("SELECT details FROM audit_log WHERE actor_user_id=? AND action='USER_CREATED' ORDER BY created_at DESC LIMIT 1",
                String.class, str(systemAdmin));
        org.junit.jupiter.api.Assertions.assertNotNull(details);
        org.junit.jupiter.api.Assertions.assertFalse(details.contains(password));
        org.junit.jupiter.api.Assertions.assertFalse(details.contains(username));
    }

    @Test
    void memberWithoutKbGrantIsDeniedOnEveryKbResourceControllerRoute() throws Exception {
        var bearer = TestAuthSupport.bearer(memberA, tenantA);
        UUID resource = UUID.randomUUID(), version = UUID.randomUUID(), target = UUID.randomUUID();
        insertDocument(resource, tenantA, kbA, ownerA);
        MockMultipartFile file = new MockMultipartFile("file", "denied.txt", "text/plain", "denied".getBytes());
        List<MockHttpServletRequestBuilder> requests = new ArrayList<>();
        requests.add(get("/api/knowledge-bases/" + kbA));
        requests.add(put("/api/knowledge-bases/" + kbA).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"));
        requests.add(delete("/api/knowledge-bases/" + kbA));
        requests.add(get("/api/knowledge-bases/" + kbA + "/members"));
        requests.add(post("/api/knowledge-bases/" + kbA + "/members").contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":\"" + target + "\",\"role\":\"VIEWER\"}"));
        requests.add(patch("/api/knowledge-bases/" + kbA + "/members/" + target).contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"VIEWER\"}"));
        requests.add(delete("/api/knowledge-bases/" + kbA + "/members/" + target));
        requests.add(post("/api/documents").contentType(MediaType.APPLICATION_JSON).content("{\"knowledgeBaseId\":\"" + kbA + "\",\"displayName\":\"x\"}"));
        requests.add(get("/api/documents?knowledgeBaseId=" + kbA));
        requests.add(get("/api/documents/" + resource + "?knowledgeBaseId=" + kbA));
        requests.add(put("/api/documents/" + resource + "?knowledgeBaseId=" + kbA).contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"x\"}"));
        requests.add(delete("/api/documents/" + resource + "?knowledgeBaseId=" + kbA));
        requests.add(post("/api/documents/" + resource + "/versions").contentType(MediaType.APPLICATION_JSON).content("{\"fileObjectId\":\"" + UUID.randomUUID() + "\"}"));
        requests.add(get("/api/documents/" + resource + "/versions"));
        requests.add(get("/api/documents/" + resource + "/versions/" + version));
        requests.add(put("/api/documents/" + resource + "/active-version").contentType(MediaType.APPLICATION_JSON).content("{\"versionId\":\"" + version + "\"}"));
        requests.add(multipart("/api/files/upload").file(file).param("knowledgeBaseId", str(kbA)));
        requests.add(get("/api/files/" + resource + "?knowledgeBaseId=" + kbA));
        requests.add(get("/api/documents/" + resource + "/chunks?knowledgeBaseId=" + kbA));
        requests.add(delete("/api/chunks/" + resource + "?knowledgeBaseId=" + kbA));
        requests.add(post("/api/chunks/" + resource + "/reindex?knowledgeBaseId=" + kbA));
        requests.add(post("/api/conversations").contentType(MediaType.APPLICATION_JSON).content("{\"knowledgeBaseId\":\"" + kbA + "\"}"));

        assertEquals(22, requests.size(), "all KB, KB-member, document, file, chunk and conversation-create routes are listed");
        for (MockHttpServletRequestBuilder request : requests) {
            mvc.perform(request.with(bearer)).andExpect(status().isForbidden());
        }
        mvc.perform(get("/api/knowledge-bases").with(bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(0));
        mvc.perform(get("/api/conversations").with(bearer)).andExpect(status().isOk());
        var ownedConversation = mvc.perform(post("/api/conversations").with(TestAuthSupport.bearer(ownerA, tenantA))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"knowledgeBaseId\":\"" + kbA + "\"}"))
                .andExpect(status().isCreated()).andReturn();
        String conversationId = json.readTree(ownedConversation.getResponse().getContentAsString()).get("id").asText();
        mvc.perform(get("/api/conversations/" + conversationId).with(bearer)).andExpect(status().isNotFound());
        mvc.perform(post("/api/chat/stream").with(bearer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"conversationId\":\"" + conversationId + "\",\"message\":\"hello\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/vector/add").with(bearer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":\"x\",\"content\":\"x\",\"category\":\"x\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void crossTenantKbIdentifiersAreNotEnumerableAcrossEveryKbResourceRoute() throws Exception {
        var bearer = TestAuthSupport.bearer(memberA, tenantA);
        UUID resource = UUID.randomUUID(), version = UUID.randomUUID(), target = UUID.randomUUID();
        insertDocument(resource, tenantB, kbB, ownerB);
        MockMultipartFile file = new MockMultipartFile("file", "foreign.txt", "text/plain", "x".getBytes());
        List<MockHttpServletRequestBuilder> requests = List.of(
                get("/api/knowledge-bases/" + kbB),
                put("/api/knowledge-bases/" + kbB).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"),
                delete("/api/knowledge-bases/" + kbB),
                get("/api/knowledge-bases/" + kbB + "/members"),
                post("/api/knowledge-bases/" + kbB + "/members").contentType(MediaType.APPLICATION_JSON).content("{\"userId\":\"" + target + "\",\"role\":\"VIEWER\"}"),
                patch("/api/knowledge-bases/" + kbB + "/members/" + target).contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"VIEWER\"}"),
                delete("/api/knowledge-bases/" + kbB + "/members/" + target),
                post("/api/documents").contentType(MediaType.APPLICATION_JSON).content("{\"knowledgeBaseId\":\"" + kbB + "\",\"displayName\":\"x\"}"),
                get("/api/documents?knowledgeBaseId=" + kbB),
                get("/api/documents/" + resource + "?knowledgeBaseId=" + kbB),
                put("/api/documents/" + resource + "?knowledgeBaseId=" + kbB).contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"x\"}"),
                delete("/api/documents/" + resource + "?knowledgeBaseId=" + kbB),
                post("/api/documents/" + resource + "/versions").contentType(MediaType.APPLICATION_JSON).content("{\"fileObjectId\":\"" + UUID.randomUUID() + "\"}"),
                get("/api/documents/" + resource + "/versions"),
                get("/api/documents/" + resource + "/versions/" + version),
                put("/api/documents/" + resource + "/active-version").contentType(MediaType.APPLICATION_JSON).content("{\"versionId\":\"" + version + "\"}"),
                multipart("/api/files/upload").file(file).param("knowledgeBaseId", str(kbB)),
                get("/api/files/" + resource + "?knowledgeBaseId=" + kbB),
                get("/api/documents/" + resource + "/chunks?knowledgeBaseId=" + kbB),
                delete("/api/chunks/" + resource + "?knowledgeBaseId=" + kbB),
                post("/api/chunks/" + resource + "/reindex?knowledgeBaseId=" + kbB)
        );
        assertEquals(21, requests.size(), "cross-tenant matrix covers every endpoint whose request selects a KB");
        for (MockHttpServletRequestBuilder request : requests) {
            mvc.perform(request.with(bearer)).andExpect(status().isNotFound());
        }
        mvc.perform(get("/api/tenants/" + tenantB + "/members").with(bearer))
                .andExpect(status().isForbidden());
    }

    @Test
    void systemAdminDoesNotBypassTenantContentMembershipAndHealthDetailsAreRestricted() throws Exception {
        mvc.perform(get("/api/knowledge-bases/" + kbA).with(TestAuthSupport.bearer(systemAdmin, tenantA)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/actuator/health")).andExpect(status().isOk()).andExpect(jsonPath("$.components").doesNotExist());
        mvc.perform(get("/actuator/health").with(TestAuthSupport.bearer(memberA, tenantA)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.components").doesNotExist());
        mvc.perform(get("/actuator/health").with(TestAuthSupport.bearer(systemAdmin, null)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.components").exists());
    }

    @Test
    void disabledTenantCannotActivateAnInvitation() throws Exception {
        String rawToken = "s1-03-invitation-token";
        TenantMemberEntity invitation = new TenantMemberEntity();
        invitation.setId(UUID.randomUUID()); invitation.setTenantId(tenantA); invitation.setUserId(invitedUser);
        invitation.setRole("MEMBER"); invitation.setStatus("INVITED"); invitation.setInvitedBy(ownerA);
        invitation.setInvitationTokenHash(AuthService.sha256Hex(rawToken));
        invitation.setInvitationExpiresAt(LocalDateTime.now().plusHours(1));
        invitation.setCreatedAt(LocalDateTime.now()); invitation.setUpdatedAt(LocalDateTime.now());
        tenantMembers.insert(invitation);
        jdbc.update("UPDATE tenant SET status='DISABLED' WHERE id=?", str(tenantA));

        mvc.perform(post("/api/tenants/" + tenantA + "/invitations/" + rawToken + "/accept")
                        .with(TestAuthSupport.bearer(invitedUser, null)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
        assertEquals("INVITED", jdbc.queryForObject("SELECT status FROM tenant_member WHERE id=?", String.class,
                str(invitation.getId())));
    }

    @Test
    void roleRanksPreserveApprovedTenantAndKnowledgeBaseOrdering() {
        assertEquals(3, AccessControlService.roleRank("OWNER"));
        assertEquals(2, AccessControlService.roleRank("ADMIN"));
        assertEquals(1, AccessControlService.roleRank("MEMBER"));
        assertEquals(3, AccessControlService.kbRoleRank("KB_ADMIN"));
        assertEquals(2, AccessControlService.kbRoleRank("EDITOR"));
        assertEquals(1, AccessControlService.kbRoleRank("VIEWER"));
    }

    private void insertUser(UUID id, String username, String role, LocalDateTime now) {
        UserEntity user = new UserEntity();
        user.setId(id); user.setUsername("s1_03_" + username + "_" + id.toString().substring(0, 8));
        user.setEmail(user.getUsername() + "@test.invalid");
        user.setPasswordHash(passwordEncoder.encode("Passw0rd!Strong1"));
        user.setDisplayName(username); user.setStatus("ACTIVE"); user.setForcePasswordChange(false);
        user.setFailedLoginCount(0); user.setSystemRole(role); user.setCreatedAt(now); user.setUpdatedAt(now);
        users.insert(user);
    }

    private void insertTenant(UUID id, String slug, LocalDateTime now) {
        String uniqueSlug = slug + "-" + id.toString().substring(0, 8);
        TenantEntity tenant = new TenantEntity(); tenant.setId(id); tenant.setName(uniqueSlug); tenant.setSlug(uniqueSlug);
        tenant.setStatus("ACTIVE"); tenant.setCreatedAt(now); tenant.setUpdatedAt(now); tenants.insert(tenant);
    }

    private void insertTenantMember(UUID tenantId, UUID userId, String role, LocalDateTime now) {
        TenantMemberEntity member = new TenantMemberEntity(); member.setId(UUID.randomUUID());
        member.setTenantId(tenantId); member.setUserId(userId); member.setRole(role); member.setStatus("ACTIVE");
        member.setJoinedAt(now); member.setCreatedAt(now); member.setUpdatedAt(now); tenantMembers.insert(member);
    }

    private void insertKb(UUID id, UUID tenantId, UUID ownerId, LocalDateTime now) {
        KnowledgeBaseEntity kb = new KnowledgeBaseEntity(); kb.setId(id); kb.setTenantId(tenantId);
        kb.setName("kb-" + id); kb.setStatus("ACTIVE"); kb.setCreatedBy(ownerId); kb.setIsDeleted(0);
        kb.setCreatedAt(now); kb.setUpdatedAt(now); knowledgeBases.insert(kb);
    }

    private void insertKbMember(UUID kbId, UUID tenantId, UUID userId, LocalDateTime now) {
        KnowledgeBaseMemberEntity member = new KnowledgeBaseMemberEntity(); member.setId(UUID.randomUUID());
        member.setTenantId(tenantId); member.setKnowledgeBaseId(kbId); member.setUserId(userId);
        member.setRole(AccessControlService.KB_ADMIN); member.setStatus("ACTIVE"); member.setCreatedBy(userId);
        member.setCreatedAt(now); member.setUpdatedAt(now); kbMembers.insert(member);
    }

    private void insertDocument(UUID id, UUID tenantId, UUID kbId, UUID createdBy) {
        LocalDateTime now = LocalDateTime.now();
        DocumentEntity document = new DocumentEntity(); document.setId(id); document.setTenantId(tenantId);
        document.setKnowledgeBaseId(kbId); document.setDisplayName("matrix-document"); document.setStatus("DRAFT");
        document.setCreatedBy(createdBy); document.setCreatedAt(now); document.setUpdatedAt(now);
        documents.insert(document);
    }

    private static MockHttpServletRequestBuilder request(String method, String path) {
        return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request(
                org.springframework.http.HttpMethod.valueOf(method), path);
    }

    private static String str(UUID value) { return value.toString(); }

    private static List<Route> protectedRoutes() {
        return List.of(
                new Route("GET", "/api/auth/me"), new Route("POST", "/api/auth/change-password"),
                new Route("POST", "/api/admin/tenants"), new Route("GET", "/api/admin/tenants"), new Route("PATCH", "/api/admin/tenants/00000000-0000-0000-0000-000000000001"), new Route("DELETE", "/api/admin/tenants/00000000-0000-0000-0000-000000000001"),
                new Route("GET", "/api/admin/users"), new Route("POST", "/api/admin/users"), new Route("PATCH", "/api/admin/users/00000000-0000-0000-0000-000000000001"), new Route("DELETE", "/api/admin/users/00000000-0000-0000-0000-000000000001"), new Route("POST", "/api/admin/users/00000000-0000-0000-0000-000000000001/reset-password"),
                new Route("GET", "/api/tenants"), new Route("POST", "/api/tenants/00000000-0000-0000-0000-000000000001/switch"), new Route("GET", "/api/tenants/00000000-0000-0000-0000-000000000001/members"), new Route("POST", "/api/tenants/00000000-0000-0000-0000-000000000001/members"), new Route("PATCH", "/api/tenants/00000000-0000-0000-0000-000000000001/members/00000000-0000-0000-0000-000000000002"), new Route("DELETE", "/api/tenants/00000000-0000-0000-0000-000000000001/members/00000000-0000-0000-0000-000000000002"), new Route("POST", "/api/tenants/00000000-0000-0000-0000-000000000001/invitations/test-token/accept"), new Route("POST", "/api/tenants/00000000-0000-0000-0000-000000000001/owner-transfer"),
                new Route("POST", "/api/knowledge-bases"), new Route("GET", "/api/knowledge-bases"), new Route("GET", "/api/knowledge-bases/00000000-0000-0000-0000-000000000001"), new Route("PUT", "/api/knowledge-bases/00000000-0000-0000-0000-000000000001"), new Route("DELETE", "/api/knowledge-bases/00000000-0000-0000-0000-000000000001"),
                new Route("GET", "/api/knowledge-bases/00000000-0000-0000-0000-000000000001/members"), new Route("POST", "/api/knowledge-bases/00000000-0000-0000-0000-000000000001/members"), new Route("PATCH", "/api/knowledge-bases/00000000-0000-0000-0000-000000000001/members/00000000-0000-0000-0000-000000000002"), new Route("DELETE", "/api/knowledge-bases/00000000-0000-0000-0000-000000000001/members/00000000-0000-0000-0000-000000000002"),
                new Route("POST", "/api/documents"), new Route("GET", "/api/documents?knowledgeBaseId=00000000-0000-0000-0000-000000000001"), new Route("GET", "/api/documents/00000000-0000-0000-0000-000000000001?knowledgeBaseId=00000000-0000-0000-0000-000000000002"), new Route("PUT", "/api/documents/00000000-0000-0000-0000-000000000001?knowledgeBaseId=00000000-0000-0000-0000-000000000002"), new Route("DELETE", "/api/documents/00000000-0000-0000-0000-000000000001?knowledgeBaseId=00000000-0000-0000-0000-000000000002"), new Route("POST", "/api/documents/00000000-0000-0000-0000-000000000001/versions"), new Route("GET", "/api/documents/00000000-0000-0000-0000-000000000001/versions"), new Route("GET", "/api/documents/00000000-0000-0000-0000-000000000001/versions/00000000-0000-0000-0000-000000000002"), new Route("PUT", "/api/documents/00000000-0000-0000-0000-000000000001/active-version"),
                new Route("POST", "/api/files/upload"), new Route("GET", "/api/files/00000000-0000-0000-0000-000000000001?knowledgeBaseId=00000000-0000-0000-0000-000000000002"),
                new Route("GET", "/api/documents/00000000-0000-0000-0000-000000000001/chunks?knowledgeBaseId=00000000-0000-0000-0000-000000000002"), new Route("DELETE", "/api/chunks/00000000-0000-0000-0000-000000000001?knowledgeBaseId=00000000-0000-0000-0000-000000000002"), new Route("POST", "/api/chunks/00000000-0000-0000-0000-000000000001/reindex?knowledgeBaseId=00000000-0000-0000-0000-000000000002"),
                new Route("POST", "/api/vector/add"), new Route("POST", "/api/vector/search"),
                new Route("POST", "/api/conversations"), new Route("GET", "/api/conversations"), new Route("GET", "/api/conversations/00000000-0000-0000-0000-000000000001"),
                new Route("POST", "/api/chat/stream"));
    }

    private record Route(String method, String path) { }
}
