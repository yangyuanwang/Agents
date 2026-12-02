package com.example.rag.persistence.entity;

import com.baomidou.mybatisplus.annotation.*;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * opaque refresh 令牌存储（AUTH-01）。仅存 SHA-256 十六进制哈希，明文不落库；
 * 同 family 轮换，重用撤销整族（NEW-AUTH-2）。
 */
@TableName(value = "auth_refresh_token", autoResultMap = true)
public class AuthRefreshTokenEntity {
    @TableId(value = "id", type = IdType.INPUT)
    private UUID id;
    @TableField("user_id")
    private UUID userId;
    @TableField("family_id")
    private UUID familyId;
    @TableField("token_hash")
    private String tokenHash;
    /** ACTIVE / REVOKED */
    @TableField("status")
    private String status;
    @TableField("expires_at")
    private LocalDateTime expiresAt;
    @TableField("created_at")
    private LocalDateTime createdAt;
    @TableField("last_used_at")
    private LocalDateTime lastUsedAt;
    @TableField("revoked_at")
    private LocalDateTime revokedAt;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }

    public UUID getUserId() { return userId; }
    public void setUserId(UUID userId) { this.userId = userId; }

    public UUID getFamilyId() { return familyId; }
    public void setFamilyId(UUID familyId) { this.familyId = familyId; }

    public String getTokenHash() { return tokenHash; }
    public void setTokenHash(String tokenHash) { this.tokenHash = tokenHash; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public LocalDateTime getExpiresAt() { return expiresAt; }
    public void setExpiresAt(LocalDateTime expiresAt) { this.expiresAt = expiresAt; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public LocalDateTime getLastUsedAt() { return lastUsedAt; }
    public void setLastUsedAt(LocalDateTime lastUsedAt) { this.lastUsedAt = lastUsedAt; }

    public LocalDateTime getRevokedAt() { return revokedAt; }
    public void setRevokedAt(LocalDateTime revokedAt) { this.revokedAt = revokedAt; }
}
