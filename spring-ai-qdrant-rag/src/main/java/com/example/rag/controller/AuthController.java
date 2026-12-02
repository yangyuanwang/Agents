package com.example.rag.controller;

import com.example.rag.common.ApiResponse;
import com.example.rag.dto.*;
import com.example.rag.service.AuthService;
import com.example.rag.security.AuthenticatedUser;
import com.example.rag.security.SecurityUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * 认证接口（AUTH-01 / NEW-AUTH-1..5）。成功响应统一 envelope（ADR-010）。
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/login")
    public ApiResponse<AuthResponse> login(@Valid @RequestBody LoginRequest request,
                                           HttpServletRequest httpRequest,
                                           HttpServletResponse httpResponse) {
        String clientIp = clientIp(httpRequest);
        return ApiResponse.ok(authService.login(request, clientIp, httpRequest, httpResponse));
    }

    @PostMapping("/refresh")
    public ApiResponse<AuthResponse> refresh(@Valid @RequestBody RefreshRequest request,
                                             HttpServletRequest httpRequest,
                                             HttpServletResponse httpResponse) {
        return ApiResponse.ok(authService.refresh(request, httpRequest, httpResponse));
    }

    @PostMapping("/logout")
    public ApiResponse<Boolean> logout(@Valid @RequestBody LogoutRequest request,
                                       HttpServletRequest httpRequest,
                                       HttpServletResponse httpResponse) {
        return ApiResponse.ok(authService.logout(request, httpRequest, httpResponse));
    }

    @GetMapping("/me")
    public ApiResponse<MeResponse> me() {
        AuthenticatedUser principal = SecurityUtils.requireAuthenticated();
        return ApiResponse.ok(authService.me(principal.userId()));
    }

    @PostMapping("/change-password")
    public ResponseEntity<Void> changePassword(@Valid @RequestBody ChangePasswordRequest request) {
        AuthenticatedUser principal = SecurityUtils.requireAuthenticated();
        authService.changePassword(principal.userId(), request);
        return ResponseEntity.noContent().build();
    }

    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        return forwarded == null || forwarded.isBlank() ? request.getRemoteAddr() : forwarded.split(",")[0].trim();
    }
}
