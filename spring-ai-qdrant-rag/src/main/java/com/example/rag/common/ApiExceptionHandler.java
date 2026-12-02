package com.example.rag.common;

import org.springframework.http.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import jakarta.validation.ConstraintViolationException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice
public class ApiExceptionHandler {
    /**
     * 所有错误统一提供 timestamp/code/message/traceId；error 作为旧前端的兼容别名保留。
     * 成功响应保持各 Controller 的既有 DTO 契约，不在本处理器内重包。
     */
    @ExceptionHandler(BusinessException.class)
    ResponseEntity<?> business(BusinessException ex) {
        String message = ex.getMessage() == null ? ex.getErrorCode().code() : ex.getMessage();
        return ResponseEntity.status(ex.getErrorCode().httpStatus())
                .body(errorBody(ex.getErrorCode().code(), message));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<?> invalid(MethodArgumentNotValidException ex) {
        return ResponseEntity.badRequest().body(errorBody("INVALID_REQUEST", "请求参数校验失败"));
    }
    /**
     * 未实现的路径必须保持 404：前端 registry.ts 用 404/405/415/501 识别「待开发」。
     * Spring 6.2 对找不到的路径抛 NoResourceFoundException，若不单独接住，
     * 会被下面的 Exception 兜底变成 500，页面就显示成「加载失败」。
     */
    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<?> notFound(NoResourceFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(errorBody("NOT_FOUND", "接口尚未实现"));
    }
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<?> status(ResponseStatusException ex) {
        HttpStatus status = HttpStatus.resolve(ex.getStatusCode().value());
        if (status == null) status = HttpStatus.INTERNAL_SERVER_ERROR;
        return ResponseEntity.status(status).body(errorBody(codeFor(status), safeMessage(status)));
    }
    @ExceptionHandler({
            MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class,
            MissingServletRequestPartException.class,
            ConstraintViolationException.class,
            HttpMessageNotReadableException.class
    })
    ResponseEntity<?> invalidRequest(Exception ex) {
        return ResponseEntity.badRequest().body(errorBody("INVALID_REQUEST", "请求参数校验失败"));
    }
    /**
     * SSE 客户端在生成过程中断开时，Tomcat 会以 IOException 触发一次异步错误分发。
     * 此时响应已提交为 text/event-stream，任何 JSON 错误体都会二次失败；
     * 这里只结束处理，不写响应。ChatService 已保证断开时不落 COMPLETED 助手消息。
     */
    @ExceptionHandler(java.io.IOException.class)
    ResponseEntity<?> clientDisconnected(java.io.IOException ex, jakarta.servlet.http.HttpServletResponse response) {
        if (response.isCommitted()) return null;
        return failure(ex);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<?> failure(Exception ex) {
        // Never echo exception messages, SQL, file paths, or provider details to API clients.
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(errorBody("INTERNAL_ERROR", "服务处理失败"));
    }

    private Map<String, Object> errorBody(String code, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timestamp", Instant.now());
        body.put("code", code);
        body.put("message", message);
        body.put("traceId", TraceIdFilter.currentTraceId() == null ? "" : TraceIdFilter.currentTraceId());
        body.put("error", message); // 旧 API 客户端兼容别名；新客户端使用 code/message/traceId。
        return body;
    }

    private String codeFor(HttpStatus status) {
        return switch (status) {
            case BAD_REQUEST -> "INVALID_REQUEST";
            case UNAUTHORIZED -> "UNAUTHENTICATED";
            case FORBIDDEN -> "ACCESS_DENIED";
            case NOT_FOUND -> "NOT_FOUND";
            case CONFLICT -> "CONFLICT";
            case PAYLOAD_TOO_LARGE -> "PAYLOAD_TOO_LARGE";
            case UNSUPPORTED_MEDIA_TYPE -> "UNSUPPORTED_MEDIA_TYPE";
            case TOO_MANY_REQUESTS -> "RATE_LIMITED";
            default -> status.is5xxServerError() ? "INTERNAL_ERROR" : "REQUEST_FAILED";
        };
    }

    private String safeMessage(HttpStatus status) {
        return switch (status) {
            case BAD_REQUEST -> "请求参数或内容无效";
            case UNAUTHORIZED -> "未认证或会话已失效";
            case FORBIDDEN -> "无权访问该资源";
            case NOT_FOUND -> "资源不存在或无权访问";
            case CONFLICT -> "资源状态冲突";
            case PAYLOAD_TOO_LARGE -> "请求内容超过限制";
            case UNSUPPORTED_MEDIA_TYPE -> "不支持的请求内容类型";
            case TOO_MANY_REQUESTS -> "请求过于频繁";
            default -> status.is5xxServerError() ? "服务处理失败" : "请求无法处理";
        };
    }
}
