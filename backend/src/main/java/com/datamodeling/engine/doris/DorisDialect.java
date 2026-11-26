package com.datamodeling.engine.doris;

import com.datamodeling.engine.spi.CanonicalTableSchema;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalColumn;
import com.datamodeling.engine.spi.CanonicalTableSchema.DefaultKind;
import com.datamodeling.engine.spi.EngineDialect;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Apache Doris 2.x/3.x EngineDialect plugin supporting DUPLICATE/UNIQUE/AGGREGATE models and hash bucketing.
 */
@Component
public class DorisDialect implements EngineDialect {

    @Override
    public EngineType engineType() {
        return EngineType.DORIS;
    }

    @Override
    public String normalizeTargetKey(String physicalDatabase, String physicalSchema, String physicalTable, CaseSensitivityMode caseMode) {
        String db = physicalDatabase != null ? physicalDatabase : physicalSchema;
        if (db == null || db.isBlank() || physicalTable == null || physicalTable.isBlank()) {
            throw new IllegalArgumentException("Doris target requires database and table name");
        }
        return "doris://" + db.toLowerCase(Locale.ROOT) + "/" + physicalTable.toLowerCase(Locale.ROOT);
    }

    @Override
    public String mapLogicalTypeToCanonical(String logicalType, Integer length, Integer scale) {
        String lt = logicalType.trim().toUpperCase(Locale.ROOT);
        return switch (lt) {
            case "STRING" -> (length != null && length > 0) ? "VARCHAR(" + length + ")" : "STRING";
            case "VARCHAR" -> "VARCHAR(" + (length != null ? length : 255) + ")";
            case "TEXT" -> "STRING";
            case "INT", "INTEGER" -> "INT";
            case "BIGINT" -> "BIGINT";
            case "SMALLINT" -> "SMALLINT";
            case "TINYINT" -> "TINYINT";
            case "BOOLEAN", "BOOL" -> "BOOLEAN";
            case "DECIMAL", "NUMERIC" -> "DECIMAL(" + (length != null ? length : 18) + "," + (scale != null ? scale : 2) + ")";
            case "DOUBLE" -> "DOUBLE";
            case "FLOAT" -> "FLOAT";
            case "DATE" -> "DATEV2";
            case "DATETIME", "TIMESTAMP" -> "DATETIMEV2(" + (length != null ? Math.min(length, 6) : 0) + ")";
            case "JSON" -> "JSON";
            default -> logicalType.trim().toUpperCase(Locale.ROOT);
        };
    }

    @Override
    public CanonicalColumn canonicalizeRawColumn(
            String rawColName, String rawColumnType, boolean nullable, String rawDefault, String extra,
            String colCharset, String colCollation, String tableCharset, String tableCollation,
            String dbComment, int ordinalPosition
    ) {
        String normType = rawColumnType.trim().toUpperCase(Locale.ROOT);
        DefaultKind kind = (rawDefault != null && !rawDefault.isBlank()) ? DefaultKind.LITERAL : DefaultKind.NONE;
        return new CanonicalColumn(
                rawColName.toLowerCase(Locale.ROOT), normType, false, nullable, kind, rawDefault,
                false, false, null, null, dbComment == null ? "" : dbComment, ordinalPosition
        );
    }

    @Override
    public DiffPlan planDiff(String physicalDatabase, CanonicalTableSchema liveOrNull, CanonicalTableSchema target) {
        String qTable = quote(physicalDatabase) + "." + quote(target.normalizedTableName());
        List<DdlStatement> stmts = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        int seq = 1;

        if (liveOrNull == null) {
            List<String> lines = target.columns().stream().map(c -> "  " + colDef(c)).toList();
            List<String> keyCols = (target.primaryKeyColumns() != null && !target.primaryKeyColumns().isEmpty())
                    ? target.primaryKeyColumns()
                    : List.of(target.columns().get(0).normalizedName());
            String keyList = keyCols.stream().map(DorisDialect::quote).collect(Collectors.joining(", "));
            String modelClause = "UNIQUE KEY(" + keyList + ")";
            String distCol = quote(keyCols.get(0));

            StringBuilder sql = new StringBuilder();
            sql.append("CREATE TABLE ").append(qTable).append(" (\n")
                    .append(String.join(",\n", lines)).append("\n)\n")
                    .append(modelClause).append("\n")
                    .append("COMMENT '").append((target.dbComment() == null ? "" : target.dbComment()).replace("'", "''")).append("'\n")
                    .append("DISTRIBUTED BY HASH(").append(distCol).append(") BUCKETS AUTO\n")
                    .append("PROPERTIES (\"replication_num\" = \"1\");");
            stmts.add(new DdlStatement(seq, sql.toString(), DataRisk.NONE, RuntimeImpact.LOW, "Create Apache Doris table"));
            return buildPlan(stmts, warnings);
        }

        Map<String, CanonicalColumn> liveMap = liveOrNull.columns().stream()
                .collect(Collectors.toMap(CanonicalColumn::normalizedName, c -> c));
        Map<String, CanonicalColumn> targetMap = target.columns().stream()
                .collect(Collectors.toMap(CanonicalColumn::normalizedName, c -> c));

        // Key / bucket change in Doris requires table rebuild
        List<String> livePk = liveOrNull.primaryKeyColumns() == null ? List.of() : liveOrNull.primaryKeyColumns();
        List<String> targetPk = target.primaryKeyColumns() == null ? List.of() : target.primaryKeyColumns();
        if (!livePk.equals(targetPk)) {
            stmts.add(new DdlStatement(seq++,
                    "-- Doris KEY/BUCKETING change requires creating a new table and migrating data for " + qTable,
                    DataRisk.BREAKING, RuntimeImpact.HIGH_LOCK_OR_REBUILD,
                    "Doris key/bucket modification requires table rebuild"));
        }

        for (CanonicalColumn tc : target.columns()) {
            CanonicalColumn lc = liveMap.get(tc.normalizedName());
            if (lc == null) {
                stmts.add(new DdlStatement(seq++,
                        "ALTER TABLE " + qTable + " ADD COLUMN " + colDef(tc) + ";",
                        DataRisk.NONE, RuntimeImpact.LOW, "Add Doris column " + tc.normalizedName()));
            } else if (!lc.canonicalType().equals(tc.canonicalType())) {
                stmts.add(new DdlStatement(seq++,
                        "ALTER TABLE " + qTable + " MODIFY COLUMN " + colDef(tc) + ";",
                        DataRisk.BREAKING, RuntimeImpact.HIGH_LOCK_OR_REBUILD,
                        "Modify Doris column " + tc.normalizedName() + " (async schema change job)"));
            }
        }
        for (CanonicalColumn lc : liveOrNull.columns()) {
            if (!targetMap.containsKey(lc.normalizedName())) {
                stmts.add(new DdlStatement(seq++,
                        "ALTER TABLE " + qTable + " DROP COLUMN " + quote(lc.normalizedName()) + ";",
                        DataRisk.BREAKING, RuntimeImpact.MEDIUM, "Drop Doris column " + lc.normalizedName()));
            }
        }
        return buildPlan(stmts, warnings);
    }

    private String colDef(CanonicalColumn c) {
        StringBuilder sb = new StringBuilder(quote(c.normalizedName())).append(" ").append(c.canonicalType());
        sb.append(c.nullable() ? " NULL" : " NOT NULL");
        if (c.defaultKind() == DefaultKind.LITERAL && c.defaultValue() != null) {
            sb.append(" DEFAULT '").append(c.defaultValue().replace("'", "''")).append("'");
        }
        if (c.dbComment() != null && !c.dbComment().isEmpty()) {
            sb.append(" COMMENT '").append(c.dbComment().replace("'", "''")).append("'");
        }
        return sb.toString();
    }

    private DiffPlan buildPlan(List<DdlStatement> stmts, List<String> warnings) {
        DataRisk maxData = stmts.stream().map(DdlStatement::dataRisk).max(Comparator.comparingInt(Enum::ordinal)).orElse(DataRisk.NONE);
        RuntimeImpact maxImpact = stmts.stream().map(DdlStatement::runtimeImpact).max(Comparator.comparingInt(Enum::ordinal)).orElse(RuntimeImpact.LOW);
        return new DiffPlan(stmts, warnings, maxData, maxImpact);
    }

    private static String quote(String ident) {
        return "`" + ident.replace("`", "``") + "`";
    }
}
