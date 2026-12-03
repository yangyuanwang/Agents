package com.example.rag.service;

import com.example.rag.dto.VectorAddRequest;
import com.example.rag.dto.VectorSearchRequest;
import com.example.rag.dto.VectorSearchResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class VectorService {
    private static final Logger log = LoggerFactory.getLogger(VectorService.class);
    private final VectorStore vectorStore;
    private final RetrievalGate retrievalGate;

    public VectorService(VectorStore vectorStore, RetrievalGate retrievalGate) {
        this.vectorStore = vectorStore;
        this.retrievalGate = retrievalGate;
    }

    /**
     * tenantId 由调用方从 JWT Principal 传入，不再来自请求体（ADR-002/003）。
     */
    public void add(VectorAddRequest request, java.util.UUID tenantId) {
        // Legacy free-form vectors have no Document/Version/Chunk authorization chain and are filtered from retrieval.
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("tenantId", tenantId.toString());
        metadata.put("category", request.category());
        Document document = Document.builder().id(request.id()).text(request.content()).metadata(metadata).build();
        vectorStore.add(List.of(document));
        log.info("向量写入成功 id={}, tenantId={}, category={}", request.id(), tenantId, request.category());
    }

    public List<VectorSearchResult> search(VectorSearchRequest request, java.util.UUID tenantId) {
        // FilterExpression 使用 Spring AI 官方过滤 DSL，租户条件在 Qdrant 端执行，租户取自 Principal。
        SearchRequest search = SearchRequest.builder().query(request.query()).topK(request.topK())
                .filterExpression("tenantId == '" + escape(tenantId.toString()) + "' && knowledgeBaseId == '" + escape(request.knowledgeBaseId().toString()) + "'").build();
        List<VectorSearchResult> candidates = vectorStore.similaritySearch(search).stream()
                .map(doc -> new VectorSearchResult(doc.getId(), doc.getText(), doc.getScore() == null ? 0 : doc.getScore(), doc.getMetadata())).toList();
        // Qdrant 过滤不是删除门禁：候选结果再回 MySQL 复核文档/版本/索引状态（一致性分析 C3）。
        return retrievalGate.filter(candidates).hits();
    }

    /**
     * Chat/RAG 使用的知识库范围检索：租户 + 知识库 + 当前 Embedding Profile 三个条件
     * 都由服务端拼进 Qdrant filter，不接受客户端覆盖；结果仍经过同一个 RetrievalGate，
     * 以 MySQL 为准丢弃已删除/未索引/版本不可用的残留点。
     */
    public List<VectorSearchResult> searchKnowledgeBase(String query, String tenantId, String knowledgeBaseId,
                                                        String embeddingProfileId, int topK) {
        SearchRequest search = SearchRequest.builder().query(query).topK(topK)
                .filterExpression("tenantId == '" + escape(tenantId) + "'"
                        + " && knowledgeBaseId == '" + escape(knowledgeBaseId) + "'"
                        + " && embeddingProfileId == '" + escape(embeddingProfileId) + "'")
                .build();
        List<VectorSearchResult> candidates = vectorStore.similaritySearch(search).stream()
                .map(doc -> new VectorSearchResult(doc.getId(), doc.getText(), doc.getScore() == null ? 0 : doc.getScore(), doc.getMetadata())).toList();
        return retrievalGate.filter(candidates).hits();
    }

    private String escape(String value) {
        return value.replace("\\", "\\\\").replace("'", "\\'");
    }
}
