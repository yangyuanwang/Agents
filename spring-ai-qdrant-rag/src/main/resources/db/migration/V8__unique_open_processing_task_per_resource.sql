-- Prevent concurrent request/worker paths from creating multiple active tasks for one resource.
-- Terminal rows receive NULL and remain unrestricted by the unique key.
ALTER TABLE processing_task
    ADD COLUMN active_resource_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin
        GENERATED ALWAYS AS (CASE WHEN status IN ('QUEUED','RUNNING') THEN resource_id ELSE NULL END) STORED,
    ADD UNIQUE KEY uq_task_active_resource(resource_type,active_resource_id);
