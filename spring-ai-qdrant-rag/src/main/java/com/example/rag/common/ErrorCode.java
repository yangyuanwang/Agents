package com.example.rag.common;

import org.springframework.http.HttpStatus;

/**
 * 新增接口（AUTH-01/TEN-01/ACL-01）的统一业务错误码字典（ADR-010 / NEW-AUTH-*、NEW-TEN-*）。
 * 既有接口继续抛 ResponseStatusException（{timestamp,error} 格式），不受本枚举影响。
 */
public enum ErrorCode {
    INVALID_INPUT(HttpStatus.BAD_REQUEST, "INVALID_INPUT"),
    INVALID_ID(HttpStatus.BAD_REQUEST, "INVALID_ID"),
    UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED"),
    INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS"),
    TOKEN_REVOKED(HttpStatus.UNAUTHORIZED, "TOKEN_REVOKED"),
    TOKEN_INVALID(HttpStatus.UNAUTHORIZED, "TOKEN_INVALID"),
    PASSWORD_MISMATCH(HttpStatus.UNAUTHORIZED, "PASSWORD_MISMATCH"),
    ACCOUNT_LOCKED(HttpStatus.LOCKED, "ACCOUNT_LOCKED"),
    RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED"),
    WEAK_PASSWORD(HttpStatus.UNPROCESSABLE_ENTITY, "WEAK_PASSWORD"),
    ACCESS_DENIED(HttpStatus.FORBIDDEN, "ACCESS_DENIED"),
    NOT_FOUND(HttpStatus.NOT_FOUND, "NOT_FOUND"),
    TOKEN_REUSE(HttpStatus.CONFLICT, "TOKEN_REUSE"),
    SLUG_EXISTS(HttpStatus.CONFLICT, "SLUG_EXISTS"),
    ALREADY_MEMBER(HttpStatus.CONFLICT, "ALREADY_MEMBER"),
    OWNER_INVARIANT(HttpStatus.CONFLICT, "OWNER_INVARIANT"),
    IDENTIFIER_EXISTS(HttpStatus.CONFLICT, "IDENTIFIER_EXISTS"),
    LAST_OWNER(HttpStatus.CONFLICT, "LAST_OWNER");

    private final HttpStatus httpStatus;
    private final String code;

    ErrorCode(HttpStatus httpStatus, String code) {
        this.httpStatus = httpStatus;
        this.code = code;
    }

    public HttpStatus httpStatus() { return httpStatus; }
    public String code() { return code; }
}
