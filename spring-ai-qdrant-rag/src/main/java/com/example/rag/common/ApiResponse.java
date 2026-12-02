package com.example.rag.common;

/**
 * 新增接口（AUTH/TEN/ACL）的统一成功/错误 envelope（ADR-010）。
 * 成功：{code:"OK", message:"ok", data:..., traceId}；
 * 错误：{timestamp, code:业务错误码, message, traceId}（由 ApiExceptionHandler 组装，data 缺省）。
 * 既有接口保持 DTO 直连响应不变。
 */
public record ApiResponse<T>(String code, String message, T data, String traceId) {
    public static final String CODE_OK = "OK";

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(CODE_OK, "ok", data, TraceIdFilter.currentTraceId());
    }

    public static ApiResponse<Void> ok() {
        return new ApiResponse<>(CODE_OK, "ok", null, TraceIdFilter.currentTraceId());
    }
}
