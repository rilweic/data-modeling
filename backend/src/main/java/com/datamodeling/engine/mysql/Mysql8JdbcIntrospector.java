package com.datamodeling.engine.mysql;

import com.datamodeling.engine.spi.CanonicalTableSchema;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalColumn;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalIndex;
import com.datamodeling.engine.spi.CanonicalTableSchema.IndexColumn;
import com.datamodeling.engine.spi.EngineDialect.CaseSensitivityMode;
import com.datamodeling.engine.spi.EngineDialect.IntrospectState;
import org.springframework.stereotype.Component;

import java.sql.*;
import java.util.*;

/**
 * Live JDBC introspector for MySQL 8.0 following docs/specs/mysql-8-dialect-matrix.md.
 * Strictly distinguishes EXISTS, TARGET_NOT_EXISTS, and INTROSPECTION_UNKNOWN.
 */
@Component
public class Mysql8JdbcIntrospector {

    private final Mysql8Dialect dialect;

    public Mysql8JdbcIntrospector(Mysql8Dialect dialect) {
        this.dialect = dialect;
    }

    public record ProbeResult(
            boolean success,
            String serverVersion,
            CaseSensitivityMode caseSensitivityMode,
            long elapsedMillis,
            String message
    ) {}

    public record IntrospectResult(
            IntrospectState state,
            CanonicalTableSchema schema,
            String schemaHash,
            String errorMessage,
            List<String> unmanagedIndexes
    ) {
        public IntrospectResult(IntrospectState state, CanonicalTableSchema schema, String schemaHash, String errorMessage) {
            this(state, schema, schemaHash, errorMessage, List.of());
        }
    }

    public ProbeResult probeConnection(String host, int port, String username, String password) {
        long start = System.currentTimeMillis();
        String url = buildJdbcUrl(host, port, "information_schema");
        try (Connection conn = DriverManager.getConnection(url, username, password);
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT VERSION(), @@lower_case_table_names")) {
            if (rs.next()) {
                String version = rs.getString(1);
                int lowerCaseMode = rs.getInt(2);
                CaseSensitivityMode mode = (lowerCaseMode == 0)
                        ? CaseSensitivityMode.CASE_SENSITIVE
                        : CaseSensitivityMode.CASE_INSENSITIVE;
                return new ProbeResult(true, version, mode, System.currentTimeMillis() - start, "Connected");
            }
            return new ProbeResult(false, null, CaseSensitivityMode.CASE_SENSITIVE, System.currentTimeMillis() - start, "Empty probe response");
        } catch (Exception e) {
            return new ProbeResult(false, null, CaseSensitivityMode.CASE_SENSITIVE, System.currentTimeMillis() - start, e.getMessage());
        }
    }

    public IntrospectResult introspectTable(String host, int port, String username, String password,
                                            String physicalDb, String physicalTable, CaseSensitivityMode caseMode) {
        String url = buildJdbcUrl(host, port, "information_schema");
        try (Connection conn = DriverManager.getConnection(url, username, password)) {
            // 1. Verify schema visibility first so lack of privileges is NEVER misclassified as TARGET_NOT_EXISTS
            boolean schemaVisible;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT SCHEMA_NAME FROM INFORMATION_SCHEMA.SCHEMATA WHERE SCHEMA_NAME = ?")) {
                ps.setString(1, physicalDb);
                try (ResultSet rs = ps.executeQuery()) {
                    schemaVisible = rs.next();
                }
            }
            if (!schemaVisible) {
                return new IntrospectResult(IntrospectState.INTROSPECTION_UNKNOWN, null, null,
                        "Target schema '" + physicalDb + "' is not visible (missing schema or insufficient metadata privilege)");
            }

            // 2. Check table existence & type
            String tableType = null;
            String engine = null;
            String tableCollation = null;
            String tableComment = null;
            Long tableRows = null;
            Long dataLength = null;
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT TABLE_TYPE, ENGINE, TABLE_COLLATION, TABLE_COMMENT, TABLE_ROWS, DATA_LENGTH
                    FROM INFORMATION_SCHEMA.TABLES
                    WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?
                    """)) {
                ps.setString(1, physicalDb);
                ps.setString(2, physicalTable);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        // A visible schema can still contain tables hidden by table-level grants.
                        // Only conclude absence when the account has schema-wide or global SELECT.
                        if (!hasSchemaWideMetadataVisibility(conn, physicalDb)) {
                            return new IntrospectResult(IntrospectState.INTROSPECTION_UNKNOWN, null, null,
                                    "Cannot establish schema-wide table visibility; target may be hidden by privileges");
                        }
                        return new IntrospectResult(IntrospectState.TARGET_NOT_EXISTS, null, null, null);
                    }
                    tableType = rs.getString("TABLE_TYPE");
                    engine = rs.getString("ENGINE");
                    tableCollation = rs.getString("TABLE_COLLATION");
                    tableComment = rs.getString("TABLE_COMMENT");
                    tableRows = rs.getObject("TABLE_ROWS", Long.class);
                    dataLength = rs.getObject("DATA_LENGTH", Long.class);
                }
            }

            if (!"BASE TABLE".equalsIgnoreCase(tableType)) {
                return new IntrospectResult(IntrospectState.INTROSPECTION_UNKNOWN, null, null,
                        "Target object is '" + tableType + "', not a managed BASE TABLE");
            }
            if (!"InnoDB".equalsIgnoreCase(engine)) {
                return new IntrospectResult(IntrospectState.INTROSPECTION_UNKNOWN, null, null,
                        "Target table engine is '" + engine + "', only InnoDB tables are managed");
            }

            String tableCharset = extractCharsetFromCollation(tableCollation);

            // 3. Read columns
            List<CanonicalColumn> columns = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, COLUMN_DEFAULT, EXTRA,
                           CHARACTER_SET_NAME, COLLATION_NAME, COLUMN_COMMENT, ORDINAL_POSITION
                    FROM INFORMATION_SCHEMA.COLUMNS
                    WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?
                    ORDER BY ORDINAL_POSITION ASC
                    """)) {
                ps.setString(1, physicalDb);
                ps.setString(2, physicalTable);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        columns.add(dialect.canonicalizeRawColumn(
                                rs.getString("COLUMN_NAME"),
                                rs.getString("COLUMN_TYPE"),
                                "YES".equalsIgnoreCase(rs.getString("IS_NULLABLE")),
                                rs.getString("COLUMN_DEFAULT"),
                                rs.getString("EXTRA"),
                                rs.getString("CHARACTER_SET_NAME"),
                                rs.getString("COLLATION_NAME"),
                                tableCharset,
                                tableCollation,
                                rs.getString("COLUMN_COMMENT"),
                                rs.getInt("ORDINAL_POSITION")
                        ));
                    }
                }
            }
            if (columns.isEmpty()) {
                return new IntrospectResult(IntrospectState.INTROSPECTION_UNKNOWN, null, null,
                        "Failed to read columns for target table (possible permission restriction)");
            }

            // 4. Read primary key, B-Tree secondary indexes, and track any unmanaged indexes (FULLTEXT/SPATIAL/functional)
            List<String> pkCols = new ArrayList<>();
            Map<String, Boolean> idxUnique = new LinkedHashMap<>();
            Map<String, List<IndexColumn>> idxCols = new LinkedHashMap<>();
            Set<String> unmanagedIndexes = new LinkedHashSet<>();
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT INDEX_NAME, NON_UNIQUE, COLUMN_NAME, SUB_PART, INDEX_TYPE
                    FROM INFORMATION_SCHEMA.STATISTICS
                    WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?
                    ORDER BY INDEX_NAME ASC, SEQ_IN_INDEX ASC
                    """)) {
                ps.setString(1, physicalDb);
                ps.setString(2, physicalTable);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String idxName = rs.getString("INDEX_NAME");
                        String idxType = rs.getString("INDEX_TYPE");
                        String colName = rs.getString("COLUMN_NAME");
                        if (colName == null) {
                            unmanagedIndexes.add(idxName + " (FUNCTIONAL)");
                            continue;
                        }
                        String normCol = colName.toLowerCase(Locale.ROOT);
                        if ("PRIMARY".equalsIgnoreCase(idxName)) {
                            pkCols.add(normCol);
                        } else if ("BTREE".equalsIgnoreCase(idxType)) {
                            String normIdx = idxName.toLowerCase(Locale.ROOT);
                            idxUnique.putIfAbsent(normIdx, rs.getInt("NON_UNIQUE") == 0);
                            Integer subPart = rs.getObject("SUB_PART", Integer.class);
                            idxCols.computeIfAbsent(normIdx, k -> new ArrayList<>())
                                    .add(new IndexColumn(normCol, subPart));
                        } else {
                            unmanagedIndexes.add(idxName + " (" + (idxType == null ? "UNMANAGED" : idxType) + ")");
                        }
                    }
                }
            }

            List<CanonicalIndex> secondaryIndexes = new ArrayList<>();
            for (Map.Entry<String, List<IndexColumn>> e : idxCols.entrySet()) {
                secondaryIndexes.add(new CanonicalIndex(e.getKey(), idxUnique.get(e.getKey()), e.getValue()));
            }

            String normTable = (caseMode == CaseSensitivityMode.CASE_INSENSITIVE)
                    ? physicalTable.toLowerCase(Locale.ROOT) : physicalTable;

            CanonicalTableSchema schema = new CanonicalTableSchema(
                    normTable,
                    engine == null ? "InnoDB" : engine,
                    tableCharset,
                    tableCollation == null ? "utf8mb4_0900_ai_ci" : tableCollation,
                    tableComment == null ? "" : tableComment,
                    columns,
                    pkCols,
                    secondaryIndexes,
                    tableRows,
                    dataLength
            );
            return new IntrospectResult(IntrospectState.EXISTS, schema, schema.computeSchemaHash(), null,
                    List.copyOf(unmanagedIndexes));
        } catch (Exception e) {
            return new IntrospectResult(IntrospectState.INTROSPECTION_UNKNOWN, null, null, e.getMessage());
        }
    }

    private boolean hasSchemaWideMetadataVisibility(Connection conn, String database) throws SQLException {
        String grantee = "CONCAT(QUOTE(SUBSTRING_INDEX(CURRENT_USER(), '@', 1)), '@', "
                + "QUOTE(SUBSTRING_INDEX(CURRENT_USER(), '@', -1)))";
        String sql = "SELECT 1 FROM INFORMATION_SCHEMA.USER_PRIVILEGES WHERE GRANTEE = " + grantee
                + " AND PRIVILEGE_TYPE = 'SELECT' UNION ALL SELECT 1 FROM INFORMATION_SCHEMA.SCHEMA_PRIVILEGES "
                + "WHERE GRANTEE = " + grantee
                + " AND (TABLE_SCHEMA = ? OR REPLACE(TABLE_SCHEMA, '\\\\_', '_') = ?) AND PRIVILEGE_TYPE = 'SELECT' LIMIT 1";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, database);
            ps.setString(2, database);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    public record PhysicalTableSummary(String tableName, String engine, String tableComment, Long tableRows) {}

    public record StatementExecResult(boolean succeeded, boolean outcomeUnknown, long durationMs, String errorMessage) {}

    public List<PhysicalTableSummary> listTablesInSchema(String host, int port, String username, String password, String physicalDb) {
        String url = buildJdbcUrl(host, port, "information_schema");
        List<PhysicalTableSummary> result = new ArrayList<>();
        try (Connection conn = DriverManager.getConnection(url, username, password);
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT TABLE_NAME, ENGINE, TABLE_COMMENT, TABLE_ROWS
                     FROM INFORMATION_SCHEMA.TABLES
                     WHERE TABLE_SCHEMA = ? AND TABLE_TYPE = 'BASE TABLE'
                     ORDER BY TABLE_NAME ASC
                     """)) {
            ps.setString(1, physicalDb);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(new PhysicalTableSummary(
                            rs.getString("TABLE_NAME"),
                            rs.getString("ENGINE"),
                            rs.getString("TABLE_COMMENT"),
                            rs.getObject("TABLE_ROWS", Long.class)
                    ));
                }
            }
            return result;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to list tables in schema " + physicalDb + ": " + e.getMessage(), e);
        }
    }

    public boolean hasActiveDdlOnTable(String host, int port, String username, String password,
                                       String physicalDb, String physicalTable) {
        String url = buildJdbcUrl(host, port, "information_schema");
        try (Connection conn = DriverManager.getConnection(url, username, password)) {
            // Without global PROCESS privilege, PROCESSLIST silently hides sessions owned by other accounts.
            if (!hasGlobalProcessPrivilege(conn)) {
                throw new IllegalStateException(
                        "当前数据源账号缺少全局 PROCESS 权限，无法确认其他会话是否存在未结束 DDL，保持隔离保护");
            }
            // Layer 1: Check MySQL 8 performance_schema.metadata_locks for any active exclusive/upgradable table lock
            if (hasActiveMetadataLock(conn, physicalDb, physicalTable)) {
                return true;
            }
            // Layer 2: Check INFORMATION_SCHEMA.PROCESSLIST after stripping SQL comments (handles /* ... */ ALTER TABLE ...)
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT STATE, INFO FROM INFORMATION_SCHEMA.PROCESSLIST
                    WHERE ID <> CONNECTION_ID()
                      AND COMMAND <> 'Sleep'
                      AND (DB = ? OR (INFO IS NOT NULL AND LOWER(INFO) LIKE CONCAT('%', LOWER(?), '%')))
                    """)) {
                ps.setString(1, physicalDb);
                ps.setString(2, physicalTable);
                try (ResultSet rs = ps.executeQuery()) {
                    String tblLower = physicalTable.toLowerCase(Locale.ROOT);
                    while (rs.next()) {
                        String state = rs.getString("STATE");
                        String info = rs.getString("INFO");
                        if (isActiveDdlSession(state, info, tblLower)) {
                            return true;
                        }
                    }
                }
            }
            return false;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("无法核查目标库活动 DDL 会话: " + e.getMessage(), e);
        }
    }

    private boolean hasActiveMetadataLock(Connection conn, String physicalDb, String physicalTable) {
        // Fail-closed: verify performance_schema and MDL instrumentation are enabled before trusting empty lock results.
        try {
            if (!isMetadataLockMonitoringEnabled(conn)) {
                throw new IllegalStateException(
                        "目标库未开启 performance_schema 或 MDL 锁采集（wait/lock/metadata/sql/mdl），无法排除存储过程/隐式会话中的活动 DDL，保持隔离保护");
            }
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT 1 FROM performance_schema.metadata_locks
                    WHERE OBJECT_TYPE = 'TABLE'
                      AND OBJECT_SCHEMA = ?
                      AND OBJECT_NAME = ?
                      AND LOCK_TYPE IN ('EXCLUSIVE', 'SHARED_NO_WRITE', 'SHARED_UPGRADABLE')
                      AND OWNER_THREAD_ID <> PS_CURRENT_THREAD_ID()
                    LIMIT 1
                    """)) {
                ps.setString(1, physicalDb);
                ps.setString(2, physicalTable);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next();
                }
            }
        } catch (IllegalStateException e) {
            throw e;
        } catch (SQLException e) {
            throw new IllegalStateException(
                    "无法可靠读取 performance_schema.metadata_locks（可能缺少 SELECT 权限或性能模式受限），保持隔离保护: " + e.getMessage(), e);
        }
    }

    private boolean isMetadataLockMonitoringEnabled(Connection conn) throws SQLException {
        boolean pfsOn = false;
        try (PreparedStatement ps = conn.prepareStatement("SHOW VARIABLES LIKE 'performance_schema'");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                pfsOn = "ON".equalsIgnoreCase(rs.getString(2));
            }
        }
        if (!pfsOn) {
            return false;
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT ENABLED FROM performance_schema.setup_instruments WHERE NAME = 'wait/lock/metadata/sql/mdl' LIMIT 1");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() && "YES".equalsIgnoreCase(rs.getString("ENABLED"));
        }
    }

    public static boolean isActiveDdlSession(String state, String rawSql, String tableNameLower) {
        if (state != null) {
            String st = state.toLowerCase(Locale.ROOT);
            if (st.contains("metadata lock") || st.contains("altering")
                    || st.contains("copy to tmp table") || st.contains("creating table")) {
                if (rawSql == null || rawSql.toLowerCase(Locale.ROOT).contains(tableNameLower)) {
                    return true;
                }
            }
        }
        return isDdlStatementOnTable(rawSql, tableNameLower);
    }

    public static boolean isDdlStatementOnTable(String rawSql, String tableNameLower) {
        if (rawSql == null || rawSql.isBlank()) return false;
        String stripped = stripLeadingSqlComments(rawSql).toUpperCase(Locale.ROOT);
        boolean isDdl = stripped.matches("(?s)^(ALTER|CREATE|DROP|RENAME|TRUNCATE|OPTIMIZE)\\s+.*");
        return isDdl && rawSql.toLowerCase(Locale.ROOT).contains(tableNameLower);
    }

    static String stripLeadingSqlComments(String sql) {
        String s = sql.trim();
        while (!s.isEmpty()) {
            if (s.startsWith("/*")) {
                int end = s.indexOf("*/", 2);
                if (end < 0) return "";
                s = s.substring(end + 2).trim();
            } else if (s.startsWith("--") || s.startsWith("#")) {
                int nl = s.indexOf('\n');
                if (nl < 0) return "";
                s = s.substring(nl + 1).trim();
            } else {
                break;
            }
        }
        return s;
    }

    private boolean hasGlobalProcessPrivilege(Connection conn) throws SQLException {
        String grantee = "CONCAT(QUOTE(SUBSTRING_INDEX(CURRENT_USER(), '@', 1)), '@', "
                + "QUOTE(SUBSTRING_INDEX(CURRENT_USER(), '@', -1)))";
        String sql = "SELECT 1 FROM INFORMATION_SCHEMA.USER_PRIVILEGES WHERE GRANTEE = " + grantee
                + " AND PRIVILEGE_TYPE = 'PROCESS' LIMIT 1";
        try (PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            return rs.next();
        }
    }

    public StatementExecResult executeDdlStatement(String host, int port, String username, String password, String physicalDb, String ddlSql) {
        long start = System.currentTimeMillis();
        String url = buildJdbcUrl(host, port, physicalDb);
        try (Connection conn = DriverManager.getConnection(url, username, password);
             Statement st = conn.createStatement()) {
            st.setQueryTimeout(30);
            st.execute(ddlSql);
            return new StatementExecResult(true, false, System.currentTimeMillis() - start, null);
        } catch (SQLTimeoutException | SQLTransientConnectionException | SQLNonTransientConnectionException e) {
            // Network drop or timeout: DDL may still be running or have committed on target -> UNKNOWN
            return new StatementExecResult(false, true, System.currentTimeMillis() - start, e.getMessage());
        } catch (SQLException e) {
            String state = e.getSQLState() == null ? "" : e.getSQLState();
            boolean unknown = state.startsWith("08"); // SQLState 08xxx = connection exception
            return new StatementExecResult(false, unknown, System.currentTimeMillis() - start, e.getMessage());
        }
    }

    private String buildJdbcUrl(String host, int port, String db) {
        return "jdbc:mysql://" + host + ":" + port + "/" + db
                + "?connectTimeout=5000&socketTimeout=10000&useUnicode=true&characterEncoding=utf8&allowPublicKeyRetrieval=true&useSSL=false";
    }

    private String extractCharsetFromCollation(String collation) {
        if (collation == null || !collation.contains("_")) {
            return "utf8mb4";
        }
        return collation.substring(0, collation.indexOf('_')).toLowerCase(Locale.ROOT);
    }
}
