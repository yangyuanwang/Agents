-- Test-only fixture: fails before changing schema to exercise explicit failure handling.
ALTER TABLE s1_01_migration_failure_probe ADD COLUMN should_never_exist INT;
