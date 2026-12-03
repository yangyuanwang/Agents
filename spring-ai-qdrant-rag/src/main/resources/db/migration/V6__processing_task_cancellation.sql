-- V6: auditable cooperative cancellation request metadata for processing tasks.
ALTER TABLE processing_task
    ADD COLUMN cancel_requested TINYINT NOT NULL DEFAULT 0 AFTER stage,
    ADD COLUMN cancel_requested_by CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER cancel_requested,
    ADD COLUMN cancel_requested_at DATETIME(3) NULL AFTER cancel_requested_by,
    ADD COLUMN cancel_reason VARCHAR(500) NULL AFTER cancel_requested_at,
    ADD CONSTRAINT fk_task_cancel_actor FOREIGN KEY(cancel_requested_by) REFERENCES `user`(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    ADD KEY ix_task_cancel(status,cancel_requested,lease_expires_at);
