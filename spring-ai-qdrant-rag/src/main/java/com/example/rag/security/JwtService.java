package com.example.rag.security;

import com.example.rag.config.SecurityProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

/**
 * Access Token（HS256）签发与解析。claims：sub=userId，tid=当前活动租户（切换租户时换发）。
 * 短有效期（默认 15 分钟，DR-03）；撤销/禁用不依赖 JWT 本身，由过滤器每请求核对 user 状态。
 */
@Service
public class JwtService {
    public static final String CLAIM_TENANT = "tid";

    private final SecretKey key;
    private final int accessTokenMinutes;

    public JwtService(SecurityProperties properties) {
        String secret = properties.getJwt().getSecret();
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("app.security.jwt.secret must be set and at least 32 bytes long");
        }
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.accessTokenMinutes = properties.getJwt().getAccessTokenMinutes();
    }

    public String issueAccessToken(UUID userId, UUID tenantId) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(userId.toString())
                .claim(CLAIM_TENANT, tenantId == null ? null : tenantId.toString())
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(accessTokenMinutes * 60L)))
                .signWith(key, SignatureAlgorithm.HS256)
                .compact();
    }

    /** @return 解析并校验签名/有效期后的 claims；失败抛 Jwts 异常（JwtException）。 */
    public Claims parse(String token) {
        return Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
    }

    public int getAccessTokenSeconds() {
        return accessTokenMinutes * 60;
    }
}
