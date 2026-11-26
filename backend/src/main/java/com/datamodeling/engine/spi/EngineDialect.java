package com.datamodeling.engine.spi;

import java.util.List;

public interface EngineDialect {

    enum EngineType {
        MYSQL, POSTGRES, DORIS
    }

    enum CaseSensitivityMode {
        CASE_SENSITIVE,
        CASE_INSENSITIVE
    }

    enum IntrospectState {
        EXISTS,
        TARGET_NOT_EXISTS,
        INTROSPECTION_UNKNOWN
    }

    enum DataRisk {
        NONE, LOW, BREAKING
    }

    enum RuntimeImpact {
        LOW, MEDIUM, HIGH_LOCK_OR_REBUILD
    }

    record DdlStatement(
            int seqNo,
            String ddlSql,
            DataRisk dataRisk,
            RuntimeImpact runtimeImpact,
            String explanation
    ) {}

    record DiffPlan(
            List<DdlStatement> statements,
            List<String> warnings,
            DataRisk maxDataRisk,
            RuntimeImpact maxRuntimeImpact
    ) {}

    EngineType engineType();

    String normalizeTargetKey(String physicalDatabase, String physicalSchema, String physicalTable, CaseSensitivityMode caseMode);

    String mapLogicalTypeToCanonical(String logicalType, Integer length, Integer scale);

    CanonicalTableSchema.CanonicalColumn canonicalizeRawColumn(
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
    );

    DiffPlan planDiff(String physicalDatabase, CanonicalTableSchema liveOrNull, CanonicalTableSchema target);
}
