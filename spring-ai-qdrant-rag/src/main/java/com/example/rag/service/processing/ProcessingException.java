package com.example.rag.service.processing;

/**
 * 处理链路内部异常：{@code errorCode} 会写入 {@code processing_task.error_code} /
 * {@code document_version.error_code}，供前端展示与排障，不包含文件路径等敏感细节。
 *
 * <p>{@code retryable=false} 用于“重试也不会变好”的情形（文件已删除、格式不支持、文本超限），
 * Worker 会直接把任务判为 FAILED 终态，不浪费 embedding 调用额度。</p>
 */
public class ProcessingException extends RuntimeException {
    private final String errorCode;
    private final boolean retryable;

    public ProcessingException(String errorCode, String message) {
        this(errorCode, message, true, null);
    }

    public ProcessingException(String errorCode, String message, Throwable cause) {
        this(errorCode, message, true, cause);
    }

    public ProcessingException(String errorCode, String message, boolean retryable, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
        this.retryable = retryable;
    }

    /** 重试不会改变结果的失败（格式不支持、无文本层、配置不匹配等）。 */
    public static ProcessingException nonRetryable(String errorCode, String message) {
        return new ProcessingException(errorCode, message, false, null);
    }

    public String getErrorCode() { return errorCode; }
    public boolean isRetryable() { return retryable; }
}
