package com.example.rag.security;

import com.example.rag.common.BusinessException;
import com.example.rag.common.ErrorCode;
import com.example.rag.config.SecurityProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 登录接口最简内存滑窗限流（NEW-AUTH-1 的 429 语义）：按「IP|identifier」维度，
 * 每分钟最多 N 次。仅单机内存实现，不持久、不跨实例共享；生产限流应交给网关或专用组件。
 */
@Component
public class LoginRateLimiter {
    private final ConcurrentHashMap<String, Deque<Long>> hits = new ConcurrentHashMap<>();
    private final int maxRequestsPerMinute;

    public LoginRateLimiter(SecurityProperties properties) {
        this.maxRequestsPerMinute = properties.getLoginRateLimit().getMaxRequestsPerMinute();
    }

    public void check(String clientIp, String identifier) {
        String key = (clientIp == null ? "-" : clientIp) + "|" + (identifier == null ? "-" : identifier.trim().toLowerCase());
        long now = System.currentTimeMillis();
        Deque<Long> window = hits.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        synchronized (window) {
            while (!window.isEmpty() && now - window.peekFirst() > 60_000) {
                window.pollFirst();
            }
            if (window.size() >= maxRequestsPerMinute) {
                throw new BusinessException(ErrorCode.RATE_LIMITED, "登录尝试过于频繁，请稍后再试");
            }
            window.addLast(now);
        }
    }
}
