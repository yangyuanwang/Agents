package com.example.rag.persistence;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Explicit opt-in integration tests. They create only randomly named s1_01_flyway_* schemas
 * on the configured test MySQL server and drop only those schemas they created.
 */
public class FlywayBootstrapIntegrationTest {
    @Test
    void freshEmptySchemaLoadsCurrentSnapshotBaselinesAtNineAndRepeatedStartupIsANoop() throws Exception {
        try (TestDatabase db = TestDatabase.create()) {
            assertEquals(0, db.businessTableCount());
            db.applyCurrentSnapshot();
            db.assertCurrentSnapshotShape();

            Flyway flyway = db.flyway();
            flyway.baseline();
            flyway.validate();
            db.assertBaselineAtCurrentSnapshot();
            assertEquals(0, flyway.migrate().migrationsExecuted);
            assertEquals(0, flyway.migrate().migrationsExecuted);
            db.assertBaselineAtCurrentSnapshot();
            db.assertCurrentSnapshotShape();
        }
    }

    @Test
    void existingV4SchemaWithoutHistoryFailsClosedThenUpgradesWithoutLosingData() throws Exception {
        try (TestDatabase db = TestDatabase.create()) {
            db.applyV4Snapshot();
            String marker = "s1-01-" + UUID.randomUUID();
            db.insertUser(marker);
            db.assertV4SnapshotShape();

            Flyway flyway = db.flywayAtBaseline("4");
            FlywayException failure = assertThrows(FlywayException.class, flyway::migrate);
            String failureText = failure.toString().toLowerCase();
            assertTrue(failureText.contains("baseline") || failureText.contains("non-empty"), failure.toString());
            assertFalse(db.tableExists("flyway_schema_history"), "the failed automatic migration must not create or clear history");
            assertEquals(1, db.userCount(marker));
            db.assertV4SnapshotShape();

            // The operator has verified the full V4 snapshot before this explicit adoption step.
            flyway.baseline();
            flyway.validate();
            assertEquals(5, flyway.migrate().migrationsExecuted);
            assertEquals(0, flyway.migrate().migrationsExecuted);
            db.assertVersionNineAfterV4Upgrade();
            assertEquals(1, db.userCount(marker));
            db.assertCurrentSnapshotShape();
        }
    }

    @Test
    void failedV10FixtureIsReportedAndCanBeRecoveredOnlyAfterExplicitRepair() throws Exception {
        try (TestDatabase db = TestDatabase.create()) {
            db.applyCurrentSnapshot();
            db.flyway().baseline();

            Flyway broken = db.flywayAtBaseline("9", "classpath:db/migration", "classpath:s1test/failure-v10");
            FlywayException failure = assertThrows(FlywayException.class, broken::migrate);
            assertTrue(failure.toString().toLowerCase().contains("s1_01_migration_failure_probe"), failure.toString());
            assertEquals(1, db.scalar("SELECT COUNT(*) FROM flyway_schema_history WHERE version='10' AND success=0"));
            assertFalse(db.tableExists("s1_01_migration_failure_probe"));
            db.assertCurrentSnapshotShape();

            // The fixture failed before changing the schema. Repair is explicit and limited to this disposable test DB.
            broken.repair();
            assertEquals(0, db.scalar("SELECT COUNT(*) FROM flyway_schema_history WHERE version='10' AND success=0"));

            Flyway recovered = db.flywayAtBaseline("9", "classpath:db/migration", "classpath:s1test/recovery-v10");
            assertEquals(1, recovered.migrate().migrationsExecuted);
            assertEquals(0, recovered.migrate().migrationsExecuted);
            recovered.validate();
            assertTrue(db.tableExists("s1_01_migration_recovery_probe"));
            assertEquals("10", recovered.info().current().getVersion().getVersion());
        }
    }

    public static final class TestDatabase implements AutoCloseable {
        private static final String PREFIX = "s1_01_flyway_";
        private final String schema;
        private final String baseUrl;
        private final String user;
        private final String password;
        private boolean created;

        private TestDatabase(String schema, String baseUrl, String user, String password) {
            this.schema = schema;
            this.baseUrl = baseUrl;
            this.user = user;
            this.password = password;
        }

        public static TestDatabase create() throws Exception {
            return create(PREFIX);
        }

        public static TestDatabase create(String prefix) throws Exception {
            if (prefix == null || !prefix.matches("[a-z0-9_]{1,24}")) {
                throw new IllegalArgumentException("Test schema prefix must be a short lowercase identifier");
            }
            String url = System.getenv("S1_FLYWAY_TEST_URL");
            String user = System.getenv("S1_FLYWAY_TEST_USER");
            String password = System.getenv("S1_FLYWAY_TEST_PASSWORD");
            assumeTrue(url != null && !url.isBlank() && user != null && !user.isBlank() && password != null,
                    "Set S1_FLYWAY_TEST_URL, S1_FLYWAY_TEST_USER and S1_FLYWAY_TEST_PASSWORD for isolated MySQL migration tests");

            TestDatabase db = new TestDatabase(prefix + UUID.randomUUID().toString().replace("-", ""), url, user, password);
            try (Connection connection = DriverManager.getConnection(db.urlFor("mysql"), user, password);
                 Statement statement = connection.createStatement()) {
                statement.execute("CREATE DATABASE `" + db.schema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
                db.created = true;
            }
            return db;
        }

        public String jdbcUrl() { return urlFor(schema); }
        public String username() { return user; }
        public String password() { return password; }

        public Flyway flyway() {
            return flywayAtBaseline("9", "classpath:db/migration");
        }

        Flyway flywayAtBaseline(String baselineVersion, String... locations) {
            return Flyway.configure()
                    .dataSource(urlFor(schema), user, password)
                    .locations(locations)
                    .schemas(schema)
                    .defaultSchema(schema)
                    .baselineOnMigrate(false)
                    .baselineVersion(baselineVersion)
                    .validateOnMigrate(true)
                    .cleanDisabled(true)
                    .load();
        }

        public void applyV4Snapshot() throws Exception {
            Path snapshot = Path.of("src", "test", "resources", "db", "fixtures", "schema-v4.sql").toAbsolutePath().normalize();
            executeSnapshot(snapshot, "V4 schema fixture");
        }

        public void applyCurrentSnapshot() throws Exception {
            Path snapshot = Path.of("..", "Workspace", "database", "schema-mysql.sql").toAbsolutePath().normalize();
            executeSnapshot(snapshot, "current schema snapshot");
        }

        private void executeSnapshot(Path snapshot, String description) throws Exception {
            assertTrue(Files.isRegularFile(snapshot), description + " not found: " + snapshot);
            String[] lines = Files.readString(snapshot, StandardCharsets.UTF_8).split("\\R", -1);
            StringBuilder script = new StringBuilder();
            for (String line : lines) {
                if (line.startsWith("CREATE DATABASE IF NOT EXISTS `rag`")) continue;
                if (line.startsWith("USE `rag`;")) {
                    script.append(line.substring("USE `rag`;".length())).append('\n');
                    continue;
                }
                script.append(line).append('\n');
            }
            try (Connection connection = connection()) {
                ScriptUtils.executeSqlScript(connection,
                        new EncodedResource(new ByteArrayResource(script.toString().getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8));
            }
        }

        void assertV4SnapshotShape() throws Exception {
            assertEquals(18, businessTableCount(), "expected the V4 18-table snapshot");
            assertEquals(33, scalar("SELECT COUNT(*) FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND constraint_type='FOREIGN KEY'"));
            assertEquals(1, scalar("SELECT COUNT(*) FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND constraint_type='CHECK'"));
            assertEquals(1, scalar("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='knowledge_base' AND column_name='is_deleted' AND column_default='0'"));
            assertEquals(1, scalar("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='user' AND column_name='system_role'"));
            assertEquals(1, scalar("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='auth_refresh_token' AND table_type='BASE TABLE'"));
            assertEquals(1, scalar("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='user' AND column_name='id' AND data_type='char' AND character_maximum_length=36 AND collation_name='ascii_bin'"));
        }

        void assertCurrentSnapshotShape() throws Exception {
            assertEquals(19, businessTableCount(), "expected the cumulative 19-table schema snapshot");
            assertEquals(36, scalar("SELECT COUNT(*) FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND constraint_type='FOREIGN KEY'"));
            assertEquals(3, scalar("SELECT COUNT(*) FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND constraint_type='CHECK'"));
            assertEquals(1, scalar("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='file_storage_release_fact' AND table_type='BASE TABLE'"));
            assertEquals(1, scalar("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='file_object' AND column_name='ref_count'"));
            assertEquals(1, scalar("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='processing_task' AND column_name='progress_percent'"));
            assertEquals(1, scalar("SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='processing_task' AND index_name='uq_task_active_resource'"));
        }

        void assertBaselineAtCurrentSnapshot() throws Exception {
            assertEquals("9", flyway().info().current().getVersion().getVersion());
            assertEquals(1, scalar("SELECT COUNT(*) FROM flyway_schema_history WHERE version='9' AND type='BASELINE' AND success=1"));
            assertEquals(0, scalar("SELECT COUNT(*) FROM flyway_schema_history WHERE version IN ('2','3','4') AND type <> 'BASELINE'"));
        }

        void assertVersionNineAfterV4Upgrade() throws Exception {
            assertEquals("9", flyway().info().current().getVersion().getVersion());
            assertEquals(1, scalar("SELECT COUNT(*) FROM flyway_schema_history WHERE version='4' AND type='BASELINE' AND success=1"));
            assertEquals(5, scalar("SELECT COUNT(*) FROM flyway_schema_history WHERE version IN ('5','6','7','8','9') AND success=1"));
        }

        int businessTableCount() throws Exception {
            return scalar("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_type='BASE TABLE' AND table_name <> 'flyway_schema_history'");
        }

        boolean tableExists(String table) throws Exception {
            return scalar("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='" + table + "'") > 0;
        }

        void insertUser(String marker) throws Exception {
            try (Connection connection = connection(); Statement statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO `user`(id,username,email,password_hash,display_name,status,created_at,updated_at) VALUES ('" + UUID.randomUUID() + "','" + marker + "','" + marker + "@test.invalid','hash','S1-01 fixture','ACTIVE',NOW(3),NOW(3))");
            }
        }

        int userCount(String marker) throws Exception {
            try (Connection connection = connection(); Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM `user` WHERE username='" + marker + "'")) {
                rows.next();
                return rows.getInt(1);
            }
        }

        int scalar(String sql) throws Exception {
            try (Connection connection = connection(); Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
                rows.next();
                return rows.getInt(1);
            }
        }

        private Connection connection() throws Exception {
            return DriverManager.getConnection(urlFor(schema), user, password);
        }

        private String urlFor(String database) {
            int queryAt = baseUrl.indexOf('?');
            String query = queryAt < 0 ? "" : baseUrl.substring(queryAt);
            String address = queryAt < 0 ? baseUrl : baseUrl.substring(0, queryAt);
            int authorityStart = address.indexOf("://") + 3;
            int pathAt = address.indexOf('/', authorityStart);
            String authority = pathAt < 0 ? address : address.substring(0, pathAt);
            return authority + "/" + database + query;
        }

        @Override
        public void close() throws Exception {
            if (!created) return;
            // This schema name is unique and was created by this test instance; no external schema is removed.
            try (Connection connection = DriverManager.getConnection(urlFor("mysql"), user, password);
                 Statement statement = connection.createStatement()) {
                statement.execute("DROP DATABASE `" + schema + "`");
            }
        }
    }
}
