package com.example.rag.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 认证与安全参数（AUTH-01）。取值对应 application.yml 的 app.security.*，均为 DR-01/03 批准的建议值。
 */
@ConfigurationProperties(prefix = "app.security")
public class SecurityProperties {
    private final Jwt jwt = new Jwt();
    private int refreshTokenDays = 30;
    private final Lockout lockout = new Lockout();
    private final LoginRateLimit loginRateLimit = new LoginRateLimit();

    public Jwt getJwt() { return jwt; }
    public int getRefreshTokenDays() { return refreshTokenDays; }
    public void setRefreshTokenDays(int refreshTokenDays) { this.refreshTokenDays = refreshTokenDays; }
    public Lockout getLockout() { return lockout; }
    public LoginRateLimit getLoginRateLimit() { return loginRateLimit; }

    public static class Jwt {
        /** HS256 对称密钥；生产必须环境变量注入且 ≥32 字节。 */
        private String secret;
        private int accessTokenMinutes = 15;

        public String getSecret() { return secret; }
        public void setSecret(String secret) { this.secret = secret; }
        public int getAccessTokenMinutes() { return accessTokenMinutes; }
        public void setAccessTokenMinutes(int accessTokenMinutes) { this.accessTokenMinutes = accessTokenMinutes; }
    }

    public static class Lockout {
        private int maxFailedAttempts = 10;
        private int windowMinutes = 15;
        private int lockMinutes = 15;

        public int getMaxFailedAttempts() { return maxFailedAttempts; }
        public void setMaxFailedAttempts(int maxFailedAttempts) { this.maxFailedAttempts = maxFailedAttempts; }
        public int getWindowMinutes() { return windowMinutes; }
        public void setWindowMinutes(int windowMinutes) { this.windowMinutes = windowMinutes; }
        public int getLockMinutes() { return lockMinutes; }
        public void setLockMinutes(int lockMinutes) { this.lockMinutes = lockMinutes; }
    }

    public static class LoginRateLimit {
        /** 最简内存滑窗限流（IP+identifier），非生产级。 */
        private int maxRequestsPerMinute = 10;

        public int getMaxRequestsPerMinute() { return maxRequestsPerMinute; }
        public void setMaxRequestsPerMinute(int maxRequestsPerMinute) { this.maxRequestsPerMinute = maxRequestsPerMinute; }
    }
}
