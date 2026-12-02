package com.example.rag.support;

import com.example.rag.security.JwtService;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcBuilderCustomizer;
import org.springframework.test.web.servlet.setup.ConfigurableMockMvcBuilder;
import org.springframework.stereotype.Component;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.util.UUID;

/**
 * 测试身份支撑：给 MockMvc 配一个 defaultRequest，把当前线程的测试身份注入 Authorization 头，
 * 避免在每个 mvc.perform 上重复写 header。请求显式携带 Authorization 时以显式值为准
 * （defaultRequest 只补缺失的 header），可覆盖跨租户/越权用例。
 *
 * <p>令牌由真实 JwtService 签发；JwtAuthenticationFilter 仍会查库校验 user 状态，
 * fixture 必须插入 ACTIVE 用户行。不通过本类的请求保持匿名（401）。</p>
 */
@Component
public class TestAuthSupport implements MockMvcBuilderCustomizer {

    private static final ThreadLocal<String> TOKEN = new ThreadLocal<>();
    private static TestAuthSupport instance;

    @Autowired JwtService jwtService;

    @PostConstruct
    void init() {
        instance = this;
    }

    /** 为 fixture 用户签发 access token（tid=活动租户）。 */
    public static String tokenFor(UUID userId, UUID tenantId) {
        return instance.jwtService.issueAccessToken(userId, tenantId);
    }

    /** 设置当前线程默认身份；后续所有未显式带 Authorization 的 MockMvc 请求都会携带它。 */
    public static void useToken(UUID userId, UUID tenantId) {
        TOKEN.set(tokenFor(userId, tenantId));
    }

    public static void useRawToken(String token) {
        TOKEN.set(token);
    }

    public static void clear() {
        TOKEN.remove();
    }

    /** 显式指定身份的 RequestPostProcessor（跨租户/越权用例），优先级高于线程默认身份。 */
    public static org.springframework.test.web.servlet.request.RequestPostProcessor bearer(UUID userId, UUID tenantId) {
        return request -> {
            request.addHeader("Authorization", "Bearer " + tokenFor(userId, tenantId));
            return request;
        };
    }

    @Override
    public void customize(ConfigurableMockMvcBuilder<?> builder) {
        builder.defaultRequest(MockMvcRequestBuilders.get("/__default__").with(request -> {
            String token = TOKEN.get();
            if (token != null && request.getHeader("Authorization") == null) {
                request.addHeader("Authorization", "Bearer " + token);
            }
            return request;
        }));
    }
}
