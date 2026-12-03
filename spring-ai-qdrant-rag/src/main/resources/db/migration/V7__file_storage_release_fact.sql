-- V7: durable idempotent fact emitted only after physical FileObject deletion succeeds.
CREATE TABLE file_storage_release_fact (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    file_object_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    released_bytes BIGINT UNSIGNED NOT NULL,
    fact_type VARCHAR(32) NOT NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY(id),
    UNIQUE KEY uq_storage_release_file(file_object_id),
    KEY ix_storage_release_tenant_created(tenant_id,created_at),
    CONSTRAINT fk_storage_release_tenant FOREIGN KEY(tenant_id) REFERENCES tenant(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_storage_release_file FOREIGN KEY(file_object_id) REFERENCES file_object(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
