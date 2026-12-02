package com.example.rag.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.example.rag.config.SecurityProperties;
import com.example.rag.persistence.entity.AuthRefreshTokenEntity;
import com.example.rag.persistence.entity.UserEntity;
import com.example.rag.persistence.mapper.AuthRefreshTokenMapper;
import com.example.rag.persistence.mapper.UserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * 认证相关的独立事务状态变更（REQUIRES_NEW）：失败计数、设备族撤销等操作必须
 * 在随后的 401/409/423 业务异常中存活，不能与抛异常的业务事务一起回滚。
 */
@Service
public class AuthStateService {
    private static final Logger log = LoggerFactory.getLogger(AuthStateService.class);

    private final UserMapper users;
    private final AuthRefreshTokenMapper refreshTokens;
    private final SecurityProperties properties;

    public AuthStateService(UserMapper users, AuthRefreshTokenMapper refreshTokens, SecurityProperties properties) {
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.properties = properties;
    }

    /** 记录一次登录失败；达到阈值即锁定账号（DR-03）。独立提交，不随 401 回滚。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void registerLoginFailure(UUID userId, LocalDateTime now) {
        UserEntity user = users.selectById(userId);
        if (user == null) return;
        int failures = (user.getFailedLoginCount() == null ? 0 : user.getFailedLoginCount()) + 1;
        SecurityProperties.Lockout lockout = properties.getLockout();
        user.setFailedLoginCount(failures);
        if (failures >= lockout.getMaxFailedAttempts()) {
            user.setLockedUntil(now.plusMinutes(lockout.getLockMinutes()));
            user.setFailedLoginCount(0);
            log.warn("账号 {} 连续失败 {} 次，锁定至 {}", userId, failures, user.getLockedUntil());
        }
        user.setUpdatedAt(now);
        users.updateById(user);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void revokeFamily(UUID familyId, LocalDateTime now) {
        refreshTokens.update(null, new LambdaUpdateWrapper<AuthRefreshTokenEntity>()
                .eq(AuthRefreshTokenEntity::getFamilyId, familyId)
                .eq(AuthRefreshTokenEntity::getStatus, "ACTIVE")
                .set(AuthRefreshTokenEntity::getStatus, "REVOKED")
                .set(AuthRefreshTokenEntity::getRevokedAt, now));
    }

    /**
     * 改密/禁用/删除后的全量撤销：加入调用方事务（REQUIRED 而非 REQUIRES_NEW）。
     * 这些调用点先更新了 user 行（持有其行锁），若另开新事务去更新 auth_refresh_token，
     * 子表外键校验会请求同一 user 行的 S 锁，形成「自己等自己」的跨连接锁等待。
     * 调用点此后不再抛异常，随外层事务一起提交即可。
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public void revokeAllForUser(UUID userId, LocalDateTime now) {
        refreshTokens.update(null, new LambdaUpdateWrapper<AuthRefreshTokenEntity>()
                .eq(AuthRefreshTokenEntity::getUserId, userId)
                .eq(AuthRefreshTokenEntity::getStatus, "ACTIVE")
                .set(AuthRefreshTokenEntity::getStatus, "REVOKED")
                .set(AuthRefreshTokenEntity::getRevokedAt, now));
    }
}
