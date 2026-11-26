package com.example.rag.dto;

import java.util.UUID;

/**
 * 删除切片的结果。
 *
 * @param indexRemoved         向量索引是否已置为 DELETED（检索门禁随即拒绝该切片）
 * @param chunkRowDeleted      MySQL 中的切片文本是否已物理删除
 * @param retainedForCitations 因被历史引用（citation）引用而保留文本的切片数，此时 chunkRowDeleted=false
 * @param cleanupScheduled     Qdrant 未确认删除，已登记异步清理任务；重试成功后会补删文本行
 */
public record ChunkDeleteResponse(UUID id, boolean indexRemoved, boolean chunkRowDeleted,
                                 int retainedForCitations, boolean cleanupScheduled) { }
