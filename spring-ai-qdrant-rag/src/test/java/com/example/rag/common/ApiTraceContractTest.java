package com.example.rag.common;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ApiTraceContractTest {
    @AfterEach
    void clearTrace() {
        MDC.remove("traceId");
    }

    @Test
    void traceFilterCreatesTrustedTraceIdAndClearsThreadContext() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(TraceIdFilter.HEADER, "client-controlled-id");
        MockHttpServletResponse response = new MockHttpServletResponse();
        TraceIdFilter filter = new TraceIdFilter();
        String[] observed = new String[1];

        FilterChain chain = (req, res) -> {
            observed[0] = TraceIdFilter.currentTraceId();
            assertNotNull(observed[0]);
            assertNotEquals("client-controlled-id", observed[0]);
            assertEquals(observed[0], ((MockHttpServletResponse) res).getHeader(TraceIdFilter.HEADER));
            assertEquals(observed[0], ApiResponse.ok(Map.of("ok", true)).traceId());
        };

        filter.doFilter(request, response, chain);

        assertNotNull(observed[0]);
        assertNull(TraceIdFilter.currentTraceId());
    }

    @Test
    void businessAndLegacyStatusErrorsShareStandardFieldsAndSafeMessages() {
        ApiExceptionHandler handler = new ApiExceptionHandler();
        MDC.put("traceId", "test-trace-id");

        ResponseEntity<?> business = handler.business(new BusinessException(ErrorCode.INVALID_INPUT, "bad input"));
        assertEquals(HttpStatus.BAD_REQUEST, business.getStatusCode());
        assertEquals("INVALID_INPUT", body(business).get("code"));
        assertEquals("bad input", body(business).get("message"));
        assertEquals("test-trace-id", body(business).get("traceId"));

        ResponseEntity<?> legacy = handler.status(new ResponseStatusException(HttpStatus.NOT_FOUND, "missing"));
        assertEquals(HttpStatus.NOT_FOUND, legacy.getStatusCode());
        assertEquals("NOT_FOUND", body(legacy).get("code"));
        assertEquals("资源不存在或无权访问", body(legacy).get("message"));
        assertEquals("test-trace-id", body(legacy).get("traceId"));
        assertEquals(body(legacy).get("message"), body(legacy).get("error"));
        assertFalse(body(legacy).containsKey("data"));
    }

    @Test
    void unexpectedErrorsDoNotExposeInternalExceptionText() {
        ApiExceptionHandler handler = new ApiExceptionHandler();
        MDC.put("traceId", "test-trace-id");
        ResponseEntity<?> response = handler.failure(new IllegalStateException("jdbc-password-or-sql-details"));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertEquals("服务处理失败", body(response).get("error"));
        assertEquals("服务处理失败", body(response).get("message"));
        assertEquals("INTERNAL_ERROR", body(response).get("code"));
        assertEquals("test-trace-id", body(response).get("traceId"));
        assertFalse(body(response).toString().contains("jdbc-password-or-sql-details"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> body(ResponseEntity<?> response) {
        return (Map<String, Object>) response.getBody();
    }
}
