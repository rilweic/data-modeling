package com.datamodeling.modeling.service;

import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.engine.mysql.Mysql8Dialect;
import com.datamodeling.engine.spi.CanonicalTableSchema;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalColumn;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalIndex;
import com.datamodeling.engine.spi.CanonicalTableSchema.IndexColumn;
import com.datamodeling.modeling.service.ModelingService.LayerView;
import com.datamodeling.modeling.service.ModelingService.ModelColumnInput;
import com.datamodeling.modeling.service.ModelingService.ModelIndexColumnInput;
import com.datamodeling.modeling.service.ModelingService.ModelIndexInput;
import com.datamodeling.standards.domain.StandardModels.DataElementVersionSnapshot;
import com.datamodeling.standards.service.DataElementService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Cohesive validator and canonicalizer for model table columns, B-Tree secondary indexes,
 * and STRICT-layer data-element compliance checks.
 */
@Component
public class ModelSchemaValidator {

    private final Mysql8Dialect mysql8Dialect;
    private final DataElementService dataElementService;

    public ModelSchemaValidator(Mysql8Dialect mysql8Dialect, DataElementService dataElementService) {
        this.mysql8Dialect = mysql8Dialect;
        this.dataElementService = dataElementService;
    }

    public CanonicalTableSchema toCanonicalSchema(
            String tableName, String dbComment, List<ModelColumnInput> cols, List<ModelIndexInput> indexes
    ) {
        List<CanonicalColumn> canonicalCols = new ArrayList<>();
        List<String> pkCols = new ArrayList<>();
        int pos = 1;
        for (ModelColumnInput c : cols) {
            String rawType = buildRawMysqlType(c);
            StringBuilder extra = new StringBuilder();
            if (c.autoIncrement()) extra.append("AUTO_INCREMENT ");
            if (c.onUpdateCurrentTs()) extra.append("ON UPDATE CURRENT_TIMESTAMP ");
            if ("EXPRESSION".equalsIgnoreCase(c.defaultKind())) extra.append("DEFAULT_GENERATED ");

            String rawDef = "NONE".equalsIgnoreCase(c.defaultKind()) ? null : c.defaultValue();
            CanonicalColumn cc = mysql8Dialect.canonicalizeRawColumn(
                    c.colName(), rawType, !c.isPk() && c.nullable(), rawDef, extra.toString(),
                    null, null, "utf8mb4", "utf8mb4_0900_ai_ci", c.dbComment(), pos++
            );
            canonicalCols.add(cc);
            if (c.isPk()) {
                pkCols.add(cc.normalizedName());
            }
        }
        List<CanonicalIndex> canonicalIndexes = new ArrayList<>();
        if (indexes != null) {
            for (ModelIndexInput idx : indexes) {
                List<IndexColumn> idxCols = (idx.columns() == null ? List.<ModelIndexColumnInput>of() : idx.columns())
                        .stream()
                        .map(ic -> new IndexColumn(ic.colName().trim().toLowerCase(Locale.ROOT), ic.prefixLength()))
                        .toList();
                canonicalIndexes.add(new CanonicalIndex(
                        idx.indexName().trim().toLowerCase(Locale.ROOT), idx.uniqueFlag(), idxCols));
            }
        }
        return new CanonicalTableSchema(
                tableName, "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", safe(dbComment),
                canonicalCols, pkCols, canonicalIndexes, null, null
        );
    }

    public void validateColumnsAgainstStandards(long tenantId, LayerView layer, List<ModelColumnInput> columns) {
        boolean strict = "STRICT".equalsIgnoreCase(layer.enforcementLevel());
        for (ModelColumnInput col : columns) {
            if ("LITERAL".equalsIgnoreCase(col.defaultKind())
                    && col.defaultValue() != null && !col.defaultValue().isEmpty()
                    && Mysql8Dialect.isNoLiteralDefaultType(col.physicalType())) {
                throw new DomainException(HttpStatus.BAD_REQUEST,
                        "MySQL 8.0 不支持为 " + col.physicalType() + " 字段 `" + col.colName() + "` 设置字面量默认值");
            }
            boolean hasId = col.dataElementId() != null;
            boolean hasVer = col.dataElementVersion() != null;
            if (hasId != hasVer) {
                throw new DomainException(HttpStatus.BAD_REQUEST,
                        "字段 " + col.colName() + " 绑定数据元时必须同时指定 dataElementId 和已发布的 dataElementVersion");
            }
            if (!hasId) {
                continue;
            }
            DataElementVersionSnapshot de = dataElementService.getVersion(tenantId, col.dataElementId(), col.dataElementVersion());
            if (!strict) {
                continue;
            }

            String expectedCanonical = mysql8Dialect.mapLogicalTypeToCanonical(de.logicalType(), de.lengthVal(), de.scaleVal());
            String expectedBase = extractBaseType(expectedCanonical);
            String rawActualType = buildRawMysqlType(col);
            String actualBase = extractBaseType(rawActualType);
            if (!expectedBase.equalsIgnoreCase(actualBase)) {
                throw new DomainException(HttpStatus.BAD_REQUEST,
                        "强约束分层 [" + layer.code() + "] 字段 " + col.colName()
                                + " 物理类型 [" + actualBase + "] 与数据元标准映射类型 [" + expectedBase + "] 不一致");
            }

            int[] effectiveArgs = parseEffectiveTypeArgs(rawActualType, col.lengthVal(), col.scaleVal());
            Integer effLen = effectiveArgs[0] >= 0 ? effectiveArgs[0] : null;
            Integer effScale = effectiveArgs[1] >= 0 ? effectiveArgs[1] : null;

            if (col.physicalType().contains("(") && !"tinyint(1)".equalsIgnoreCase(col.physicalType().trim())
                    && col.lengthVal() != null && effLen != null && !Objects.equals(effLen, col.lengthVal())) {
                throw new DomainException(HttpStatus.BAD_REQUEST,
                        "字段 " + col.colName() + " 的物理类型声明 [" + col.physicalType()
                                + "] 与长度参数 (" + col.lengthVal() + ") 冲突，请统一参数");
            }

            if ("decimal".equalsIgnoreCase(expectedBase)) {
                int deP = de.lengthVal() == null ? 10 : de.lengthVal();
                int deS = de.scaleVal() == null ? 0 : de.scaleVal();
                int colP = effLen == null ? 10 : effLen;
                int colS = effScale == null ? 0 : effScale;
                int deIntDigits = deP - deS;
                int colIntDigits = colP - colS;
                if (colP < deP || colS < deS || colIntDigits < deIntDigits) {
                    throw new DomainException(HttpStatus.BAD_REQUEST,
                            "强约束分层 [" + layer.code() + "] 字段 " + col.colName()
                                    + " DECIMAL(" + colP + "," + colS + ") 缩窄了数据元标准 DECIMAL(" + deP + "," + deS + ") 的整数或小数位容量");
                }
                if ((colP > deP || colS > deS) && (col.overrideReason() == null || col.overrideReason().isBlank())) {
                    throw new DomainException(HttpStatus.BAD_REQUEST,
                            "字段 " + col.colName() + " 放宽了数据元精度，强约束分层必须填写豁免原因");
                }
            } else if (de.lengthVal() != null && effLen != null) {
                if (effLen < de.lengthVal()) {
                    throw new DomainException(HttpStatus.BAD_REQUEST,
                            "强约束分层 [" + layer.code() + "] 禁止将字段 " + col.colName()
                                    + " 长度缩窄于数据元标准 (" + effLen + " < " + de.lengthVal() + ")");
                }
                if (effLen > de.lengthVal()
                        && (col.overrideReason() == null || col.overrideReason().isBlank())) {
                    throw new DomainException(HttpStatus.BAD_REQUEST,
                            "字段 " + col.colName() + " 放宽了数据元长度 (" + de.lengthVal() + " -> " + effLen + ")，强约束分层必须填写豁免原因");
                }
            }
        }
    }

    public List<ModelIndexInput> validateAndNormalizeIndexes(List<ModelColumnInput> columns, List<ModelIndexInput> indexes) {
        if (indexes == null || indexes.isEmpty()) {
            return List.of();
        }
        Set<String> validCols = new HashSet<>();
        for (ModelColumnInput c : columns) {
            if (c.colName() != null && !c.colName().isBlank()) {
                validCols.add(c.colName().trim().toLowerCase(Locale.ROOT));
            }
        }
        Set<String> seenNames = new HashSet<>();
        List<ModelIndexInput> normalized = new ArrayList<>(indexes.size());
        int order = 1;
        for (ModelIndexInput idx : indexes) {
            if (idx == null || idx.indexName() == null || idx.indexName().isBlank()) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "二级索引名称不能为空");
            }
            String normName = idx.indexName().trim().toLowerCase(Locale.ROOT);
            if ("primary".equals(normName)) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "二级索引名称不能使用保留字 primary");
            }
            if (!normName.matches("^[a-z_][a-z0-9_]{0,63}$")) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "无效的索引名称 [" + idx.indexName() + "]，须以字母或下划线开头且不超过 64 字符");
            }
            if (!seenNames.add(normName)) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "索引名称重复：" + normName);
            }
            if (idx.columns() == null || idx.columns().isEmpty()) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "索引 [" + normName + "] 必须至少包含一个索引列");
            }
            Set<String> seenIdxCols = new HashSet<>();
            List<ModelIndexColumnInput> normCols = new ArrayList<>(idx.columns().size());
            for (ModelIndexColumnInput ic : idx.columns()) {
                if (ic == null || ic.colName() == null || ic.colName().isBlank()) {
                    throw new DomainException(HttpStatus.BAD_REQUEST, "索引 [" + normName + "] 存在空列名");
                }
                String normCol = ic.colName().trim().toLowerCase(Locale.ROOT);
                if (!validCols.contains(normCol)) {
                    throw new DomainException(HttpStatus.BAD_REQUEST, "索引 [" + normName + "] 引用了不存在的字段：" + normCol);
                }
                if (!seenIdxCols.add(normCol)) {
                    throw new DomainException(HttpStatus.BAD_REQUEST, "索引 [" + normName + "] 中存在重复字段：" + normCol);
                }
                if (ic.prefixLength() != null && ic.prefixLength() <= 0) {
                    throw new DomainException(HttpStatus.BAD_REQUEST, "索引 [" + normName + "] 字段 " + normCol + " 的前缀长度必须为正整数");
                }
                normCols.add(new ModelIndexColumnInput(normCol, ic.prefixLength()));
            }
            normalized.add(new ModelIndexInput(order++, normName, idx.uniqueFlag(), normCols, safe(idx.comment())));
        }
        return normalized;
    }

    public int[] parseEffectiveTypeArgs(String rawMysqlType, Integer fallbackLen, Integer fallbackScale) {
        String s = rawMysqlType.trim().toLowerCase(Locale.ROOT).replace(" unsigned", "");
        int open = s.indexOf('(');
        int close = s.indexOf(')');
        if (open > 0 && close > open) {
            String inside = s.substring(open + 1, close).trim();
            String[] parts = inside.split(",");
            try {
                int p = Integer.parseInt(parts[0].trim());
                int sc = parts.length > 1 ? Integer.parseInt(parts[1].trim()) : -1;
                return new int[]{p, sc};
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        return new int[]{fallbackLen != null ? fallbackLen : -1, fallbackScale != null ? fallbackScale : -1};
    }

    public String extractBaseType(String typeStr) {
        String s = typeStr.trim().toLowerCase(Locale.ROOT).replace(" unsigned", "");
        if ("tinyint(1)".equals(s)) return "tinyint(1)";
        int paren = s.indexOf('(');
        return paren > 0 ? s.substring(0, paren) : s;
    }

    public String buildRawMysqlType(ModelColumnInput c) {
        String pt = c.physicalType().trim().toLowerCase(Locale.ROOT);
        String base = pt;
        if (!pt.contains("(")) {
            if (pt.equals("varchar") || pt.equals("varbinary")) {
                base = pt + "(" + (c.lengthVal() != null ? c.lengthVal() : 255) + ")";
            } else if (pt.equals("decimal")) {
                base = "decimal(" + (c.lengthVal() != null ? c.lengthVal() : 10) + "," + (c.scaleVal() != null ? c.scaleVal() : 0) + ")";
            } else if ((pt.equals("datetime") || pt.equals("timestamp")) && c.lengthVal() != null && c.lengthVal() > 0) {
                base = pt + "(" + c.lengthVal() + ")";
            }
        }
        return c.unsignedFlag() ? base + " unsigned" : base;
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
