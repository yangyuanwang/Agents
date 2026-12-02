-- V4: Authentication & tenant management baseline (AUTH-01 / TEN-01 / ACL-01).
-- Adds account security columns, tenant slug, tenant invitation fields, and the refresh-token store.
-- UUID columns follow ADR-014: CHAR(36) ascii_bin canonical RFC 4122 text.

ALTER TABLE `user`
    ADD COLUMN force_password_change TINYINT NOT NULL DEFAULT 0 AFTER status,
    ADD COLUMN failed_login_count INT NOT NULL DEFAULT 0 AFTER force_password_change,
    ADD COLUMN locked_until DATETIME(3) NULL AFTER failed_login_count,
    ADD COLUMN system_role VARCHAR(24) NULL AFTER locked_until;

-- system_role: NULL for regular users; 'SYSTEM_ADMIN' marks the global operator identity (DR-02/DR-06).

ALTER TABLE tenant
    ADD COLUMN slug VARCHAR(100) NULL AFTER name;

-- MySQL unique index allows multiple NULLs; new tenants must set a unique slug (service-layer enforced).
ALTER TABLE tenant
    ADD UNIQUE KEY uq_tenant_slug(slug);

ALTER TABLE tenant_member
    ADD COLUMN invited_by CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER status,
    ADD COLUMN invitation_token_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER invited_by,
    ADD COLUMN invitation_expires_at DATETIME(3) NULL AFTER invitation_token_hash;

ALTER TABLE tenant_member
    ADD CONSTRAINT fk_tm_invited_by FOREIGN KEY(invited_by) REFERENCES `user`(id) ON DELETE RESTRICT ON UPDATE RESTRICT;

CREATE TABLE auth_refresh_token (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    family_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    token_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(24) NOT NULL,
    expires_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL,
    last_used_at DATETIME(3) NULL,
    revoked_at DATETIME(3) NULL,
    PRIMARY KEY(id),
    UNIQUE KEY uq_art_token_hash(token_hash),
    KEY ix_art_user_status(user_id,status),
    KEY ix_art_family(family_id),
    CONSTRAINT fk_art_user FOREIGN KEY(user_id) REFERENCES `user`(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Only the SHA-256 hex of opaque refresh tokens is stored; plaintext never leaves the response once.
-- status: ACTIVE / REVOKED. Token reuse (REVOKED hash presented again) revokes the whole family.
