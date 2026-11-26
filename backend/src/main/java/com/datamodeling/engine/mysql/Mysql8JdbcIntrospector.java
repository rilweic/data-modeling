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
            String errorMessage
    ) {}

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

            // 4. Read primary key & B-Tree secondary indexes
            List<String> pkCols = new ArrayList<>();
            Map<String, Boolean> idxUnique = new LinkedHashMap<>();
            Map<String, List<IndexColumn>> idxCols = new LinkedHashMap<>();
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
                        if (colName == null) continue; // functional index unmanaged in Phase 1
                        String normCol = colName.toLowerCase(Locale.ROOT);
                        if ("PRIMARY".equalsIgnoreCase(idxName)) {
                            pkCols.add(normCol);
                        } else if ("BTREE".equalsIgnoreCase(idxType)) {
                            String normIdx = idxName.toLowerCase(Locale.ROOT);
                            idxUnique.putIfAbsent(normIdx, rs.getInt("NON_UNIQUE") == 0);
                            Integer subPart = rs.getObject("SUB_PART", Integer.class);
                            idxCols.computeIfAbsent(normIdx, k -> new ArrayList<>())
                                    .add(new IndexColumn(normCol, subPart));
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
            return new IntrospectResult(IntrospectState.EXISTS, schema, schema.computeSchemaHash(), null);
        } catch (Exception e) {
            return new IntrospectResult(IntrospectState.INTROSPECTION_UNKNOWN, null, null, e.getMessage());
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
