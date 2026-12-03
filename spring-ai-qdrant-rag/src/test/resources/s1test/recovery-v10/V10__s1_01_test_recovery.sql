-- Test-only corrected migration fixture. Never included in production migration locations.
CREATE TABLE s1_01_migration_recovery_probe (
    id INT NOT NULL PRIMARY KEY
) ENGINE=InnoDB;
