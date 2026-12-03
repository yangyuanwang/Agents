package com.example.rag.dto;
import java.time.LocalDateTime;
import java.util.UUID;
/**
 * 文档版本视图。status 取值来自处理链路：UPLOADED|PROCESSING|COMPLETED|FAILED|CANCELLED。
 * errorCode/errorMessage 在处理失败时给出原因，成功时为 null。
 */
public record DocumentVersionResponse(UUID id,UUID documentId,int versionNo,UUID fileObjectId,String sha256,
        String mediaType,long byteSize,String originalFilename,String status,LocalDateTime createdAt,
        LocalDateTime activatedAt,String errorCode,String errorMessage,String taskStatus,String taskStage,
        Integer taskProgress,
        Integer taskAttempt,Integer taskMaxAttempts,String taskErrorCode,String taskErrorMessage) { }
