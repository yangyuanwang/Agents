package com.example.rag.service.processing;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.rag.config.ProcessingProperties;
import com.example.rag.persistence.entity.EmbeddingProfileEntity;
import com.example.rag.persistence.entity.KnowledgeBaseEntity;
import com.example.rag.persistence.mapper.EmbeddingProfileMapper;
import com.example.rag.persistence.mapper.KnowledgeBaseMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * 解析知识库当前生效的 Embedding Profile（ADR-004/007 的 KB 指针）。
 *
 * <p>KB 若没有 {@code active_embedding_profile_id}，这里按配置补齐一条 SYSTEM 作用域记录并回写指针，
 * 让首版单 collection 部署无需手工插数据。若 KB 指向的 profile 与实际写入的 collection 不一致，
 * 直接失败而不是静默写错向量空间（多 collection 路由是 ADR-007 的 PENDING 项）。</p>
 */
@Service
public class EmbeddingProfileService {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingProfileService.class);

    private final KnowledgeBaseMapper knowledgeBases;
    private final EmbeddingProfileMapper profiles;
    private final ProcessingProperties properties;

    public EmbeddingProfileService(KnowledgeBaseMapper knowledgeBases, EmbeddingProfileMapper profiles,
                                   ProcessingProperties properties) {
        this.knowledgeBases = knowledgeBases;
        this.profiles = profiles;
        this.properties = properties;
    }

    /**
     * 只读解析：返回 KB 当前生效的 profile，没有则返回 null。
     * 查询接口用它展示索引状态，避免一次 GET 就往 embedding_profile 里插数据。
     */
    public EmbeddingProfileEntity peekActive(UUID knowledgeBaseId) {
        KnowledgeBaseEntity kb = knowledgeBases.selectById(knowledgeBaseId);
        if (kb == null || kb.getActiveEmbeddingProfileId() == null) return null;
        EmbeddingProfileEntity profile = profiles.selectById(kb.getActiveEmbeddingProfileId());
        return profile != null && "ACTIVE".equals(profile.getStatus()) ? profile : null;
    }

    @Transactional
    public EmbeddingProfileEntity requireForKnowledgeBase(UUID knowledgeBaseId) {
        KnowledgeBaseEntity kb = knowledgeBases.selectById(knowledgeBaseId);
        if (kb == null) {
            throw ProcessingException.nonRetryable("KNOWLEDGE_BASE_NOT_FOUND", "Knowledge base not found: " + knowledgeBaseId);
        }
        EmbeddingProfileEntity profile = null;
        if (kb.getActiveEmbeddingProfileId() != null) {
            profile = profiles.selectById(kb.getActiveEmbeddingProfileId());
            if (profile != null && !"ACTIVE".equals(profile.getStatus())) {
                log.warn("KB {} 指向的 profile {} 状态为 {}，改用默认 profile", knowledgeBaseId, profile.getId(), profile.getStatus());
                profile = null;
            }
        }
        if (profile == null) {
            profile = defaultProfile();
            kb.setActiveEmbeddingProfileId(profile.getId());
            kb.setUpdatedAt(LocalDateTime.now());
            knowledgeBases.updateById(kb);
        }
        String configuredCollection = properties.getProfile().getCollectionName();
        if (!configuredCollection.equals(profile.getCollectionName())) {
            throw ProcessingException.nonRetryable("PROFILE_COLLECTION_UNSUPPORTED",
                    "Profile " + profile.getId() + " expects collection " + profile.getCollectionName()
                            + " but the configured VectorStore writes " + configuredCollection
                            + "; multi-collection routing is not implemented yet (ADR-007 PENDING)");
        }
        return profile;
    }

    private EmbeddingProfileEntity defaultProfile() {
        String collection = properties.getProfile().getCollectionName();
        EmbeddingProfileEntity existing = profiles.selectOne(new LambdaQueryWrapper<EmbeddingProfileEntity>()
                .eq(EmbeddingProfileEntity::getCollectionName, collection).last("LIMIT 1"));
        if (existing != null) return existing;

        EmbeddingProfileEntity profile = new EmbeddingProfileEntity();
        profile.setId(UUID.randomUUID());
        profile.setScope("SYSTEM");
        profile.setOwnerTenantId(null);
        profile.setProvider(properties.getProfile().getProvider());
        profile.setModelName(properties.getProfile().getModelName());
        profile.setModelRevision(properties.getProfile().getModelRevision());
        profile.setDimensions(properties.getProfile().getDimensions());
        profile.setDistanceMetric(properties.getProfile().getDistanceMetric());
        profile.setCollectionName(collection);
        profile.setSecretRef(null);
        profile.setConfigSnapshot("{\"source\":\"app.processing.profile\",\"dimensionsVerified\":false}");
        profile.setStatus("ACTIVE");
        LocalDateTime now = LocalDateTime.now();
        profile.setCreatedAt(now);
        profile.setUpdatedAt(now);
        try {
            profiles.insert(profile);
            log.info("已创建默认 embedding_profile id={} collection={} model={} dimensions={}",
                    profile.getId(), collection, profile.getModelName(), profile.getDimensions());
            return profile;
        } catch (DuplicateKeyException race) {
            EmbeddingProfileEntity winner = profiles.selectOne(new LambdaQueryWrapper<EmbeddingProfileEntity>()
                    .eq(EmbeddingProfileEntity::getCollectionName, collection).last("LIMIT 1"));
            if (winner == null) throw race;
            return winner;
        }
    }
}
