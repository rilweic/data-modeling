package com.datamodeling.engine.mysql;

import com.datamodeling.engine.spi.CanonicalTableSchema;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalColumn;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalIndex;
import com.datamodeling.engine.spi.CanonicalTableSchema.DefaultKind;
import com.datamodeling.engine.spi.CanonicalTableSchema.IndexColumn;
import com.datamodeling.engine.spi.EngineDialect.*;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class Mysql8DialectMatrixTest {

    private final Mysql8Dialect dialect = new Mysql8Dialect();

    @Test
    void normalizesTargetKeyAccordingToCaseSensitivityMode() {
        assertThat(dialect.normalizeTargetKey("DW_Prod", null, "DWD_Order", CaseSensitivityMode.CASE_SENSITIVE))
                .isEqualTo("mysql://DW_Prod/DWD_Order");
        assertThat(dialect.normalizeTargetKey("DW_Prod", null, "DWD_Order", CaseSensitivityMode.CASE_INSENSITIVE))
                .isEqualTo("mysql://dw_prod/dwd_order");
    }

    @Test
    void canonicalizesMysql8TypesDefaultsAndInheritedCharsetsForRoundTripConsistency() {
        CanonicalColumn modelId = dialect.canonicalizeRawColumn(
                "ID", "BIGINT(20)", false, null, "auto_increment",
                null, null, "utf8mb4", "utf8mb4_0900_ai_ci", "主键", 1);
        CanonicalColumn liveId = dialect.canonicalizeRawColumn(
                "id", "bigint", false, null, "auto_increment",
                null, null, "utf8mb4", "utf8mb4_0900_ai_ci", "主键ID修改注释", 1);

        CanonicalColumn modelFlag = dialect.canonicalizeRawColumn(
                "is_valid", "BOOLEAN", false, "1", "",
                null, null, "utf8mb4", "utf8mb4_0900_ai_ci", "", 2);
        CanonicalColumn liveFlag = dialect.canonicalizeRawColumn(
                "is_valid", "tinyint(1)", false, "1", "",
                null, null, "utf8mb4", "utf8mb4_0900_ai_ci", "", 2);

        CanonicalColumn modelAmt = dialect.canonicalizeRawColumn(
                "order_amt", "DECIMAL(10,2)", false, "0", "",
                null, null, "utf8mb4", "utf8mb4_0900_ai_ci", "", 3);
        CanonicalColumn liveAmt = dialect.canonicalizeRawColumn(
                "order_amt", "decimal(10,2)", false, "0.00", "",
                null, null, "utf8mb4", "utf8mb4_0900_ai_ci", "", 3);

        CanonicalColumn modelName = dialect.canonicalizeRawColumn(
                "cust_name", "VARCHAR(64)", true, null, "",
                null, null, "utf8mb4", "utf8mb4_0900_ai_ci", "", 4);
        // Live INFORMATION_SCHEMA populates inherited charset/collation
        CanonicalColumn liveName = dialect.canonicalizeRawColumn(
                "cust_name", "varchar(64)", true, null, "",
                "utf8mb4", "utf8mb4_0900_ai_ci", "utf8mb4", "utf8mb4_0900_ai_ci", "", 4);

        CanonicalColumn modelTs = dialect.canonicalizeRawColumn(
                "created_at", "DATETIME(0)", false, "CURRENT_TIMESTAMP", "",
                null, null, "utf8mb4", "utf8mb4_0900_ai_ci", "", 5);
        CanonicalColumn liveTs = dialect.canonicalizeRawColumn(
                "created_at", "datetime", false, "current_timestamp()", "DEFAULT_GENERATED",
                null, null, "utf8mb4", "utf8mb4_0900_ai_ci", "", 5);

        CanonicalTableSchema modelSchema = new CanonicalTableSchema(
                "dwd_trd_order", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "订单表",
                List.of(modelId, modelFlag, modelAmt, modelName, modelTs),
                List.of("id"),
                List.of(new CanonicalIndex("idx_cust_name", false, List.of(new IndexColumn("cust_name", null)))),
                null, null
        );
        // Reordered columns + different table/col comments should still yield identical schema_hash
        CanonicalTableSchema liveSchema = new CanonicalTableSchema(
                "dwd_trd_order", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "线上旧注释",
                List.of(liveTs, liveName, liveAmt, liveFlag, liveId),
                List.of("id"),
                List.of(new CanonicalIndex("idx_cust_name", false, List.of(new IndexColumn("cust_name", null)))),
                500L, 65536L
        );

        assertThat(modelAmt.defaultValue()).isEqualTo("0.00");
        assertThat(liveName.charsetOverride()).isNull();
        assertThat(liveTs.defaultKind()).isEqualTo(DefaultKind.EXPRESSION);
        assertThat(liveTs.defaultValue()).isEqualTo("CURRENT_TIMESTAMP");
        assertThat(modelSchema.computeSchemaHash()).isEqualTo(liveSchema.computeSchemaHash());
    }

    @Test
    void distinguishesMysql8Varchar255ByteBoundaryDualRisk() {
        CanonicalColumn live32 = dialect.canonicalizeRawColumn(
                "note", "varchar(32)", true, null, "", "utf8mb4", "utf8mb4_0900_ai_ci",
                "utf8mb4", "utf8mb4_0900_ai_ci", "", 1);
        CanonicalColumn target100 = dialect.canonicalizeRawColumn(
                "note", "varchar(100)", true, null, "", null, null,
                "utf8mb4", "utf8mb4_0900_ai_ci", "", 1);

        CanonicalTableSchema liveTable32 = new CanonicalTableSchema(
                "t_order", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "",
                List.of(live32), List.of(), List.of(), 100L, 1024L);
        CanonicalTableSchema targetTable100 = new CanonicalTableSchema(
                "t_order", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "",
                List.of(target100), List.of(), List.of(), null, null);

        DiffPlan crossBoundary = dialect.planDiff("dw_dev", liveTable32, targetTable100);
        assertThat(crossBoundary.maxDataRisk()).isEqualTo(DataRisk.NONE);
        assertThat(crossBoundary.maxRuntimeImpact()).isEqualTo(RuntimeImpact.HIGH_LOCK_OR_REBUILD);

        // Now widen varchar(64) -> varchar(128) in utf8mb4 (both > 255 bytes => INPLACE LOW impact)
        CanonicalColumn live64 = dialect.canonicalizeRawColumn(
                "note", "varchar(64)", true, null, "", "utf8mb4", "utf8mb4_0900_ai_ci",
                "utf8mb4", "utf8mb4_0900_ai_ci", "", 1);
        CanonicalColumn target128 = dialect.canonicalizeRawColumn(
                "note", "varchar(128)", true, null, "", null, null,
                "utf8mb4", "utf8mb4_0900_ai_ci", "", 1);

        DiffPlan samePrefixClass = dialect.planDiff("dw_dev",
                new CanonicalTableSchema("t_order", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "", List.of(live64), List.of(), List.of(), 100L, 1024L),
                new CanonicalTableSchema("t_order", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "", List.of(target128), List.of(), List.of(), null, null)
        );
        assertThat(samePrefixClass.maxDataRisk()).isEqualTo(DataRisk.NONE);
        assertThat(samePrefixClass.maxRuntimeImpact()).isEqualTo(RuntimeImpact.LOW);
    }

    @Test
    void flagsNarrowingAndColumnDropAsBreakingAndEscalatesLargeTableIndex() {
        CanonicalColumn liveCol = dialect.canonicalizeRawColumn(
                "code", "varchar(100)", true, null, "", "utf8mb4", "utf8mb4_0900_ai_ci",
                "utf8mb4", "utf8mb4_0900_ai_ci", "", 1);
        CanonicalColumn liveLegacy = dialect.canonicalizeRawColumn(
                "legacy_col", "int", true, null, "", null, null,
                "utf8mb4", "utf8mb4_0900_ai_ci", "", 2);
        CanonicalColumn targetNarrow = dialect.canonicalizeRawColumn(
                "code", "varchar(50)", true, null, "", null, null,
                "utf8mb4", "utf8mb4_0900_ai_ci", "", 1);

        CanonicalTableSchema liveBig = new CanonicalTableSchema(
                "t_big", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "",
                List.of(liveCol, liveLegacy), List.of(), List.of(), 5_000_000L, 2_000_000_000L);
        CanonicalTableSchema target = new CanonicalTableSchema(
                "t_big", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "",
                List.of(targetNarrow), List.of(),
                List.of(new CanonicalIndex("idx_code", false, List.of(new IndexColumn("code", null)))),
                null, null);

        DiffPlan plan = dialect.planDiff("dw_prod", liveBig, target);
        assertThat(plan.maxDataRisk()).isEqualTo(DataRisk.BREAKING);
        assertThat(plan.maxRuntimeImpact()).isEqualTo(RuntimeImpact.HIGH_LOCK_OR_REBUILD);
        assertThat(plan.statements()).hasSize(3);
    }
}
