package com.example.rag.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.rag.persistence.entity.UserEntity;
import com.example.rag.persistence.mapper.UserMapper;
import com.example.rag.service.AuthService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * 首个 SYSTEM_ADMIN 部署引导（DR-02）：仅当三个 BOOTSTRAP_ADMIN_* 环境变量齐全
 * 且系统中尚无系统管理员时创建一次；凭据来自部署环境，成功后不再读取。
 * 公开注册不存在；日常用户由管理员创建（baseline 域 1/2）。
 */
@Component
public class SystemAdminBootstrap implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(SystemAdminBootstrap.class);

    private final UserMapper users;
    private final PasswordEncoder passwordEncoder;

    public SystemAdminBootstrap(UserMapper users, PasswordEncoder passwordEncoder) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    public void run(ApplicationArguments args) {
        String username = trimToNull(System.getenv("BOOTSTRAP_ADMIN_USERNAME"));
        String email = trimToNull(System.getenv("BOOTSTRAP_ADMIN_EMAIL"));
        String password = trimToNull(System.getenv("BOOTSTRAP_ADMIN_PASSWORD"));
        if (username == null && email == null) {
            return;
        }
        if (password == null) {
            log.warn("BOOTSTRAP_ADMIN_USERNAME/EMAIL 已设置但缺少 BOOTSTRAP_ADMIN_PASSWORD，跳过管理员引导");
            return;
        }
        Long count = users.selectCount(new LambdaQueryWrapper<UserEntity>()
                .eq(UserEntity::getSystemRole, "SYSTEM_ADMIN")
                .isNull(UserEntity::getDeletedAt));
        if (count != null && count > 0) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        UserEntity admin = new UserEntity();
        admin.setId(UUID.randomUUID());
        admin.setUsername(username);
        admin.setEmail(email);
        admin.setPasswordHash(passwordEncoder.encode(password));
        admin.setDisplayName("System Administrator");
        admin.setStatus("ACTIVE");
        admin.setForcePasswordChange(false);
        admin.setFailedLoginCount(0);
        admin.setSystemRole("SYSTEM_ADMIN");
        admin.setCreatedAt(now);
        admin.setUpdatedAt(now);
        users.insert(admin);
        log.info("已创建首个 SYSTEM_ADMIN 账号（引导凭据来自环境变量，不会被持久化记录）");
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
