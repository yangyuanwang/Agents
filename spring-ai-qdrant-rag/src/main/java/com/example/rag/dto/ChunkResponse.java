package com.example.rag.dto;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

/**
 * 切片视图。
 *
 * @param contentSha256 切片内容的 SHA-256，小写十六进制（64 位），与 file/document 的 sha256 口径一致
 * @param metadata      chunk.metadata 解析后的对象；解析失败为 null，不阻塞列表返回
 * @param indexStatus   当前知识库生效 profile 下的向量索引状态：INDEXED|PENDING|FAILED|DELETED|DISABLED|NONE（无索引记录）
 */
public record ChunkResponse(UUID id, UUID documentId, UUID documentVersionId, int chunkIndex, String content,
                            Integer tokenCount, String contentSha256, Map<String, Object> metadata,
                            String indexStatus, LocalDateTime createdAt) { }
