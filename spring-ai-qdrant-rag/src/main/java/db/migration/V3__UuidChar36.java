package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.*;

/** Converts every MySQL BINARY(16) UUID column to canonical CHAR(36), preserving rows and keys. */
public class V3__UuidChar36 extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        var connection = context.getConnection();
        String catalog = connection.getCatalog();
        DatabaseMetaData md = connection.getMetaData();
        List<Table> tables = new ArrayList<>();
        try (ResultSet rs = md.getTables(catalog, null, "%", new String[]{"TABLE"})) {
            while (rs.next()) {
                String name = rs.getString("TABLE_NAME");
                Table table = readTable(md, catalog, name);
                if (!table.uuidColumns.isEmpty() || table.columns.stream().anyMatch(c -> c.name.startsWith("__uuid36_"))) tables.add(table);
            }
        }

        try (Statement s = connection.createStatement()) {
            dropCheckIfPresent(connection, s, "embedding_profile", "ck_profile_scope_owner");

            // Add missing shadow columns. This also resumes safely if a previous MySQL DDL step committed.
            for (Table t : tables) {
                for (Column c : t.uuidColumns) {
                    if (t.columns.stream().noneMatch(existing -> existing.name.equalsIgnoreCase(c.shadowName()))) {
                        s.execute("ALTER TABLE " + q(t.name) + " ADD COLUMN " + q(c.shadowName()) +
                                " CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL");
                    }
                    s.execute("UPDATE " + q(t.name) + " SET " + q(c.shadowName()) +
                            " = BIN_TO_UUID(" + q(c.name) + ", 0)");
                }
            }

            for (Table t : tables) for (ForeignKey fk : t.foreignKeys)
                s.execute("ALTER TABLE " + q(t.name) + " DROP FOREIGN KEY " + q(fk.name));

            for (Table t : tables) for (Index ix : t.indexes)
                s.execute("ALTER TABLE " + q(t.name) + (ix.primary ? " DROP PRIMARY KEY" : " DROP INDEX " + q(ix.name)));

            for (Table t : tables) {
                for (Column c : t.uuidColumns) {
                    s.execute("ALTER TABLE " + q(t.name) + " DROP COLUMN " + q(c.name) + ", CHANGE COLUMN " +
                            q(c.shadowName()) + " " + q(c.name) + " CHAR(36) CHARACTER SET ascii COLLATE ascii_bin " +
                            (c.nullable ? "NULL" : "NOT NULL"));
                }
            }
            restoreIndexesAndConstraints(connection, s);
        }
    }

    private static void dropCheckIfPresent(java.sql.Connection c, Statement s, String table, String check) throws SQLException {
        try (var ps = c.prepareStatement("SELECT COUNT(*) FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND table_name=? AND constraint_name=? AND constraint_type='CHECK'")) {
            ps.setString(1, table); ps.setString(2, check);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); if (rs.getInt(1) > 0) s.execute("ALTER TABLE " + q(table) + " DROP CHECK " + q(check)); }
        }
    }

    private static void restoreIndexesAndConstraints(java.sql.Connection c, Statement s) throws SQLException {
        String[][] indexes = {
            {"user","PRIMARY","id"},{"user","uq_user_username","username","U"},{"user","uq_user_email","email","U"},
            {"tenant","PRIMARY","id"},
            {"tenant_member","PRIMARY","id"},{"tenant_member","uq_tm_user_tenant","user_id,tenant_id","U"},{"tenant_member","uq_tm_tenant_user","tenant_id,user_id","U"},{"tenant_member","ix_tm_user_status","user_id,status"},{"tenant_member","ix_tm_tenant_status_role","tenant_id,status,role"},
            {"embedding_profile","PRIMARY","id"},{"embedding_profile","uq_profile_collection","collection_name","U"},{"embedding_profile","uq_profile_scope_owner_id","scope,owner_tenant_id,id","U"},{"embedding_profile","ix_profile_owner","owner_tenant_id"},
            {"knowledge_base","PRIMARY","id"},{"knowledge_base","uq_kb_tenant_id","tenant_id,id","U"},{"knowledge_base","uq_kb_tenant_name","tenant_id,name","U"},{"knowledge_base","ix_kb_tenant_status_updated","tenant_id,status,updated_at"},
            {"knowledge_base_member","PRIMARY","id"},{"knowledge_base_member","uq_kbm_kb_user","knowledge_base_id,user_id","U"},{"knowledge_base_member","ix_kbm_tenant_user","tenant_id,user_id"},{"knowledge_base_member","ix_kbm_user_status_kb","user_id,status,knowledge_base_id"},
            {"file_object","PRIMARY","id"},{"file_object","uq_file_tenant_id","tenant_id,id","U"},{"file_object","uq_file_tenant_sha","tenant_id,sha256","U"},{"file_object","uq_file_storage_key","storage_key","U"},{"file_object","ix_file_cleanup","storage_status,updated_at"},
            {"document","PRIMARY","id"},{"document","uq_doc_tenant_id","tenant_id,id","U"},{"document","uq_doc_kb_id","knowledge_base_id,id","U"},{"document","ix_doc_kb_status_created","knowledge_base_id,status,created_at"},{"document","ix_doc_tenant_status_deleted","tenant_id,status,deleted_at"},
            {"document_version","PRIMARY","id"},{"document_version","uq_dv_doc_version","document_id,version_no","U"},{"document_version","uq_dv_doc_id","document_id,id","U"},{"document_version","uq_dv_tenant_id","tenant_id,id","U"},{"document_version","ix_dv_doc_status_created","document_id,status,created_at"},
            {"processing_task","PRIMARY","id"},{"processing_task","ix_task_claim","status,available_at,lease_expires_at,priority"},{"processing_task","ix_task_tenant_status_created","tenant_id,status,created_at"},
            {"chunk","PRIMARY","id"},{"chunk","uq_chunk_version_index","document_version_id,chunk_index","U"},{"chunk","uq_chunk_version_id","document_version_id,id","U"},
            {"chunk_vector","PRIMARY","chunk_id,embedding_profile_id"},{"chunk_vector","ix_cv_profile_status_updated","embedding_profile_id,index_status,updated_at"},
            {"chat_session","PRIMARY","id"},{"chat_session","ix_session_tenant_user_updated","tenant_id,user_id,updated_at"},
            {"chat_message","PRIMARY","id"},{"chat_message","uq_message_session_sequence","session_id,sequence_no","U"},
            {"citation","PRIMARY","id"},{"citation","uq_citation_message_rank","message_id,`rank`","U"},{"citation","ix_citation_doc_version","document_id,document_version_id"},{"citation","ix_citation_version_chunk","document_version_id,chunk_id"},
            {"audit_log","PRIMARY","id"},{"audit_log","ix_audit_tenant_created","tenant_id,created_at"},{"audit_log","ix_audit_action_created","action,created_at"},
            {"tenant_quota","PRIMARY","id"},{"tenant_quota","uq_quota_tenant_key","tenant_id,quota_key","U"}
        };
        for (String[] ix : indexes) {
            String table = ix[0], name = ix[1], cols = ix[2];
            if (indexExists(c, table, name)) {
                s.execute("ALTER TABLE " + q(table) + ("PRIMARY".equals(name) ? " DROP PRIMARY KEY" : " DROP INDEX " + q(name)));
            }
            if ("PRIMARY".equals(name)) s.execute("ALTER TABLE " + q(table) + " ADD PRIMARY KEY (" + cols + ")");
            else s.execute("ALTER TABLE " + q(table) + " ADD " + (ix.length > 3 && "U".equals(ix[3]) ? "UNIQUE " : "") + "INDEX " + q(name) + " (" + cols + ")");
        }
        String[] fks = {
            "ALTER TABLE tenant_member ADD CONSTRAINT fk_tm_tenant FOREIGN KEY(tenant_id) REFERENCES tenant(id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE tenant_member ADD CONSTRAINT fk_tm_user FOREIGN KEY(user_id) REFERENCES `user`(id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE embedding_profile ADD CONSTRAINT fk_profile_owner FOREIGN KEY(owner_tenant_id) REFERENCES tenant(id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE knowledge_base ADD CONSTRAINT fk_kb_tenant FOREIGN KEY(tenant_id) REFERENCES tenant(id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE knowledge_base ADD CONSTRAINT fk_kb_creator FOREIGN KEY(created_by) REFERENCES `user`(id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE knowledge_base ADD CONSTRAINT fk_kb_profile FOREIGN KEY(active_embedding_profile_id) REFERENCES embedding_profile(id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE knowledge_base_member ADD CONSTRAINT fk_kbm_kb_tenant FOREIGN KEY(tenant_id,knowledge_base_id) REFERENCES knowledge_base(tenant_id,id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE knowledge_base_member ADD CONSTRAINT fk_kbm_tm FOREIGN KEY(tenant_id,user_id) REFERENCES tenant_member(tenant_id,user_id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE knowledge_base_member ADD CONSTRAINT fk_kbm_creator FOREIGN KEY(created_by) REFERENCES `user`(id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE file_object ADD CONSTRAINT fk_file_tenant FOREIGN KEY(tenant_id) REFERENCES tenant(id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE document ADD CONSTRAINT fk_doc_kb_tenant FOREIGN KEY(tenant_id,knowledge_base_id) REFERENCES knowledge_base(tenant_id,id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE document ADD CONSTRAINT fk_doc_creator FOREIGN KEY(created_by) REFERENCES `user`(id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE document_version ADD CONSTRAINT fk_dv_doc_tenant FOREIGN KEY(tenant_id,document_id) REFERENCES document(tenant_id,id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE document_version ADD CONSTRAINT fk_dv_file_tenant FOREIGN KEY(tenant_id,source_file_id) REFERENCES file_object(tenant_id,id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE document_version ADD CONSTRAINT fk_dv_creator FOREIGN KEY(created_by) REFERENCES `user`(id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE processing_task ADD CONSTRAINT fk_task_tenant FOREIGN KEY(tenant_id) REFERENCES tenant(id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE processing_task ADD CONSTRAINT fk_task_creator FOREIGN KEY(created_by) REFERENCES `user`(id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE chunk ADD CONSTRAINT fk_chunk_version FOREIGN KEY(document_version_id) REFERENCES document_version(id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE chunk_vector ADD CONSTRAINT fk_cv_chunk FOREIGN KEY(chunk_id) REFERENCES chunk(id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE chunk_vector ADD CONSTRAINT fk_cv_profile FOREIGN KEY(embedding_profile_id) REFERENCES embedding_profile(id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE chat_session ADD CONSTRAINT fk_session_tenant FOREIGN KEY(tenant_id) REFERENCES tenant(id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE chat_session ADD CONSTRAINT fk_session_user FOREIGN KEY(user_id) REFERENCES `user`(id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE chat_session ADD CONSTRAINT fk_session_kb_tenant FOREIGN KEY(tenant_id,knowledge_base_id) REFERENCES knowledge_base(tenant_id,id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE chat_message ADD CONSTRAINT fk_message_session FOREIGN KEY(session_id) REFERENCES chat_session(id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE citation ADD CONSTRAINT fk_citation_message FOREIGN KEY(message_id) REFERENCES chat_message(id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE citation ADD CONSTRAINT fk_citation_document_version FOREIGN KEY(document_id,document_version_id) REFERENCES document_version(document_id,id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE citation ADD CONSTRAINT fk_citation_version_chunk FOREIGN KEY(document_version_id,chunk_id) REFERENCES chunk(document_version_id,id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE audit_log ADD CONSTRAINT fk_audit_tenant FOREIGN KEY(tenant_id) REFERENCES tenant(id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE audit_log ADD CONSTRAINT fk_audit_actor FOREIGN KEY(actor_user_id) REFERENCES `user`(id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE tenant_quota ADD CONSTRAINT fk_quota_tenant FOREIGN KEY(tenant_id) REFERENCES tenant(id) ON DELETE RESTRICT ON UPDATE RESTRICT",
            "ALTER TABLE document ADD CONSTRAINT fk_doc_active_version FOREIGN KEY(id,active_version_id) REFERENCES document_version(document_id,id) ON DELETE RESTRICT ON UPDATE RESTRICT"
        };
        for (String ddl : fks) {
            String table = ddl.substring("ALTER TABLE ".length(), ddl.indexOf(" ADD CONSTRAINT "));
            String name = ddl.substring(ddl.indexOf(" ADD CONSTRAINT ") + " ADD CONSTRAINT ".length(), ddl.indexOf(" FOREIGN KEY"));
            if (foreignKeyExists(c, table, name)) s.execute("ALTER TABLE " + table + " DROP FOREIGN KEY " + name);
            s.execute(ddl);
        }
        if (!checkExists(c, "embedding_profile", "ck_profile_scope_owner"))
            s.execute("ALTER TABLE embedding_profile ADD CONSTRAINT ck_profile_scope_owner CHECK ((scope='SYSTEM' AND owner_tenant_id IS NULL) OR (scope='TENANT' AND owner_tenant_id IS NOT NULL))");
    }

    private static boolean indexExists(java.sql.Connection c, String table, String index) throws SQLException {
        try (var ps = c.prepareStatement("SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name=? AND index_name=?")) { ps.setString(1, table); ps.setString(2, index); try (ResultSet rs=ps.executeQuery()) { rs.next(); return rs.getInt(1)>0; } }
    }
    private static boolean foreignKeyExists(java.sql.Connection c, String table, String fk) throws SQLException {
        try (var ps = c.prepareStatement("SELECT COUNT(*) FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND table_name=? AND constraint_name=? AND constraint_type='FOREIGN KEY'")) { ps.setString(1, table.replace("`", "")); ps.setString(2, fk.replace("`", "")); try (ResultSet rs=ps.executeQuery()) { rs.next(); return rs.getInt(1)>0; } }
    }
    private static boolean checkExists(java.sql.Connection c, String table, String check) throws SQLException {
        try (var ps = c.prepareStatement("SELECT COUNT(*) FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND table_name=? AND constraint_name=? AND constraint_type='CHECK'")) { ps.setString(1, table); ps.setString(2, check); try (ResultSet rs=ps.executeQuery()) { rs.next(); return rs.getInt(1)>0; } }
    }

    private static Table readTable(DatabaseMetaData md, String catalog, String name) throws SQLException {
        Table t = new Table(name);
        try (ResultSet rs = md.getColumns(catalog, null, name, "%")) {
            while (rs.next()) {
                String col = rs.getString("COLUMN_NAME");
                int type = rs.getInt("DATA_TYPE");
                int size = rs.getInt("COLUMN_SIZE");
                boolean nullable = rs.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls;
                Column c = new Column(col, nullable);
                t.columns.add(c);
                if (type == java.sql.Types.BINARY && size == 16) t.uuidColumns.add(c);
            }
        }
        Map<String, Index> indexes = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        try (var ps = md.getConnection().prepareStatement(
                "SELECT index_name, non_unique, seq_in_index, column_name, sub_part, collation " +
                        "FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = ? " +
                        "ORDER BY index_name, seq_in_index")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String indexName = rs.getString("INDEX_NAME");
                String column = rs.getString("COLUMN_NAME");
                if (indexName == null || column == null) continue;
                boolean primary = "PRIMARY".equalsIgnoreCase(indexName);
                Index ix = indexes.computeIfAbsent(indexName, n -> new Index(n, primary, !rsBoolean(rs, "NON_UNIQUE")));
                int prefix = rs.getInt("SUB_PART");
                String direction = "D".equalsIgnoreCase(rsString(rs, "COLLATION")) ? " DESC" : "";
                ix.parts.add(new IndexPart(rs.getInt("SEQ_IN_INDEX"), column, prefix, direction));
            }
            }
        }
        for (Index ix : indexes.values()) { ix.parts.sort(Comparator.comparingInt(p -> p.ordinal)); t.indexes.add(ix); }

        Map<String, ForeignKey> fks = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        try (ResultSet rs = md.getImportedKeys(catalog, null, name)) {
            while (rs.next()) {
                String fkName = rs.getString("FK_NAME");
                if (fkName == null) throw new SQLException("Unnamed FK in " + name + " is not supported by this migration");
                ForeignKey fk = fks.computeIfAbsent(fkName, n -> new ForeignKey(n,
                        rsString(rs, "PKTABLE_NAME"), rule(rsInt(rs, "DELETE_RULE")), rule(rsInt(rs, "UPDATE_RULE"))));
                fk.parts.add(new ForeignKeyPart(rs.getInt("KEY_SEQ"), rs.getString("FKCOLUMN_NAME"), rs.getString("PKCOLUMN_NAME")));
            }
        }
        for (ForeignKey fk : fks.values()) {
            fk.parts.sort(Comparator.comparingInt(p -> p.seq));
            fk.columns.addAll(fk.parts.stream().map(p -> q(p.local)).toList());
            fk.referencedColumns.addAll(fk.parts.stream().map(p -> q(p.remote)).toList());
            t.foreignKeys.add(fk);
        }
        t.indexes.sort(Comparator.comparing((Index i) -> !i.primary).thenComparing(i -> i.name));
        return t;
    }

    private static boolean rsBoolean(ResultSet rs, String col) { try { return rs.getBoolean(col); } catch (SQLException e) { throw new IllegalStateException(e); } }
    private static String rsString(ResultSet rs, String col) { try { return rs.getString(col); } catch (SQLException e) { throw new IllegalStateException(e); } }
    private static int rsInt(ResultSet rs, String col) { try { return rs.getInt(col); } catch (SQLException e) { throw new IllegalStateException(e); } }
    private static String rule(int rule) {
        return switch (rule) {
            case DatabaseMetaData.importedKeyCascade -> "CASCADE";
            case DatabaseMetaData.importedKeySetNull -> "SET NULL";
            case DatabaseMetaData.importedKeySetDefault -> "SET DEFAULT";
            case DatabaseMetaData.importedKeyNoAction -> "NO ACTION";
            default -> "RESTRICT";
        };
    }
    private static String q(String id) { return "`" + id.replace("`", "``") + "`"; }

    private static final class Table {
        final String name; final List<Column> columns = new ArrayList<>(), uuidColumns = new ArrayList<>();
        final List<Index> indexes = new ArrayList<>(); final List<ForeignKey> foreignKeys = new ArrayList<>();
        Table(String name) { this.name = name; }
    }
    private record Column(String name, boolean nullable) { String shadowName() { return "__uuid36_" + name; } }
    private static final class Index {
        final String name; final boolean primary, unique; final List<IndexPart> parts = new ArrayList<>();
        Index(String name, boolean primary, boolean unique) { this.name = name; this.primary = primary; this.unique = unique; }
    }
    private record IndexPart(int ordinal, String column, int prefix, String direction) {
        String sql() { return q(column) + (prefix > 0 ? "(" + prefix + ")" : "") + direction; }
    }
    private static final class ForeignKey {
        final String name, referencedTable, onDelete, onUpdate;
        final List<ForeignKeyPart> parts = new ArrayList<>(); final List<String> columns = new ArrayList<>(), referencedColumns = new ArrayList<>();
        ForeignKey(String name, String referencedTable, String onDelete, String onUpdate) {
            this.name = name; this.referencedTable = referencedTable; this.onDelete = onDelete; this.onUpdate = onUpdate;
        }
    }
    private record ForeignKeyPart(int seq, String local, String remote) { }
}
