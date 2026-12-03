package com.example.rag.service;

import com.example.rag.dto.VectorSearchResult;
import com.example.rag.persistence.entity.ChunkEntity;
import com.example.rag.persistence.entity.ChunkVectorEntity;
import com.example.rag.persistence.entity.DocumentEntity;
import com.example.rag.persistence.entity.DocumentVersionEntity;
import com.example.rag.persistence.mapper.ChunkMapper;
import com.example.rag.persistence.mapper.ChunkVectorMapper;
import com.example.rag.persistence.mapper.DocumentMapper;
import com.example.rag.persistence.mapper.DocumentVersionMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RetrievalGateTest {

    @Test
    void rejectsVectorWhoseChunkBelongsToDifferentVersionThanPayload() {
        ChunkMapper chunks = mock(ChunkMapper.class);
        ChunkVectorMapper vectors = mock(ChunkVectorMapper.class);
        DocumentMapper documents = mock(DocumentMapper.class);
        DocumentVersionMapper versions = mock(DocumentVersionMapper.class);
        RetrievalGate gate = new RetrievalGate(chunks, vectors, documents, versions);

        UUID tenantId = UUID.randomUUID();
        UUID knowledgeBaseId = UUID.randomUUID();
        UUID documentId = UUID.randomUUID();
        UUID activeVersionId = UUID.randomUUID();
        UUID actualChunkVersionId = UUID.randomUUID();
        UUID chunkId = UUID.randomUUID();
        UUID profileId = UUID.randomUUID();

        ChunkEntity chunk = new ChunkEntity();
        chunk.setId(chunkId);
        chunk.setDocumentVersionId(actualChunkVersionId);
        DocumentVersionEntity version = new DocumentVersionEntity();
        version.setId(activeVersionId);
        version.setDocumentId(documentId);
        version.setTenantId(tenantId);
        DocumentEntity document = new DocumentEntity();
        document.setId(documentId);
        document.setTenantId(tenantId);
        document.setKnowledgeBaseId(knowledgeBaseId);
        document.setActiveVersionId(activeVersionId);
        ChunkVectorEntity indexed = new ChunkVectorEntity();
        indexed.setChunkId(chunkId);
        indexed.setEmbeddingProfileId(profileId);
        indexed.setIndexStatus("INDEXED");

        when(chunks.selectBatchIds(List.of(chunkId))).thenReturn(List.of(chunk));
        when(versions.selectBatchIds(List.of(activeVersionId))).thenReturn(List.of(version));
        when(documents.selectBatchIds(List.of(documentId))).thenReturn(List.of(document));
        when(vectors.selectByChunkIds(profileId, List.of(chunkId))).thenReturn(List.of(indexed));
        VectorSearchResult hit = new VectorSearchResult(chunkId.toString(), "stale content", .9,
                Map.of("chunkId", chunkId.toString(), "documentVersionId", activeVersionId.toString(),
                        "embeddingProfileId", profileId.toString(), "tenantId", tenantId.toString(),
                        "knowledgeBaseId", knowledgeBaseId.toString(), "documentId", documentId.toString()));

        RetrievalGate.Outcome outcome = gate.filter(List.of(hit));

        assertTrue(outcome.hits().isEmpty());
        assertEquals(1, outcome.rejected().get(RetrievalGate.VERSION_UNAVAILABLE));
    }
}
