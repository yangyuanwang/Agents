-- Persist actual task progress separately from the worker stage.
ALTER TABLE processing_task
    ADD COLUMN progress_percent TINYINT UNSIGNED NOT NULL DEFAULT 0 AFTER stage,
    ADD CONSTRAINT ck_task_progress_percent CHECK (progress_percent BETWEEN 0 AND 100);
