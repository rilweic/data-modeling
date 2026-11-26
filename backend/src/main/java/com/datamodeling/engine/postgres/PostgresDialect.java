package com.datamodeling.engine.postgres;

import com.datamodeling.engine.spi.CanonicalTableSchema;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalColumn;
import com.datamodeling.engine.spi.CanonicalTableSchema.DefaultKind;
import com.datamodeling.engine.spi.EngineDialect;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.stream.Collectors;

/**
 * PostgreSQL 15/16 EngineDialect plugin.
 */
@Component
public class PostgresDialect implements EngineDialect {

    @Override
    public EngineType engineType() {
        return EngineType.POSTGRES;
    }

    @Override
    public String normalizeTargetKey(String physicalDatabase, String physicalSchema, String physicalTable, CaseSensitivityMode caseMode) {
        String db = (physicalDatabase == null || physicalDatabase.isBlank()) ? "postgres" : physicalDatabase.toLowerCase(Locale.ROOT);
        String schema = (physicalSchema == null || physicalSchema.isBlank()) ? "public" : physicalSchema.toLowerCase(Locale.ROOT);
        String table = (caseMode == CaseSensitivityMode.CASE_INSENSITIVE)
                ? physicalTable.toLowerCase(Locale.ROOT) : physicalTable;
        return "postgres://" + db + "/" + schema + "/" + table;
    }

    @Override
    public String mapLogicalTypeToCanonical(String logicalType, Integer length, Integer scale) {
        String lt = logicalType.trim().toUpperCase(Locale.ROOT);
        return switch (lt) {
            case "STRING", "VARCHAR" -> "varchar(" + (length != null ? length : 255) + ")";
            case "TEXT" -> "text";
            case "INT", "INTEGER" -> "integer";
            case "BIGINT" -> "bigint";
            case "SMALLINT", "TINYINT" -> "smallint";
            case "BOOLEAN", "BOOL" -> "boolean";
            case "DECIMAL", "NUMERIC" -> "numeric(" + (length != null ? length : 10) + "," + (scale != null ? scale : 0) + ")";
            case "DOUBLE" -> "double precision";
            case "FLOAT" -> "real";
            case "DATE" -> "date";
            case "DATETIME", "TIMESTAMP" -> "timestamp";
            case "JSON" -> "jsonb";
            case "VARBINARY" -> "bytea";
            default -> logicalType.trim().toLowerCase(Locale.ROOT);
        };
    }

    @Override
    public CanonicalColumn canonicalizeRawColumn(
            String rawColName, String rawColumnType, boolean nullable, String rawDefault, String extra,
            String colCharset, String colCollation, String tableCharset, String tableCollation,
            String dbComment, int ordinalPosition
    ) {
        String normType = rawColumnType.trim().toLowerCase(Locale.ROOT)
                .replace("character varying", "varchar")
                .replace("int4", "integer")
                .replace("int8", "bigint")
                .replace("int2", "smallint")
                .replace("bool", "boolean");
        DefaultKind kind = DefaultKind.NONE;
        String def = null;
        if (rawDefault != null && !rawDefault.isBlank()) {
            if (rawDefault.toUpperCase(Locale.ROOT).contains("CURRENT_TIMESTAMP") || rawDefault.contains("(")) {
                kind = DefaultKind.EXPRESSION;
                def = rawDefault.trim();
            } else {
                kind = DefaultKind.LITERAL;
                def = rawDefault.trim();
            }
        }
        return new CanonicalColumn(
                rawColName.toLowerCase(Locale.ROOT), normType, false, nullable, kind, def,
                extra != null && extra.toUpperCase(Locale.ROOT).contains("IDENTITY"),
                false, null, null, dbComment == null ? "" : dbComment, ordinalPosition
        );
    }

    @Override
    public DiffPlan planDiff(String physicalSchema, CanonicalTableSchema liveOrNull, CanonicalTableSchema target) {
        String schema = (physicalSchema == null || physicalSchema.isBlank()) ? "public" : physicalSchema;
        String qTable = quote(schema) + "." + quote(target.normalizedTableName());
        List<DdlStatement> stmts = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        int seq = 1;

        if (liveOrNull == null) {
            List<String> lines = new ArrayList<>();
            for (CanonicalColumn c : target.columns()) {
                lines.add("  " + colDef(c));
            }
            if (target.primaryKeyColumns() != null && !target.primaryKeyColumns().isEmpty()) {
                lines.add("  PRIMARY KEY (" + target.primaryKeyColumns().stream().map(PostgresDialect::quote).collect(Collectors.joining(", ")) + ")");
            }
            String sql = "CREATE TABLE " + qTable + " (\n" + String.join(",\n", lines) + "\n);";
            stmts.add(new DdlStatement(seq++, sql, DataRisk.NONE, RuntimeImpact.LOW, "Create PostgreSQL table"));
            if (target.dbComment() != null && !target.dbComment().isBlank()) {
                stmts.add(new DdlStatement(seq++,
                        "COMMENT ON TABLE " + qTable + " IS '" + target.dbComment().replace("'", "''") + "';",
                        DataRisk.NONE, RuntimeImpact.LOW, "Set table comment"));
            }
            return buildPlan(stmts, warnings);
        }

        Map<String, CanonicalColumn> liveMap = liveOrNull.columns().stream()
                .collect(Collectors.toMap(CanonicalColumn::normalizedName, c -> c));
        Map<String, CanonicalColumn> targetMap = target.columns().stream()
                .collect(Collectors.toMap(CanonicalColumn::normalizedName, c -> c));

        for (CanonicalColumn tc : target.columns()) {
            CanonicalColumn lc = liveMap.get(tc.normalizedName());
            if (lc == null) {
                boolean breaking = !tc.nullable() && tc.defaultKind() == DefaultKind.NONE;
                stmts.add(new DdlStatement(seq++,
                        "ALTER TABLE " + qTable + " ADD COLUMN " + colDef(tc) + ";",
                        breaking ? DataRisk.BREAKING : DataRisk.NONE,
                        breaking ? RuntimeImpact.MEDIUM : RuntimeImpact.LOW,
                        "Add column " + tc.normalizedName()));
            } else if (!lc.canonicalType().equals(tc.canonicalType())) {
                stmts.add(new DdlStatement(seq++,
                        "ALTER TABLE " + qTable + " ALTER COLUMN " + quote(tc.normalizedName()) + " TYPE " + tc.canonicalType() + ";",
                        DataRisk.BREAKING, RuntimeImpact.HIGH_LOCK_OR_REBUILD,
                        "Alter column type on " + tc.normalizedName()));
            }
        }
        for (CanonicalColumn lc : liveOrNull.columns()) {
            if (!targetMap.containsKey(lc.normalizedName())) {
                stmts.add(new DdlStatement(seq++,
                        "ALTER TABLE " + qTable + " DROP COLUMN " + quote(lc.normalizedName()) + ";",
                        DataRisk.BREAKING, RuntimeImpact.MEDIUM, "Drop column " + lc.normalizedName()));
            }
        }
        return buildPlan(stmts, warnings);
    }

    private String colDef(CanonicalColumn c) {
        StringBuilder sb = new StringBuilder(quote(c.normalizedName())).append(" ").append(c.canonicalType());
        if (!c.nullable()) sb.append(" NOT NULL");
        if (c.defaultKind() == DefaultKind.EXPRESSION && c.defaultValue() != null) {
            sb.append(" DEFAULT ").append(c.defaultValue());
        } else if (c.defaultKind() == DefaultKind.LITERAL && c.defaultValue() != null) {
            sb.append(" DEFAULT '").append(c.defaultValue().replace("'", "''")).append("'");
        }
        return sb.toString();
    }

    private DiffPlan buildPlan(List<DdlStatement> stmts, List<String> warnings) {
        DataRisk maxData = stmts.stream().map(DdlStatement::dataRisk).max(Comparator.comparingInt(Enum::ordinal)).orElse(DataRisk.NONE);
        RuntimeImpact maxImpact = stmts.stream().map(DdlStatement::runtimeImpact).max(Comparator.comparingInt(Enum::ordinal)).orElse(RuntimeImpact.LOW);
        return new DiffPlan(stmts, warnings, maxData, maxImpact);
    }

    private static String quote(String ident) {
        return "\"" + ident.replace("\"", "\"\"") + "\"";
    }
}
