package com.example.rag.config;

import com.example.rag.persistence.mapper.UserMapper;
import com.example.rag.security.JwtAuthenticationFilter;
import com.example.rag.security.JwtService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.MDC;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 安全链（ADR-002/010，AUTH-01）。匿名仅放行登录/刷新与健康端点；其余一律要求 Bearer Token。
 * 前端经 Vite 代理同源访问，开发期不配 CORS 白名单；令牌经 Authorization 头传递。
 */
@Configuration
@EnableWebSecurity
@EnableConfigurationProperties(SecurityProperties.class)
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, JwtService jwtService, UserMapper userMapper,
                                                   ObjectMapper objectMapper) throws Exception {
        JwtAuthenticationFilter jwtFilter = new JwtAuthenticationFilter(jwtService, userMapper, objectMapper);
        http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // SSE（SseEmitter）完成后的 ASYNC 再分发不再重复鉴权：授权已在初始请求完成
                        .dispatcherTypeMatchers(jakarta.servlet.DispatcherType.ASYNC).permitAll()
                        .requestMatchers("/api/auth/login", "/api/auth/refresh", "/api/auth/logout").permitAll()
                        .requestMatchers("/actuator/health").permitAll()
                        .requestMatchers(org.springframework.http.HttpMethod.OPTIONS, "/**").permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint((request, response, ex) ->
                                writeSecurityError(response, HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "未登录或会话已失效", objectMapper))
                        .accessDeniedHandler((request, response, ex) ->
                                writeSecurityError(response, HttpStatus.FORBIDDEN, "ACCESS_DENIED", "无权访问该资源", objectMapper)))
                .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    /** 开发期放宽同机前端直连后端（跳过 Vite 代理）时的跨域；生产走同域部署，可按需收紧。 */
    @Bean
    public CorsFilter corsFilter() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOriginPatterns(List.of("http://localhost:*", "http://127.0.0.1:*"));
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("*"));
        configuration.setAllowCredentials(true);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return new CorsFilter(source);
    }

    /** Argon2id（DR-03）：Spring Security v5.8 默认参数（16B 盐 / 32B 输出 / m=16MiB, t=2, p=1）。 */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    }

    private static void writeSecurityError(jakarta.servlet.http.HttpServletResponse response, HttpStatus status,
                                           String code, String message, ObjectMapper objectMapper)
            throws java.io.IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        Map<String, Object> body = Map.of(
                "timestamp", Instant.now().toString(),
                "code", code,
                "message", message,
                "traceId", MDC.get("traceId") == null ? "" : MDC.get("traceId"));
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }
}
