-- V5: materialized FileObject reference count (F43-A).
-- Historical versions are retained references, including versions whose Documents are soft-deleted.
ALTER TABLE file_object
    ADD COLUMN ref_count INT NOT NULL DEFAULT 0 AFTER storage_status,
    ADD CONSTRAINT ck_file_object_ref_count_nonnegative CHECK (ref_count >= 0),
    ADD KEY ix_file_object_cleanup (storage_status, ref_count, updated_at);

UPDATE file_object f
SET f.ref_count = (
    SELECT COUNT(*)
    FROM document_version dv
    WHERE dv.tenant_id = f.tenant_id AND dv.source_file_id = f.id
);
