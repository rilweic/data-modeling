package com.datamodeling.engine;

import com.datamodeling.engine.doris.DorisDialect;
import com.datamodeling.engine.postgres.PostgresDialect;
import com.datamodeling.engine.spi.CanonicalTableSchema;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalColumn;
import com.datamodeling.engine.spi.CanonicalTableSchema.DefaultKind;
import com.datamodeling.engine.spi.EngineDialect.*;
import com.datamodeling.standards.domain.StandardModels.DataElementVersionSnapshot;
import com.datamodeling.standards.service.StandardUpgradeService;
import com.datamodeling.standards.service.StandardUpgradeService.UpgradeTier;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MultiEngineAndUpgradeTest {

    @Test
    void codeSetVersionChangeRequiresManualReview() {
        StandardUpgradeService svc = new StandardUpgradeService(null, null, null, null);
        DataElementVersionSnapshot oldVersion = new DataElementVersionSnapshot(1L, 1L, 1, "DE_1", "状态", "status", null, "STRING", 64, null, true, null, 1L, 1, null, "", "admin", null);
        DataElementVersionSnapshot newVersion = new DataElementVersionSnapshot(2L, 1L, 2, "DE_1", "状态", "status", null, "STRING", 64, null, true, null, 1L, 2, null, "", "admin", null);
        assertThat(svc.classifyUpgradeTier(oldVersion, newVersion)).isEqualTo(UpgradeTier.BREAKING_MANUAL_ONLY);
    }

    private final PostgresDialect pg = new PostgresDialect();
    private final DorisDialect doris = new DorisDialect();

    @Test
    void postgresDialectNormalizesSchemaTargetAndGeneratesCreateTable() {
        assertThat(pg.normalizeTargetKey("dw", "Analytics", "dwd_order", CaseSensitivityMode.CASE_INSENSITIVE))
                .isEqualTo("postgres://dw/analytics/dwd_order");
        assertThat(pg.mapLogicalTypeToCanonical("JSON", null, null)).isEqualTo("jsonb");

        CanonicalTableSchema target = new CanonicalTableSchema(
                "dwd_order", "postgres", "UTF8", "en_US.UTF-8", "订单表",
                List.of(new CanonicalColumn("id", "bigint", false, false, DefaultKind.NONE, null, false, false, null, null, "", 1)),
                List.of("id"), List.of(), null, null);
        DiffPlan plan = pg.planDiff("analytics", null, target);
        assertThat(plan.statements()).hasSize(2);
        assertThat(plan.statements().get(0).ddlSql()).contains("CREATE TABLE \"analytics\".\"dwd_order\"");
        assertThat(plan.statements().get(1).ddlSql()).contains("COMMENT ON TABLE");
    }

    @Test
    void dorisDialectGeneratesUniqueKeyAndFlagsKeyChangeAsBreakingRebuild() {
        assertThat(doris.normalizeTargetKey("DW_Doris", null, "DWD_Order", CaseSensitivityMode.CASE_INSENSITIVE))
                .isEqualTo("doris://dw_doris/dwd_order");
        assertThat(doris.mapLogicalTypeToCanonical("DATETIME", 3, null)).isEqualTo("DATETIMEV2(3)");

        CanonicalColumn id = new CanonicalColumn("id", "BIGINT", false, false, DefaultKind.NONE, null, false, false, null, null, "ID", 1);
        CanonicalColumn amt = new CanonicalColumn("amt", "DECIMAL(18,2)", false, true, DefaultKind.NONE, null, false, false, null, null, "金额", 2);

        CanonicalTableSchema v1 = new CanonicalTableSchema("dwd_order", "doris", "utf8mb4", "", "订单", List.of(id, amt), List.of("id"), List.of(), null, null);
        DiffPlan create = doris.planDiff("dw_doris", null, v1);
        assertThat(create.statements().get(0).ddlSql()).contains("UNIQUE KEY(`id`)").contains("DISTRIBUTED BY HASH(`id`)");

        CanonicalTableSchema v2 = new CanonicalTableSchema("dwd_order", "doris", "utf8mb4", "", "订单", List.of(id, amt), List.of("id", "amt"), List.of(), null, null);
        DiffPlan keyChange = doris.planDiff("dw_doris", v1, v2);
        assertThat(keyChange.maxDataRisk()).isEqualTo(DataRisk.BREAKING);
        assertThat(keyChange.maxRuntimeImpact()).isEqualTo(RuntimeImpact.HIGH_LOCK_OR_REBUILD);
    }

    @Test
    void standardUpgradeServiceClassifiesLosslessCompatibleAndBreakingTiers() {
        StandardUpgradeService svc = new StandardUpgradeService(null, null, null, null);
        DataElementVersionSnapshot v1 = new DataElementVersionSnapshot(1L, 1L, 1, "DE_1", "名称", "name", null, "STRING", 64, null, true, null, null, null, 1L, "", "admin", null);
        DataElementVersionSnapshot v2Lossless = new DataElementVersionSnapshot(2L, 1L, 2, "DE_1", "新名称", "name", null, "STRING", 64, null, true, null, null, null, 3L, "", "admin", null);
        DataElementVersionSnapshot v3Widen = new DataElementVersionSnapshot(3L, 1L, 3, "DE_1", "新名称", "name", null, "STRING", 128, null, true, null, null, null, 3L, "", "admin", null);
        DataElementVersionSnapshot v4Narrow = new DataElementVersionSnapshot(4L, 1L, 4, "DE_1", "新名称", "name", null, "STRING", 32, null, true, null, null, null, 3L, "", "admin", null);
        DataElementVersionSnapshot v5TypeChange = new DataElementVersionSnapshot(5L, 1L, 5, "DE_1", "新名称", "name", null, "BIGINT", null, null, true, null, null, null, 3L, "", "admin", null);

        assertThat(svc.classifyUpgradeTier(v1, v2Lossless)).isEqualTo(UpgradeTier.METADATA_LOSSLESS);
        assertThat(svc.classifyUpgradeTier(v1, v3Widen)).isEqualTo(UpgradeTier.COMPATIBLE_WIDEN);
        assertThat(svc.classifyUpgradeTier(v1, v4Narrow)).isEqualTo(UpgradeTier.BREAKING_MANUAL_ONLY);
        assertThat(svc.classifyUpgradeTier(v1, v5TypeChange)).isEqualTo(UpgradeTier.BREAKING_MANUAL_ONLY);
    }
}
