package com.example.rag.common;

/**
 * 携带 {@link ErrorCode} 的业务异常，由 ApiExceptionHandler 转为
 * {timestamp, code, message, traceId} 错误 envelope。
 */
public class BusinessException extends RuntimeException {
    private final ErrorCode errorCode;

    public BusinessException(ErrorCode errorCode) {
        super(errorCode.code());
        this.errorCode = errorCode;
    }

    public BusinessException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public ErrorCode getErrorCode() { return errorCode; }
}
