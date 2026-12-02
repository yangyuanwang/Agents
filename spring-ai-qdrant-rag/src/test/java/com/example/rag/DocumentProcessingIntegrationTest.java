package com.example.rag;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.rag.persistence.entity.DocumentVersionEntity;
import com.example.rag.persistence.entity.EmbeddingProfileEntity;
import com.example.rag.persistence.entity.FileObjectEntity;
import com.example.rag.persistence.entity.KnowledgeBaseEntity;
import com.example.rag.persistence.entity.ProcessingTaskEntity;
import com.example.rag.persistence.entity.TenantEntity;
import com.example.rag.persistence.entity.TenantMemberEntity;
import com.example.rag.persistence.entity.UserEntity;
import com.example.rag.dto.VectorSearchResult;
import com.example.rag.persistence.mapper.ChunkMapper;
import com.example.rag.persistence.mapper.DocumentMapper;
import com.example.rag.persistence.mapper.DocumentVersionMapper;
import com.example.rag.persistence.mapper.EmbeddingProfileMapper;
import com.example.rag.persistence.mapper.FileObjectMapper;
import com.example.rag.persistence.mapper.KnowledgeBaseMapper;
import com.example.rag.persistence.mapper.ProcessingTaskMapper;
import com.example.rag.persistence.mapper.TenantMapper;
import com.example.rag.persistence.mapper.TenantMemberMapper;
import com.example.rag.persistence.mapper.UserMapper;
import com.example.rag.service.LocalFileStorage;
import com.example.rag.service.RetrievalGate;
import com.example.rag.service.chunking.ChunkPlanningService;
import com.example.rag.service.processing.DocumentProcessingService;
import com.example.rag.service.processing.DocumentProcessingWorker;
import com.example.rag.service.processing.ProcessingTaskService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.rag.support.IntegrationTestCleanup;
import com.example.rag.support.TestAuthSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 解析 → 切片 → 索引 的端到端验证（真实 MySQL + 假 VectorStore，ADR-015/ADR-016）。
 *
 * <p>VectorStore 用 @MockBean 顶掉，本用例证明的是 MySQL 侧状态机、幂等与检索门禁；真实 Qdrant
 * 连通性由 QdrantVectorStoreRealIntegrationTest 负责。Worker 的定时轮询被 app.processing.enabled=false
 * 关掉，测试用 drainOnce 同步推进，避免与后台线程抢任务。</p>
 */
@SpringBootTest(properties = {
        "spring.autoconfigure.exclude=org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreAutoConfiguration",
        "spring.ai.openai.api-key=test-placeholder",
        "app.processing.enabled=false",
        "app.file.storage-root=./target/it-processing-files",
        "app.processing.chunk.target-characters=300",
        "app.processing.chunk.overlap-characters=40",
        "app.processing.chunk.max-characters=600",
        "app.processing.lease-seconds=120",
        "app.processing.retry-backoff-ms=60000"
})
@AutoConfigureMockMvc
class DocumentProcessingIntegrationTest {

    private static final String COLLECTION = "knowledge_base";

    @MockBean VectorStore vectorStore;

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc; @Autowired TenantMemberMapper tenantMembers;
    @Autowired UserMapper users;
    @Autowired TenantMapper tenants;
    @Autowired KnowledgeBaseMapper knowledgeBases;
    @Autowired DocumentMapper documents;
    @Autowired DocumentVersionMapper versions;
    @Autowired FileObjectMapper files;
    @Autowired ChunkMapper chunks;
    @Autowired ProcessingTaskMapper tasks;
    @Autowired EmbeddingProfileMapper profiles;
    @Autowired LocalFileStorage storage;
    @Autowired ProcessingTaskService taskService;
    @Autowired DocumentProcessingWorker worker;
    @Autowired RetrievalGate gate;

    UUID user, tenant, kb;
    String tag;
    final List<UUID> documentIds = new ArrayList<>();
    final List<UUID> versionIds = new ArrayList<>();
    Set<UUID> profilesBefore = Set.of();

    @BeforeEach
    void fixture() {
        IntegrationTestCleanup.cleanByPrefix(jdbc, "processing-it-");
        tag = "processing-it-" + UUID.randomUUID();
        user = UUID.randomUUID();
        tenant = UUID.randomUUID();
        kb = UUID.randomUUID();
        profilesBefore = new HashSet<>(jdbc.query("SELECT id FROM embedding_profile WHERE collection_name=?",
                (rs, n) -> UUID.fromString(rs.getString(1)), COLLECTION));
        LocalDateTime now = LocalDateTime.now();
        UserEntity u = new UserEntity();
        u.setId(user); u.setUsername(tag); u.setEmail(tag + "@test.invalid"); u.setPasswordHash("test");
        u.setDisplayName(tag); u.setStatus("ACTIVE"); u.setCreatedAt(now); u.setUpdatedAt(now);
        users.insert(u);
        TenantEntity t = new TenantEntity();
        t.setId(tenant); t.setName(tag); t.setStatus("ACTIVE"); t.setCreatedAt(now); t.setUpdatedAt(now);
        tenants.insert(t);
        KnowledgeBaseEntity k = new KnowledgeBaseEntity();
        k.setId(kb); k.setTenantId(tenant); k.setName(tag); k.setStatus("ACTIVE");
        k.setCreatedBy(user); k.setCreatedAt(now); k.setUpdatedAt(now);
        knowledgeBases.insert(k);
        TenantMemberEntity m = new TenantMemberEntity();
        m.setId(UUID.randomUUID()); m.setTenantId(tenant); m.setUserId(user);
        m.setRole("OWNER"); m.setStatus("ACTIVE"); m.setJoinedAt(now);
        m.setCreatedAt(now); m.setUpdatedAt(now);
        tenantMembers.insert(m);
        TestAuthSupport.useToken(user, tenant);
    }

    @AfterEach
    void cleanup() {
        TestAuthSupport.clear();
        for (UUID document : documentIds) jdbc.update("UPDATE document SET active_version_id=NULL WHERE id=?", str(document));
        for (String version : idsAsStrings()) {
            jdbc.update("DELETE FROM citation WHERE chunk_id IN (SELECT id FROM chunk WHERE document_version_id=?)", version);
            jdbc.update("DELETE FROM chunk_vector WHERE chunk_id IN (SELECT id FROM chunk WHERE document_version_id=?)", version);
            jdbc.update("DELETE FROM chunk WHERE document_version_id=?", version);
        }
        jdbc.update("DELETE FROM processing_task WHERE tenant_id=?", str(tenant));
        jdbc.update("DELETE FROM document_version WHERE document_id IN (" + placeholders(documentIds.size()) + ")", ids(documentIds));
        jdbc.update("DELETE FROM document WHERE knowledge_base_id=?", str(kb));
        jdbc.update("DELETE FROM file_object WHERE tenant_id=?", str(tenant));
        jdbc.update("DELETE FROM knowledge_base WHERE id=?", str(kb));
        cleanupCreatedProfiles();
        jdbc.update("DELETE FROM tenant_member WHERE tenant_id=?", str(tenant));
        jdbc.update("DELETE FROM tenant WHERE id=?", str(tenant));
        jdbc.update("DELETE FROM `user` WHERE id=?", str(user));
    }

    /** 默认 profile 是全库共享行（uq_profile_collection）：只清理本用例新建、且没有 KB 再指向它的那些。 */
    private void cleanupCreatedProfiles() {
        List<String> created = jdbc.queryForList("SELECT id FROM embedding_profile WHERE collection_name=?",
                        String.class, COLLECTION).stream()
                .filter(id -> !profilesBefore.contains(UUID.fromString(id))).toList();
        if (created.isEmpty()) return;
        jdbc.update("DELETE FROM embedding_profile WHERE id IN (" + placeholders(created.size()) + ") "
                + "AND NOT EXISTS (SELECT 1 FROM knowledge_base kb WHERE kb.active_embedding_profile_id = embedding_profile.id)",
                created.toArray());
    }

    @Test
    void uploadEnqueuesTaskAndWorkerIndexesChunksEndToEnd() throws Exception {
        UUID document = createDocument("manual");
        String text = "设备点检手册\n\n" + paragraph("泵体振动监测", 420) + "\n\n"
                + paragraph("润滑油更换周期", 420) + "\n\n" + paragraph("停机申报流程", 260);
        UUID file = createFile(text.getBytes(StandardCharsets.UTF_8));
        UUID version = createVersion(document, file, "manual.txt");

        // 1) 创建版本只入队，不碰模型
        ProcessingTaskEntity task = taskOf(version);
        assertNotNull(task, "创建版本必须登记 PROCESS_DOCUMENT_VERSION 任务");
        assertEquals(ProcessingTaskService.QUEUED, task.getStatus());
        assertEquals(5, task.getPriority());
        assertEquals(DocumentProcessingService.STATUS_UPLOADED, versions.selectById(version).getStatus());
        assertEquals(0, count("SELECT COUNT(*) FROM chunk WHERE document_version_id=?", str(version)));
        assertEquals(task.getId(), taskService.enqueue(ProcessingTaskService.RESOURCE_DOCUMENT_VERSION, version,
                ProcessingTaskService.TASK_PROCESS_VERSION, tenant, user, 5).getId(), "同一资源重复入队必须幂等");

        // 2) Worker 一轮跑完
        assertEquals(1, worker.drainOnce(5));

        DocumentVersionEntity processed = versions.selectById(version);
        assertEquals(DocumentProcessingService.STATUS_COMPLETED, processed.getStatus());
        assertNull(processed.getErrorCode());
        assertNotNull(processed.getProcessingConfig(), "processing_config 要留下切片参数快照");

        List<String> chunkIds = chunkIdsOf(version);
        assertEquals(5, chunkIds.size(), "target=300 / overlap=40 下这段 1112 字文本应切成 5 片");
        assertNoGapInCoverage(text, version);
        assertEquals(chunkIds.size(), count("SELECT COUNT(*) FROM chunk_vector WHERE index_status='INDEXED' AND embedding_profile_id=? AND chunk_id IN ("
                + placeholders(chunkIds.size()) + ")", merge(str(knowledgeBases.selectById(kb).getActiveEmbeddingProfileId()), toArray(chunkIds))));

        ProcessingTaskEntity done = tasks.selectById(task.getId());
        assertEquals(ProcessingTaskService.SUCCEEDED, done.getStatus());
        assertEquals("INDEXING_DONE", done.getStage());
        assertEquals(1, done.getAttemptCount());
        assertNull(done.getLeaseOwner(), "进入终态必须释放租约");
        assertNotNull(done.getCompletedAt());
        assertNotNull(done.getStartedAt());

        // 3) 向量写入：point id == chunk id，payload 带门禁与展示需要的键
        ArgumentCaptor<List<Document>> written = ArgumentCaptor.forClass(List.class);
        verify(vectorStore, atLeastOnce()).add(written.capture());
        List<String> pointIds = new ArrayList<>();
        for (List<Document> batch : written.getAllValues()) for (Document item : batch) pointIds.add(item.getId());
        assertEquals(sorted(chunkIds), sorted(pointIds), "写入向量库的 point id 必须等于 chunk 主键（ADR-006）");
        Map<String, Object> payload = written.getAllValues().get(0).get(0).getMetadata();
        assertEquals(version.toString(), payload.get("documentVersionId"));
        assertEquals(document.toString(), payload.get("documentId"));
        assertEquals(kb.toString(), payload.get("knowledgeBaseId"));
        assertEquals(tenant.toString(), payload.get("tenantId"));
        assertEquals("DOCUMENT_VERSION", payload.get("sourceType"));
        assertEquals("manual", payload.get("documentTitle"));
        assertEquals(ChunkIndexServiceAsserts.INDEXED, payload.get("indexStatus"));

        EmbeddingProfileEntity profile = profiles.selectById(knowledgeBases.selectById(kb).getActiveEmbeddingProfileId());
        assertNotNull(profile, "处理完成后 KB 应绑定默认 embedding profile");
        assertEquals(COLLECTION, profile.getCollectionName());
        assertEquals(768, profile.getDimensions());
        assertEquals("SYSTEM", profile.getScope());
        assertEquals(1, count("SELECT COUNT(*) FROM embedding_profile WHERE collection_name=?", COLLECTION),
                "uq_profile_collection 保证默认 profile 全库只有一条");

        // 4) 处理成功后才允许激活（此前版本永远停在 UPLOADED，激活必然 409）
        mvc.perform(put("/api/documents/" + document + "/active-version").contentType("application/json")
                        .content("{\"versionId\":\"" + version + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.activeVersionId").value(version.toString()));

        // 5) 切片目录接口
        mvc.perform(get("/api/documents/" + document + "/chunks").param("knowledgeBaseId", kb.toString())
                        .param("page", "1").param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(5))
                .andExpect(jsonPath("$.items.length()").value(5))
                .andExpect(jsonPath("$.items[0].chunkIndex").value(0))
                .andExpect(jsonPath("$.items[0].indexStatus").value("INDEXED"))
                .andExpect(jsonPath("$.items[0].contentSha256").isString())
                .andExpect(jsonPath("$.items[0].metadata.strategy").value(ChunkPlanningService.STRATEGY))
                .andExpect(jsonPath("$.documentId").value(document.toString()))
                .andExpect(jsonPath("$.documentVersionId").value(version.toString()))
                .andExpect(jsonPath("$.versionNo").value(1))
                .andExpect(jsonPath("$.versionStatus").value("COMPLETED"))
                .andExpect(jsonPath("$.embeddingProfileId").value(profile.getId().toString()));
        mvc.perform(get("/api/documents/" + document + "/chunks").param("knowledgeBaseId", UUID.randomUUID().toString()))
                .andExpect(status().isNotFound());

        // 6) 删除切片：向量点、状态行、文本行一起收尾
        UUID victim = UUID.fromString(chunkIds.get(1));
        mvc.perform(delete("/api/chunks/" + victim).param("knowledgeBaseId", kb.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(victim.toString()))
                .andExpect(jsonPath("$.indexRemoved").value(true))
                .andExpect(jsonPath("$.chunkRowDeleted").value(true))
                .andExpect(jsonPath("$.retainedForCitations").value(0))
                .andExpect(jsonPath("$.cleanupScheduled").value(false));
        assertEquals(0, count("SELECT COUNT(*) FROM chunk WHERE id=?", str(victim)));
        assertEquals(0, count("SELECT COUNT(*) FROM chunk_vector WHERE chunk_id=?", str(victim)));
        verify(vectorStore, atLeastOnce()).delete(List.of(victim.toString()));
        mvc.perform(get("/api/documents/" + document + "/chunks").param("knowledgeBaseId", kb.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(4));
        mvc.perform(delete("/api/chunks/" + UUID.randomUUID()).param("knowledgeBaseId", kb.toString()))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/chunks/" + UUID.fromString(chunkIds.get(2))).param("knowledgeBaseId", UUID.randomUUID().toString()))
                .andExpect(status().isNotFound());

        // 7) 文档逻辑删除后切片接口一并 404（DocumentEntity 无 @TableLogic，靠服务层判定）
        mvc.perform(delete("/api/documents/" + document).param("knowledgeBaseId", kb.toString()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/documents/" + document + "/chunks").param("knowledgeBaseId", kb.toString()))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/chunks/" + UUID.fromString(chunkIds.get(0))).param("knowledgeBaseId", kb.toString()))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/chunks/" + UUID.fromString(chunkIds.get(0)) + "/reindex").param("knowledgeBaseId", kb.toString()))
                .andExpect(status().isNotFound());
    }

    @Test
    void replayIsIdempotentAndMissingFileFailsTerminally() throws Exception {
        UUID document = createDocument("retry");
        UUID file = createFile(paragraph("重复处理", 500).getBytes(StandardCharsets.UTF_8));
        UUID version = createVersion(document, file, "retry.txt");

        assertEquals(1, worker.drainOnce(5));
        List<String> first = chunkIdsOf(version);
        assertEquals(2, first.size());
        verify(vectorStore, times(1)).add(anyList());
        assertEquals(0, worker.drainOnce(5), "SUCCEEDED 的任务不会被重复领取");
        assertEquals(first, chunkIdsOf(version));

        // 手工重放同一任务：chunk 靠 INSERT IGNORE 保持不变，已 INDEXED 的切片不再 embed
        jdbc.update("UPDATE processing_task SET status='QUEUED', stage=NULL, attempt_count=0, available_at=NOW(3) WHERE resource_id=?", str(version));
        assertEquals(1, worker.drainOnce(5));
        assertEquals(first, chunkIdsOf(version), "重放不得产生新切片或改变顺序");
        assertEquals(2, count("SELECT COUNT(*) FROM chunk_vector WHERE chunk_id IN (?,?)", first.get(0), first.get(1)));
        assertEquals(DocumentProcessingService.STATUS_COMPLETED, versions.selectById(version).getStatus());
        verify(vectorStore, times(1)).add(anyList());

        // 文件字节丢失：非重试错误一次即终态，任务不再回到 QUEUED
        UUID doc2 = createDocument("lost-file");
        UUID file2 = createFile("记录本次停机原因".getBytes(StandardCharsets.UTF_8));
        UUID version2 = createVersion(doc2, file2, "lost.txt");
        Files.deleteIfExists(storage.resolve(files.selectById(file2).getStorageKey()));
        assertEquals(1, worker.drainOnce(5));
        DocumentVersionEntity failed = versions.selectById(version2);
        assertEquals(DocumentProcessingService.STATUS_FAILED, failed.getStatus());
        assertEquals("FILE_MISSING", failed.getErrorCode());
        assertNotNull(failed.getErrorMessage());
        ProcessingTaskEntity task = taskOf(version2);
        assertEquals(ProcessingTaskService.FAILED, task.getStatus());
        assertEquals("PARSING_FAILED", task.getStage());
        assertNotNull(task.getCompletedAt());
        assertEquals(0, count("SELECT COUNT(*) FROM chunk WHERE document_version_id=?", str(version2)));
        assertEquals(0, taskService.findClaimable(10).size(), "非重试失败的终态任务不得再次领取");
    }

    @Test
    void retrievalGateRejectsEveryStaleVectorHit() throws Exception {
        UUID document = createDocument("gate");
        UUID file = createFile(paragraph("门禁测试正文", 500).getBytes(StandardCharsets.UTF_8));
        UUID version = createVersion(document, file, "gate.txt");
        assertEquals(1, worker.drainOnce(5));
        // DR-12：只有活动版本参与检索，先激活再验证门禁
        mvc.perform(put("/api/documents/" + document + "/active-version").contentType("application/json")
                .content("{\"versionId\":\"" + version + "\"}")).andExpect(status().isOk());
        List<String> chunkIds = chunkIdsOf(version);
        UUID profileId = knowledgeBases.selectById(kb).getActiveEmbeddingProfileId();
        assertNotNull(profileId);

        assertEquals(0, gate.filter(List.of()).hits().size());
        assertEquals(0, gate.filter(null).rejectedCount());
        // 历史手工写入的片段（没有 chunkId）原样放行
        VectorSearchResult legacy = new VectorSearchResult(UUID.randomUUID().toString(), "旧的 vector/add 片段", 0.8,
                Map.of("tenantId", tenant.toString(), "category", "note"));
        assertEquals(1, gate.filter(List.of(legacy)).hits().size());

        VectorSearchResult good = new VectorSearchResult(chunkIds.get(0), "正常切片", 0.9, metadata(version, chunkIds.get(0), profileId));
        RetrievalGate.Outcome clean = gate.filter(List.of(good));
        assertEquals(1, clean.hits().size());
        assertEquals(0, clean.rejectedCount());

        // 索引未就绪（含 PENDING 与缺行）
        jdbc.update("UPDATE chunk_vector SET index_status='PENDING' WHERE chunk_id=?", chunkIds.get(1));
        assertEquals(RetrievalGate.INDEX_NOT_READY, onlyReason(gate.filter(List.of(
                new VectorSearchResult(chunkIds.get(1), "未索引", 0.9, metadata(version, chunkIds.get(1), profileId))))));
        jdbc.update("DELETE FROM chunk_vector WHERE chunk_id=?", chunkIds.get(1));
        assertEquals(RetrievalGate.INDEX_NOT_READY, onlyReason(gate.filter(List.of(
                new VectorSearchResult(chunkIds.get(1), "缺状态行", 0.9, metadata(version, chunkIds.get(1), profileId))))));
        jdbc.update("INSERT INTO chunk_vector (chunk_id, embedding_profile_id, index_status, created_at, updated_at) VALUES (?,?, 'INDEXED', NOW(3), NOW(3))",
                chunkIds.get(1), str(profileId));

        // 向量来自另一个 profile
        assertEquals(RetrievalGate.INDEX_NOT_READY, onlyReason(gate.filter(List.of(
                new VectorSearchResult(chunkIds.get(1), "别的向量空间", 0.9, metadata(version, chunkIds.get(1), UUID.randomUUID()))))));

        // 切片行已被物理清理
        assertEquals(RetrievalGate.CHUNK_MISSING, onlyReason(gate.filter(List.of(
                new VectorSearchResult(str(UUID.randomUUID()), "已清理", 0.9, metadata(version, UUID.randomUUID(), profileId))))));

        // 版本记录不存在
        assertEquals(RetrievalGate.VERSION_UNAVAILABLE, onlyReason(gate.filter(List.of(
                new VectorSearchResult(chunkIds.get(0), "孤儿", 0.9, metadata(UUID.randomUUID(), chunkIds.get(0), profileId))))));

        // 切换到新的活动版本后，旧版本命中全部拒绝
        UUID file2 = createFile(paragraph("第二版正文", 500).getBytes(StandardCharsets.UTF_8));
        UUID version2 = createVersion(document, file2, "gate-v2.txt");
        assertEquals(1, worker.drainOnce(5));
        List<String> v2Chunks = chunkIdsOf(version2);
        mvc.perform(put("/api/documents/" + document + "/active-version").contentType("application/json")
                .content("{\"versionId\":\"" + version2 + "\"}")).andExpect(status().isOk());
        Map<String, Integer> rejected = gate.filter(List.of(good,
                new VectorSearchResult(v2Chunks.get(0), "新版命中", 0.9, metadata(version2, v2Chunks.get(0), profileId)))).rejected();
        assertEquals(Map.of(RetrievalGate.NOT_ACTIVE_VERSION, 1), rejected);
        assertEquals(1, gate.filter(List.of(new VectorSearchResult(v2Chunks.get(0), "新版命中", 0.9,
                metadata(version2, v2Chunks.get(0), profileId)))).hits().size());

        // 文档逻辑删除：门禁立刻生效，物理清理由 DELETE_DOCUMENT_INDEX 任务补做
        mvc.perform(delete("/api/documents/" + document).param("knowledgeBaseId", kb.toString())).andExpect(status().isNoContent());
        assertEquals(2, gate.filter(List.of(
                new VectorSearchResult(chunkIds.get(0), "旧版", 0.9, metadata(version, chunkIds.get(0), profileId)),
                new VectorSearchResult(v2Chunks.get(0), "新版", 0.9, metadata(version2, v2Chunks.get(0), profileId))))
                .rejected().get(RetrievalGate.DOCUMENT_DELETED));
        assertTrue(taskService.hasOpenTask(ProcessingTaskService.RESOURCE_DOCUMENT, document));
        assertEquals(1, worker.drainOnce(5));
        assertEquals(0, count("SELECT COUNT(*) FROM chunk WHERE document_version_id IN (?,?)", str(version), str(version2)));
        assertEquals(ProcessingTaskService.SUCCEEDED, taskOf(document).getStatus());
        ArgumentCaptor<List<String>> dropped = ArgumentCaptor.forClass(List.class);
        verify(vectorStore, atLeastOnce()).delete(dropped.capture());
        long removedPoints = dropped.getAllValues().stream().flatMap(List::stream).distinct().count();
        assertEquals(4, removedPoints, "两个版本共 4 个切片点应在这轮清理中全部删除");
    }

    // ---------------------------------------------------------------- helpers

    private Map<String, Object> metadata(UUID versionId, String chunkId, UUID profileId) {
        return Map.of("chunkId", chunkId, "documentVersionId", versionId.toString(),
                "embeddingProfileId", profileId.toString(), "indexStatus", "INDEXED");
    }

    private Map<String, Object> metadata(UUID versionId, UUID chunkId, UUID profileId) {
        return metadata(versionId, chunkId.toString(), profileId);
    }

    private String onlyReason(RetrievalGate.Outcome outcome) {
        assertEquals(0, outcome.hits().size(), "被拒绝的命中不得返回给调用方");
        assertEquals(1, outcome.rejected().size(), String.valueOf(outcome.rejected()));
        return outcome.rejected().keySet().iterator().next();
    }

    /** 切片必须覆盖归一化全文且互不空洞：startChar/endChar 直接来自 chunk.metadata。 */
    private void assertNoGapInCoverage(String text, UUID version) throws Exception {
        boolean[] covered = new boolean[text.length()];
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT chunk_index, metadata FROM chunk WHERE document_version_id=? ORDER BY chunk_index", str(version));
        assertEquals(5, rows.size());
        for (Map<String, Object> row : rows) {
            JsonNode meta = json.readTree(String.valueOf(row.get("metadata")));
            int start = meta.get("startChar").asInt();
            int end = meta.get("endChar").asInt();
            assertTrue(start >= 0 && end > start && end <= text.length(), "非法字符区间 " + start + ".." + end);
            for (int i = start; i < end; i++) covered[i] = true;
        }
        for (int i = 0; i < covered.length; i++) {
            assertTrue(covered[i], "切片没有覆盖第 " + i + " 个字符：" + text.charAt(i));
        }
    }

    private ProcessingTaskEntity taskOf(UUID resourceId) {
        return tasks.selectOne(new LambdaQueryWrapper<ProcessingTaskEntity>()
                .eq(ProcessingTaskEntity::getResourceId, resourceId)
                .orderByDesc(ProcessingTaskEntity::getCreatedAt).last("LIMIT 1"));
    }

    private List<String> chunkIdsOf(UUID versionId) {
        return jdbc.query("SELECT id FROM chunk WHERE document_version_id=? ORDER BY chunk_index",
                (rs, n) -> rs.getString(1), str(versionId));
    }

    private String paragraph(String head, int characters) {
        StringBuilder sb = new StringBuilder(head).append('：');
        while (sb.length() < characters) sb.append("内容字");
        return sb.substring(0, characters);
    }

    private UUID createDocument(String name) throws Exception {
        mvc.perform(post("/api/documents").contentType("application/json")
                        .content("{\"knowledgeBaseId\":\"" + kb + "\",\"displayName\":\"" + name + "\"}"))
                .andExpect(status().isCreated());
        UUID id = jdbc.queryForObject("SELECT id FROM document WHERE knowledge_base_id=? AND display_name=? ORDER BY created_at DESC LIMIT 1",
                (rs, n) -> UUID.fromString(rs.getString(1)), str(kb), name);
        documentIds.add(id);
        return id;
    }

    private UUID createFile(byte[] content) throws Exception {
        String key = storage.newStorageKey();
        Path path = storage.resolve(key);
        Files.createDirectories(path.getParent());
        Files.write(path, content);
        FileObjectEntity f = new FileObjectEntity();
        f.setId(UUID.randomUUID());
        f.setTenantId(tenant);
        f.setStorageKey(key);
        f.setSha256(MessageDigest.getInstance("SHA-256").digest(content));
        f.setByteSize((long) content.length);
        f.setMediaType("text/plain");
        f.setStorageStatus("AVAILABLE");
        f.setCreatedAt(LocalDateTime.now());
        f.setUpdatedAt(f.getCreatedAt());
        files.insert(f);
        return f.getId();
    }

    private UUID createVersion(UUID document, UUID file, String original) throws Exception {
        var result = mvc.perform(post("/api/documents/" + document + "/versions").contentType("application/json")
                        .content("{\"fileObjectId\":\"" + file + "\",\"originalFilename\":\"" + original + "\"}"))
                .andExpect(status().isCreated()).andReturn();
        UUID id = UUID.fromString(json.readTree(result.getResponse().getContentAsString()).get("id").asText());
        versionIds.add(id);
        return id;
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private List<String> idsAsStrings() {
        List<String> values = new ArrayList<>(versionIds.size());
        for (UUID id : versionIds) values.add(id.toString());
        return values;
    }

    private static String str(UUID id) { return id == null ? null : id.toString(); }

    private static Object[] ids(List<UUID> values) {
        return values.stream().map(UUID::toString).toArray();
    }

    private static Object[] toArray(List<String> values) { return values.toArray(); }

    private static Object[] merge(Object head, Object[] tail) {
        Object[] all = new Object[tail.length + 1];
        all[0] = head;
        System.arraycopy(tail, 0, all, 1, tail.length);
        return all;
    }

    private static List<String> sorted(List<String> values) {
        List<String> copy = new ArrayList<>(values);
        java.util.Collections.sort(copy);
        return copy;
    }

    private static String placeholders(int count) {
        return String.join(",", java.util.Collections.nCopies(Math.max(1, count), "?"));
    }

    /** 与 ChunkIndexService 的状态常量对齐，避免测试里写死字符串后与生产漂移。 */
    private static final class ChunkIndexServiceAsserts {
        static final String INDEXED = com.example.rag.service.processing.ChunkIndexService.INDEXED;

        private ChunkIndexServiceAsserts() { }
    }
}
