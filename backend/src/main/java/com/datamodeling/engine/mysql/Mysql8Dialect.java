package com.datamodeling.engine.mysql;

import com.datamodeling.engine.spi.CanonicalTableSchema;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalColumn;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalIndex;
import com.datamodeling.engine.spi.CanonicalTableSchema.DefaultKind;
import com.datamodeling.engine.spi.EngineDialect;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * MySQL 8.0 (8.0.17+ InnoDB) EngineDialect implementation following docs/specs/mysql-8-dialect-matrix.md.
 */
@Component
public class Mysql8Dialect implements EngineDialect {

    private static final long DEFAULT_LARGE_TABLE_ROWS = 1_000_000L;
    private static final long DEFAULT_LARGE_TABLE_BYTES = 1_073_741_824L;

    private static final Pattern VARCHAR_PATTERN = Pattern.compile("^varchar\\((\\d+)\\)$");
    private static final Pattern DECIMAL_PATTERN = Pattern.compile("^decimal\\((\\d+),(\\d+)\\)$");
    private static final Pattern INT_WIDTH_PATTERN = Pattern.compile("^(tinyint|smallint|mediumint|int|integer|bigint)\\((\\d+)\\)$");
    private static final Pattern TEMPORAL_FSP_PATTERN = Pattern.compile("^(datetime|timestamp)\\((\\d+)\\)$");

    @Override
    public EngineType engineType() {
        return EngineType.MYSQL;
    }

    @Override
    public String normalizeTargetKey(String physicalDatabase, String physicalSchema, String physicalTable, CaseSensitivityMode caseMode) {
        String db = physicalDatabase != null ? physicalDatabase : physicalSchema;
        if (db == null || db.isBlank() || physicalTable == null || physicalTable.isBlank()) {
            throw new IllegalArgumentException("MySQL target requires non-blank database and table name");
        }
        if (caseMode == CaseSensitivityMode.CASE_INSENSITIVE) {
            return "mysql://" + db.toLowerCase(Locale.ROOT) + "/" + physicalTable.toLowerCase(Locale.ROOT);
        }
        return "mysql://" + db + "/" + physicalTable;
    }

    @Override
    public String mapLogicalTypeToCanonical(String logicalType, Integer length, Integer scale) {
        String lt = logicalType.trim().toUpperCase(Locale.ROOT);
        return switch (lt) {
            case "STRING", "VARCHAR" -> "varchar(" + (length != null ? length : 255) + ")";
            case "TEXT" -> "text";
            case "INT", "INTEGER" -> "int";
            case "BIGINT" -> "bigint";
            case "SMALLINT" -> "smallint";
            case "TINYINT" -> "tinyint";
            case "BOOLEAN", "BOOL" -> "tinyint(1)";
            case "DECIMAL", "NUMERIC" -> "decimal(" + (length != null ? length : 10) + "," + (scale != null ? scale : 0) + ")";
            case "DOUBLE" -> "double";
            case "FLOAT" -> "float";
            case "DATE" -> "date";
            case "DATETIME" -> (length != null && length > 0) ? "datetime(" + length + ")" : "datetime";
            case "TIMESTAMP" -> (length != null && length > 0) ? "timestamp(" + length + ")" : "timestamp";
            case "JSON" -> "json";
            case "VARBINARY" -> "varbinary(" + (length != null ? length : 255) + ")";
            default -> normalizeMysqlType(logicalType);
        };
    }

    @Override
    public CanonicalColumn canonicalizeRawColumn(
            String rawColName,
            String rawColumnType,
            boolean nullable,
            String rawDefault,
            String extra,
            String colCharset,
            String colCollation,
            String tableCharset,
            String tableCollation,
            String dbComment,
            int ordinalPosition
    ) {
        String normalizedName = rawColName.toLowerCase(Locale.ROOT);
        String cleanedType = rawColumnType.trim().toLowerCase(Locale.ROOT);
        boolean unsigned = cleanedType.contains("unsigned");
        cleanedType = cleanedType.replaceAll("\\s+unsigned", "").replaceAll("\\s+zerofill", "").trim();
        String canonicalType = normalizeMysqlType(cleanedType);

        String extraUpper = extra == null ? "" : extra.toUpperCase(Locale.ROOT);
        boolean autoIncrement = extraUpper.contains("AUTO_INCREMENT");
        boolean onUpdateCurrentTs = extraUpper.contains("ON UPDATE CURRENT_TIMESTAMP");
        boolean defaultGenerated = extraUpper.contains("DEFAULT_GENERATED");

        DefaultKind defaultKind = DefaultKind.NONE;
        String normalizedDefault = null;
        if (rawDefault != null) {
            boolean isTemporalType = canonicalType.startsWith("datetime") || canonicalType.startsWith("timestamp");
            boolean isCurrentTsExpr = isTemporalType && rawDefault.trim().toUpperCase(Locale.ROOT)
                    .matches("^CURRENT_TIMESTAMP(?:\\(\\d+\\))?$");
            if (defaultGenerated || isCurrentTsExpr) {
                defaultKind = DefaultKind.EXPRESSION;
                normalizedDefault = normalizeTemporalExpression(rawDefault);
            } else {
                defaultKind = DefaultKind.LITERAL;
                normalizedDefault = normalizeLiteralDefault(canonicalType, rawDefault);
            }
        }

        // Eliminate inherited charset/collation to prevent false diffs
        String charsetOverride = (colCharset != null && !colCharset.equalsIgnoreCase(tableCharset))
                ? colCharset.toLowerCase(Locale.ROOT) : null;
        String collationOverride = (colCollation != null && !colCollation.equalsIgnoreCase(tableCollation))
                ? colCollation.toLowerCase(Locale.ROOT) : null;

        return new CanonicalColumn(
                normalizedName,
                canonicalType,
                unsigned,
                nullable,
                defaultKind,
                normalizedDefault,
                autoIncrement,
                onUpdateCurrentTs,
                charsetOverride,
                collationOverride,
                dbComment == null ? "" : dbComment,
                ordinalPosition
        );
    }

    @Override
    public DiffPlan planDiff(String physicalDatabase, CanonicalTableSchema liveOrNull, CanonicalTableSchema target) {
        List<DdlStatement> statements = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        int seq = 1;

        if (liveOrNull == null) {
            String createSql = generateCreateTableSql(physicalDatabase, target);
            statements.add(new DdlStatement(seq, createSql, DataRisk.NONE, RuntimeImpact.LOW, "Create new MySQL InnoDB table"));
            return buildPlan(statements, warnings);
        }

        // V1 does not auto-convert table engine/charset/collation, yet they participate in schema_hash.
        // Fail explicitly rather than emitting an empty diff that would perpetually fail verification.
        if (!safeStr(liveOrNull.engine()).equalsIgnoreCase(safeStr(target.engine()))
                || !safeStr(liveOrNull.tableCharset()).equalsIgnoreCase(safeStr(target.tableCharset()))
                || !safeStr(liveOrNull.tableCollation()).equalsIgnoreCase(safeStr(target.tableCollation()))) {
            throw new IllegalStateException(
                    "目标物理表引擎/字符集/排序规则（"
                            + safeStr(liveOrNull.engine()) + " / " + safeStr(liveOrNull.tableCharset()) + " / " + safeStr(liveOrNull.tableCollation())
                            + "）与模型标准（"
                            + safeStr(target.engine()) + " / " + safeStr(target.tableCharset()) + " / " + safeStr(target.tableCollation())
                            + "）不一致，V1 暂不支持自动变更表级字符集，请先手工对齐后再物化");
        }

        boolean isLargeTable = (liveOrNull.estimatedRows() != null && liveOrNull.estimatedRows() > DEFAULT_LARGE_TABLE_ROWS)
                || (liveOrNull.estimatedDataBytes() != null && liveOrNull.estimatedDataBytes() > DEFAULT_LARGE_TABLE_BYTES);

        Map<String, CanonicalColumn> liveCols = liveOrNull.columns().stream()
                .collect(Collectors.toMap(CanonicalColumn::normalizedName, c -> c));
        Map<String, CanonicalColumn> targetCols = target.columns().stream()
                .collect(Collectors.toMap(CanonicalColumn::normalizedName, c -> c));

        String qualifiedTable = quoteIdent(physicalDatabase) + "." + quoteIdent(target.normalizedTableName());

        // 1. Added columns
        for (CanonicalColumn targetCol : target.columns()) {
            if (!liveCols.containsKey(targetCol.normalizedName())) {
                String sql = "ALTER TABLE " + qualifiedTable + " ADD COLUMN " + columnDefinition(targetCol) + ";";
                boolean nonNullWithoutDefault = !targetCol.nullable() && targetCol.defaultKind() == DefaultKind.NONE;
                DataRisk dataRisk = nonNullWithoutDefault ? DataRisk.BREAKING : DataRisk.NONE;
                RuntimeImpact impact = nonNullWithoutDefault
                        ? (isLargeTable ? RuntimeImpact.HIGH_LOCK_OR_REBUILD : RuntimeImpact.MEDIUM)
                        : RuntimeImpact.LOW;
                statements.add(new DdlStatement(seq++, sql, dataRisk, impact,
                        "Add column " + targetCol.normalizedName()));
            }
        }

        // 2. Modified columns
        for (CanonicalColumn targetCol : target.columns()) {
            CanonicalColumn liveCol = liveCols.get(targetCol.normalizedName());
            if (liveCol == null) {
                continue;
            }
            boolean structuralChanged = isStructurallyDifferent(liveCol, targetCol);
            boolean commentChanged = !Objects.equals(safeStr(liveCol.dbComment()), safeStr(targetCol.dbComment()));

            if (structuralChanged) {
                RiskPair risk = evaluateColumnChangeRisk(liveCol, targetCol, liveOrNull.tableCharset(), isLargeTable);
                String sql = "ALTER TABLE " + qualifiedTable + " MODIFY COLUMN " + columnDefinition(targetCol) + ";";
                statements.add(new DdlStatement(seq++, sql, risk.dataRisk(), risk.runtimeImpact(), risk.reason()));
            } else if (commentChanged) {
                String sql = "ALTER TABLE " + qualifiedTable + " MODIFY COLUMN " + columnDefinition(targetCol) + ";";
                statements.add(new DdlStatement(seq++, sql, DataRisk.NONE, RuntimeImpact.LOW,
                        "Update column comment on " + targetCol.normalizedName()));
                warnings.add("Column comment differs on " + targetCol.normalizedName() + " (non-blocking warning)");
            }
        }

        // 3. Drop obsolete/changed secondary indexes BEFORE dropping columns (prevents DROP INDEX failure after DROP COLUMN)
        Map<String, CanonicalIndex> liveIdx = (liveOrNull.secondaryIndexes() == null ? List.<CanonicalIndex>of() : liveOrNull.secondaryIndexes())
                .stream().collect(Collectors.toMap(CanonicalIndex::normalizedName, i -> i));
        Map<String, CanonicalIndex> targetIdx = (target.secondaryIndexes() == null ? List.<CanonicalIndex>of() : target.secondaryIndexes())
                .stream().collect(Collectors.toMap(CanonicalIndex::normalizedName, i -> i));

        for (CanonicalIndex idx : liveIdx.values()) {
            if (!targetIdx.containsKey(idx.normalizedName()) || !targetIdx.get(idx.normalizedName()).equals(idx)) {
                String sql = "ALTER TABLE " + qualifiedTable + " DROP INDEX " + quoteIdent(idx.normalizedName()) + ";";
                statements.add(new DdlStatement(seq++, sql, DataRisk.NONE, RuntimeImpact.LOW,
                        "Drop index " + idx.normalizedName()));
            }
        }

        // 4. Dropped columns (after dependent secondary indexes are dropped)
        for (CanonicalColumn liveCol : liveOrNull.columns()) {
            if (!targetCols.containsKey(liveCol.normalizedName())) {
                String sql = "ALTER TABLE " + qualifiedTable + " DROP COLUMN " + quoteIdent(liveCol.normalizedName()) + ";";
                RuntimeImpact impact = isLargeTable ? RuntimeImpact.HIGH_LOCK_OR_REBUILD : RuntimeImpact.MEDIUM;
                statements.add(new DdlStatement(seq++, sql, DataRisk.BREAKING, impact,
                        "Drop column " + liveCol.normalizedName()));
            }
        }

        // 5. Primary Key changes
        List<String> livePk = liveOrNull.primaryKeyColumns() == null ? List.of() : liveOrNull.primaryKeyColumns();
        List<String> targetPk = target.primaryKeyColumns() == null ? List.of() : target.primaryKeyColumns();
        if (!livePk.equals(targetPk)) {
            StringBuilder pkSql = new StringBuilder("ALTER TABLE ").append(qualifiedTable);
            if (!livePk.isEmpty()) {
                pkSql.append(" DROP PRIMARY KEY");
                if (!targetPk.isEmpty()) {
                    pkSql.append(", ");
                }
            } else {
                pkSql.append(" ");
            }
            if (!targetPk.isEmpty()) {
                pkSql.append("ADD PRIMARY KEY (")
                        .append(targetPk.stream().map(Mysql8Dialect::quoteIdent).collect(Collectors.joining(", ")))
                        .append(")");
            }
            pkSql.append(";");
            statements.add(new DdlStatement(seq++, pkSql.toString(), DataRisk.BREAKING, RuntimeImpact.HIGH_LOCK_OR_REBUILD,
                    "Modify InnoDB primary key triggers clustered index rebuild"));
        }

        // 6. Add new/modified secondary indexes (after columns & PK are ready)
        for (CanonicalIndex idx : targetIdx.values()) {
            if (!liveIdx.containsKey(idx.normalizedName()) || !liveIdx.get(idx.normalizedName()).equals(idx)) {
                String cols = idx.columns().stream()
                        .map(ic -> ic.prefixLength() != null
                                ? quoteIdent(ic.normalizedColumnName()) + "(" + ic.prefixLength() + ")"
                                : quoteIdent(ic.normalizedColumnName()))
                        .collect(Collectors.joining(", "));
                String sql = "ALTER TABLE " + qualifiedTable + " ADD " + (idx.unique() ? "UNIQUE INDEX " : "INDEX ")
                        + quoteIdent(idx.normalizedName()) + " (" + cols + ");";
                DataRisk dataRisk = idx.unique() ? DataRisk.LOW : DataRisk.NONE;
                RuntimeImpact impact = isLargeTable ? RuntimeImpact.HIGH_LOCK_OR_REBUILD : RuntimeImpact.MEDIUM;
                statements.add(new DdlStatement(seq++, sql, dataRisk, impact,
                        "Add " + (idx.unique() ? "unique " : "") + "index " + idx.normalizedName()));
            }
        }

        // 6. Table comment
        if (!Objects.equals(safeStr(liveOrNull.dbComment()), safeStr(target.dbComment()))) {
            String sql = "ALTER TABLE " + qualifiedTable + " COMMENT = '" + escapeSqlString(safeStr(target.dbComment())) + "';";
            statements.add(new DdlStatement(seq++, sql, DataRisk.NONE, RuntimeImpact.LOW, "Update table comment"));
            warnings.add("Table comment differs (non-blocking warning)");
        }

        return buildPlan(statements, warnings);
    }

    /**
     * Evaluates ALL changed column attributes and merges the MAXIMUM dataRisk and runtimeImpact,
     * preventing compound changes (e.g., NOT NULL -> NULL combined with UNSIGNED -> SIGNED) from under-reporting risk.
     */
    private RiskPair evaluateColumnChangeRisk(CanonicalColumn live, CanonicalColumn target, String tableCharset, boolean isLargeTable) {
        DataRisk maxData = DataRisk.NONE;
        RuntimeImpact maxImpact = RuntimeImpact.LOW;
        List<String> reasons = new ArrayList<>();

        // 1. Type / length / precision / unsigned evaluation
        if (!live.canonicalType().equals(target.canonicalType()) || live.unsigned() != target.unsigned()) {
            if (live.unsigned() != target.unsigned()) {
                maxData = maxRisk(maxData, DataRisk.BREAKING);
                maxImpact = maxImpact(maxImpact, RuntimeImpact.HIGH_LOCK_OR_REBUILD);
                reasons.add("signedness flip on " + target.normalizedName());
            }
            if (!live.canonicalType().equals(target.canonicalType())) {
                Matcher mLive = VARCHAR_PATTERN.matcher(live.canonicalType());
                Matcher mTarget = VARCHAR_PATTERN.matcher(target.canonicalType());
                Matcher dLive = DECIMAL_PATTERN.matcher(live.canonicalType());
                Matcher dTarget = DECIMAL_PATTERN.matcher(target.canonicalType());

                if (mLive.matches() && mTarget.matches()) {
                    int liveLen = Integer.parseInt(mLive.group(1));
                    int targetLen = Integer.parseInt(mTarget.group(1));
                    if (targetLen < liveLen) {
                        maxData = maxRisk(maxData, DataRisk.BREAKING);
                        maxImpact = maxImpact(maxImpact, RuntimeImpact.HIGH_LOCK_OR_REBUILD);
                        reasons.add("narrow varchar (" + liveLen + " -> " + targetLen + ")");
                    } else if (targetLen > liveLen) {
                        int maxBytes = maxBytesPerChar(target.charsetOverride() != null ? target.charsetOverride() : tableCharset);
                        boolean cross255 = (liveLen * maxBytes) <= 255 && (targetLen * maxBytes) > 255;
                        if (cross255) {
                            maxImpact = maxImpact(maxImpact, RuntimeImpact.HIGH_LOCK_OR_REBUILD);
                            reasons.add("widen varchar across 255-byte prefix boundary (COPY)");
                        } else {
                            reasons.add("widen varchar INPLACE (" + liveLen + " -> " + targetLen + ")");
                        }
                    }
                } else if (dLive.matches() && dTarget.matches()) {
                    int lp = Integer.parseInt(dLive.group(1)), ls = Integer.parseInt(dLive.group(2));
                    int tp = Integer.parseInt(dTarget.group(1)), ts = Integer.parseInt(dTarget.group(2));
                    if (tp < lp || ts < ls || (tp - ts) < (lp - ls)) {
                        maxData = maxRisk(maxData, DataRisk.BREAKING);
                        maxImpact = maxImpact(maxImpact, RuntimeImpact.HIGH_LOCK_OR_REBUILD);
                        reasons.add("narrow decimal precision/scale");
                    } else {
                        maxData = maxRisk(maxData, DataRisk.LOW);
                        maxImpact = maxImpact(maxImpact, RuntimeImpact.HIGH_LOCK_OR_REBUILD);
                        reasons.add("widen decimal (table rebuild)");
                    }
                } else if (isCompatibleIntWidening(live.canonicalType(), target.canonicalType()) && live.unsigned() == target.unsigned()) {
                    maxData = maxRisk(maxData, DataRisk.LOW);
                    maxImpact = maxImpact(maxImpact, RuntimeImpact.HIGH_LOCK_OR_REBUILD);
                    reasons.add("compatible integer widening " + live.canonicalType() + " -> " + target.canonicalType());
                } else {
                    maxData = maxRisk(maxData, DataRisk.BREAKING);
                    maxImpact = maxImpact(maxImpact, RuntimeImpact.HIGH_LOCK_OR_REBUILD);
                    reasons.add("incompatible type change " + live.canonicalType() + " -> " + target.canonicalType());
                }
            }
        }

        // 2. Nullability change
        if (live.nullable() && !target.nullable()) {
            maxData = maxRisk(maxData, DataRisk.BREAKING);
            maxImpact = maxImpact(maxImpact, RuntimeImpact.HIGH_LOCK_OR_REBUILD);
            reasons.add("tighten NULL -> NOT NULL");
        } else if (!live.nullable() && target.nullable()) {
            maxImpact = maxImpact(maxImpact, RuntimeImpact.HIGH_LOCK_OR_REBUILD);
            reasons.add("relax NOT NULL -> NULL (rebuild)");
        }

        // 3. Charset / collation / auto_increment / on-update
        if (!Objects.equals(live.charsetOverride(), target.charsetOverride())
                || !Objects.equals(live.collationOverride(), target.collationOverride())) {
            maxData = maxRisk(maxData, DataRisk.BREAKING);
            maxImpact = maxImpact(maxImpact, RuntimeImpact.HIGH_LOCK_OR_REBUILD);
            reasons.add("charset/collation change");
        }
        if (live.autoIncrement() != target.autoIncrement()) {
            maxImpact = maxImpact(maxImpact, RuntimeImpact.MEDIUM);
            reasons.add("auto_increment change");
        }
        if (reasons.isEmpty()) {
            reasons.add("modify column default/metadata on " + target.normalizedName());
        }
        if (isLargeTable && maxImpact != RuntimeImpact.LOW) {
            maxImpact = RuntimeImpact.HIGH_LOCK_OR_REBUILD;
        }
        return new RiskPair(maxData, maxImpact, String.join("; ", reasons));
    }

    private DataRisk maxRisk(DataRisk a, DataRisk b) {
        return a.ordinal() >= b.ordinal() ? a : b;
    }

    private RuntimeImpact maxImpact(RuntimeImpact a, RuntimeImpact b) {
        return a.ordinal() >= b.ordinal() ? a : b;
    }

    private String generateCreateTableSql(String physicalDatabase, CanonicalTableSchema target) {
        StringBuilder sb = new StringBuilder();
        sb.append("CREATE TABLE ")
                .append(quoteIdent(physicalDatabase)).append(".").append(quoteIdent(target.normalizedTableName()))
                .append(" (\n");

        List<String> lines = new ArrayList<>();
        for (CanonicalColumn col : target.columns()) {
            lines.add("  " + columnDefinition(col));
        }
        if (target.primaryKeyColumns() != null && !target.primaryKeyColumns().isEmpty()) {
            lines.add("  PRIMARY KEY (" + target.primaryKeyColumns().stream()
                    .map(Mysql8Dialect::quoteIdent).collect(Collectors.joining(", ")) + ")");
        }
        if (target.secondaryIndexes() != null) {
            for (CanonicalIndex idx : target.secondaryIndexes()) {
                String cols = idx.columns().stream()
                        .map(ic -> ic.prefixLength() != null
                                ? quoteIdent(ic.normalizedColumnName()) + "(" + ic.prefixLength() + ")"
                                : quoteIdent(ic.normalizedColumnName()))
                        .collect(Collectors.joining(", "));
                lines.add("  " + (idx.unique() ? "UNIQUE KEY " : "KEY ") + quoteIdent(idx.normalizedName()) + " (" + cols + ")");
            }
        }
        sb.append(String.join(",\n", lines)).append("\n) ENGINE=").append(target.engine())
                .append(" DEFAULT CHARSET=").append(target.tableCharset())
                .append(" COLLATE=").append(target.tableCollation());
        if (target.dbComment() != null && !target.dbComment().isEmpty()) {
            sb.append(" COMMENT='").append(escapeSqlString(target.dbComment())).append("'");
        }
        sb.append(";");
        return sb.toString();
    }

    private String columnDefinition(CanonicalColumn col) {
        StringBuilder sb = new StringBuilder();
        sb.append(quoteIdent(col.normalizedName())).append(" ").append(col.canonicalType());
        if (col.unsigned()) {
            sb.append(" UNSIGNED");
        }
        if (col.charsetOverride() != null) {
            sb.append(" CHARACTER SET ").append(col.charsetOverride());
        }
        if (col.collationOverride() != null) {
            sb.append(" COLLATE ").append(col.collationOverride());
        }
        sb.append(col.nullable() ? " NULL" : " NOT NULL");
        if (col.autoIncrement()) {
            sb.append(" AUTO_INCREMENT");
        }
        if (col.defaultKind() == DefaultKind.EXPRESSION && col.defaultValue() != null) {
            sb.append(" DEFAULT ").append(col.defaultValue());
        } else if (col.defaultKind() == DefaultKind.LITERAL && col.defaultValue() != null) {
            if (isNoLiteralDefaultType(col.canonicalType())) {
                throw new IllegalArgumentException(
                        "MySQL 8.0 不支持为 " + col.canonicalType() + " 字段 `" + col.normalizedName() + "` 设置字面量默认值");
            }
            sb.append(" DEFAULT '").append(escapeSqlString(col.defaultValue())).append("'");
        }
        if (col.onUpdateCurrentTimestamp()) {
            ParsedColumnType parsed = parseCanonicalType(col.canonicalType());
            if (parsed.lengthVal() != null && parsed.lengthVal() > 0) {
                sb.append(" ON UPDATE CURRENT_TIMESTAMP(").append(parsed.lengthVal()).append(")");
            } else {
                sb.append(" ON UPDATE CURRENT_TIMESTAMP");
            }
        }
        if (col.dbComment() != null && !col.dbComment().isEmpty()) {
            sb.append(" COMMENT '").append(escapeSqlString(col.dbComment())).append("'");
        }
        return sb.toString();
    }

    public record ParsedColumnType(String baseType, Integer lengthVal, Integer scaleVal) {}

    private static final Pattern CANONICAL_TYPE_ARGS_PATTERN =
            Pattern.compile("^([a-z0-9_]+)(?:\\((\\d+)(?:,(\\d+))?\\))?$");

    public static ParsedColumnType parseCanonicalType(String canonicalType) {
        if ("tinyint(1)".equals(canonicalType)) {
            return new ParsedColumnType("tinyint(1)", null, null);
        }
        Matcher m = CANONICAL_TYPE_ARGS_PATTERN.matcher(canonicalType);
        if (m.matches()) {
            return new ParsedColumnType(
                    m.group(1),
                    m.group(2) != null ? Integer.parseInt(m.group(2)) : null,
                    m.group(3) != null ? Integer.parseInt(m.group(3)) : null
            );
        }
        return new ParsedColumnType(canonicalType, null, null);
    }

    public static boolean isNoLiteralDefaultType(String typeStr) {
        if (typeStr == null) return false;
        String base = typeStr.trim().toLowerCase(Locale.ROOT);
        int paren = base.indexOf('(');
        if (paren > 0) base = base.substring(0, paren);
        return Set.of("text", "tinytext", "mediumtext", "longtext",
                "blob", "tinyblob", "mediumblob", "longblob", "json").contains(base);
    }

    private String normalizeMysqlType(String raw) {
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.equals("bool") || s.equals("boolean")) {
            return "tinyint(1)";
        }
        if (s.equals("integer")) {
            return "int";
        }
        if (s.equals("decimal") || s.equals("numeric") || s.equals("dec")) {
            return "decimal(10,0)";
        }
        if (s.startsWith("numeric(")) {
            s = "decimal(" + s.substring("numeric(".length());
        }
        if (s.startsWith("dec(")) {
            s = "decimal(" + s.substring("dec(".length());
        }
        Matcher intMatcher = INT_WIDTH_PATTERN.matcher(s);
        if (intMatcher.matches()) {
            String base = intMatcher.group(1);
            int width = Integer.parseInt(intMatcher.group(2));
            if (base.equals("tinyint") && width == 1) {
                return "tinyint(1)";
            }
            return base.equals("integer") ? "int" : base;
        }
        Matcher fspMatcher = TEMPORAL_FSP_PATTERN.matcher(s);
        if (fspMatcher.matches()) {
            String base = fspMatcher.group(1);
            int fsp = Integer.parseInt(fspMatcher.group(2));
            return fsp == 0 ? base : base + "(" + fsp + ")";
        }
        return s;
    }

    private String normalizeTemporalExpression(String raw) {
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (upper.equals("CURRENT_TIMESTAMP()")) {
            return "CURRENT_TIMESTAMP";
        }
        return upper;
    }

    private String normalizeLiteralDefault(String canonicalType, String rawDefault) {
        Matcher dm = DECIMAL_PATTERN.matcher(canonicalType);
        if (dm.matches()) {
            int scale = Integer.parseInt(dm.group(2));
            try {
                return new BigDecimal(rawDefault.trim()).setScale(scale).toPlainString();
            } catch (NumberFormatException ignored) {
                return rawDefault;
            }
        }
        return rawDefault;
    }

    private boolean isStructurallyDifferent(CanonicalColumn a, CanonicalColumn b) {
        return !a.canonicalType().equals(b.canonicalType())
                || a.unsigned() != b.unsigned()
                || a.nullable() != b.nullable()
                || a.defaultKind() != b.defaultKind()
                || !Objects.equals(a.defaultValue(), b.defaultValue())
                || a.autoIncrement() != b.autoIncrement()
                || a.onUpdateCurrentTimestamp() != b.onUpdateCurrentTimestamp()
                || !Objects.equals(a.charsetOverride(), b.charsetOverride())
                || !Objects.equals(a.collationOverride(), b.collationOverride());
    }

    private boolean isCompatibleIntWidening(String from, String to) {
        List<String> order = List.of("tinyint", "smallint", "mediumint", "int", "bigint");
        int fi = order.indexOf(from);
        int ti = order.indexOf(to);
        return fi >= 0 && ti > fi;
    }

    private int maxBytesPerChar(String charset) {
        if (charset == null) {
            return 4;
        }
        String c = charset.toLowerCase(Locale.ROOT);
        if (c.startsWith("utf8mb4")) return 4;
        if (c.startsWith("utf8")) return 3;
        if (c.startsWith("latin1") || c.startsWith("ascii")) return 1;
        return 4;
    }

    private DiffPlan buildPlan(List<DdlStatement> statements, List<String> warnings) {
        DataRisk maxData = statements.stream().map(DdlStatement::dataRisk)
                .max(Comparator.comparingInt(Enum::ordinal)).orElse(DataRisk.NONE);
        RuntimeImpact maxImpact = statements.stream().map(DdlStatement::runtimeImpact)
                .max(Comparator.comparingInt(Enum::ordinal)).orElse(RuntimeImpact.LOW);
        return new DiffPlan(statements, warnings, maxData, maxImpact);
    }

    private static String quoteIdent(String ident) {
        return "`" + ident.replace("`", "``") + "`";
    }

    private static String escapeSqlString(String val) {
        return val.replace("'", "''");
    }

    private static String safeStr(String s) {
        return s == null ? "" : s;
    }

    private record RiskPair(DataRisk dataRisk, RuntimeImpact runtimeImpact, String reason) {}
}
