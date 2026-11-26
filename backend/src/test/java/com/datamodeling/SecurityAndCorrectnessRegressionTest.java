package com.datamodeling;

import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.engine.mysql.Mysql8Dialect;
import com.datamodeling.engine.spi.CanonicalTableSchema;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalColumn;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalIndex;
import com.datamodeling.engine.spi.CanonicalTableSchema.IndexColumn;
import com.datamodeling.engine.spi.EngineDialect.*;
import com.datamodeling.modeling.service.ModelingService;
import com.datamodeling.modeling.service.ModelingService.ModelColumnInput;
import com.datamodeling.modeling.service.ModelingService.ModelDraftView;
import com.datamodeling.publish.service.DeploymentPointerService;
import com.datamodeling.standards.domain.StandardModels.DataElementDraftView;
import com.datamodeling.standards.domain.StandardModels.DataElementVersionSnapshot;
import com.datamodeling.standards.service.DataElementService;
import com.datamodeling.standards.service.DataElementService.DataElementDraftCommand;
import com.datamodeling.standards.service.StandardUpgradeService;
import com.datamodeling.standards.service.StandardUpgradeService.UpgradeTier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Transactional
class SecurityAndCorrectnessRegressionTest {

    @Autowired
    private Mysql8Dialect mysql8Dialect;

    @Autowired
    private DataElementService dataElementService;

    @Autowired
    private ModelingService modelingService;

    @Autowired
    private StandardUpgradeService upgradeService;

    @Autowired
    private DeploymentPointerService deploymentPointerService;

    @Test
    void roleGuardBlocksUnauthorizedRolesAndInvalidRoleCodes() {
        RequestContext viewer = new RequestContext(1L, "v1", RoleGuard.VIEWER);
        assertThatThrownBy(() -> RoleGuard.requireAny(viewer, RoleGuard.TENANT_ADMIN))
                .isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);

        assertThatThrownBy(() -> RoleGuard.requireValidRoleCode("SUPER_HACKER"))
                .isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).getStatus())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void mysql8DialectMergesCompoundColumnRisksAndDropsIndexBeforeColumn() {
        CanonicalColumn liveCol = mysql8Dialect.canonicalizeRawColumn(
                "user_id", "bigint unsigned", false, null, "", null, null, "utf8mb4", "utf8mb4_0900_ai_ci", "", 1);
        CanonicalColumn liveDropCol = mysql8Dialect.canonicalizeRawColumn(
                "legacy_tag", "varchar(32)", true, null, "", null, null, "utf8mb4", "utf8mb4_0900_ai_ci", "", 2);

        // Relax NOT NULL -> NULL AND flip UNSIGNED -> SIGNED simultaneously
        CanonicalColumn targetCol = mysql8Dialect.canonicalizeRawColumn(
                "user_id", "bigint", true, null, "", null, null, "utf8mb4", "utf8mb4_0900_ai_ci", "", 1);

        CanonicalTableSchema live = new CanonicalTableSchema(
                "t_compound", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "",
                List.of(liveCol, liveDropCol), List.of(),
                List.of(new CanonicalIndex("idx_legacy_tag", false, List.of(new IndexColumn("legacy_tag", null)))),
                100L, 4096L);
        CanonicalTableSchema target = new CanonicalTableSchema(
                "t_compound", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "",
                List.of(targetCol), List.of(), List.of(), null, null);

        DiffPlan plan = mysql8Dialect.planDiff("dw_dev", live, target);
        // Compound change MUST report BREAKING (signedness flip not masked by NOT NULL -> NULL!)
        assertThat(plan.statements().stream().filter(s -> s.ddlSql().contains("MODIFY COLUMN")).findFirst().orElseThrow().dataRisk())
                .isEqualTo(DataRisk.BREAKING);

        // DROP INDEX MUST appear before DROP COLUMN
        int dropIdxPos = -1, dropColPos = -1;
        for (int i = 0; i < plan.statements().size(); i++) {
            String sql = plan.statements().get(i).ddlSql();
            if (sql.contains("DROP INDEX")) dropIdxPos = i;
            if (sql.contains("DROP COLUMN")) dropColPos = i;
        }
        assertThat(dropIdxPos).isGreaterThanOrEqualTo(0);
        assertThat(dropColPos).isGreaterThan(dropIdxPos);
    }

    @Test
    void strictLayerEnforcesTypeAndDecimalIntDigitsAndUpgradeNeverShrinksWidenedOverride() {
        RequestContext ctx = new RequestContext(1L, "reg-tester", RoleGuard.TENANT_ADMIN);

        // 1. DECIMAL(10,2) -> DECIMAL(10,4) shrinks integer digits from 8 to 6 => BREAKING_MANUAL_ONLY
        DataElementVersionSnapshot d1 = new DataElementVersionSnapshot(1L, 1L, 1, "DE_D", "金额", "amt", null, "DECIMAL", 10, 2, false, null, null, null, null, "", "admin", null);
        DataElementVersionSnapshot d2 = new DataElementVersionSnapshot(2L, 1L, 2, "DE_D", "金额", "amt", null, "DECIMAL", 10, 4, false, null, null, null, null, "", "admin", null);
        assertThat(upgradeService.classifyUpgradeTier(d1, d2)).isEqualTo(UpgradeTier.BREAKING_MANUAL_ONLY);

        // 2. Publish STRING(100) Data Element v1
        DataElementDraftView deDraft = dataElementService.createDataElement(ctx, "DE_REG_STR",
                new DataElementDraftCommand(null, "测试字符串", "reg_str", "STRING", 100, null, true, null, null, null, null, "v1"));
        DataElementVersionSnapshot deV1 = dataElementService.publish(ctx, deDraft.dataElementId());

        // 3. STRICT layer (id=2 DWD) rejects binding STRING DataElement to INT column
        ModelColumnInput badTypeCol = new ModelColumnInput(1, "reg_str", "测试", "int", null, null,
                false, true, false, false, "NONE", null, false, "", "", deV1.dataElementId(), 1, null, "");
        assertThatThrownBy(() -> modelingService.createModelTable(ctx, 1L, 1L, 2L, "dw_core", "dwd_bad_type", "错类型", "FACT", "", "", List.of(badTypeCol)))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("不一致");

        // 4. Create valid model table with widened override 100 -> 200 (with reason)
        ModelColumnInput widenedCol = new ModelColumnInput(1, "reg_str", "测试", "varchar", 200, null,
                false, true, false, false, "NONE", null, false, "", "", deV1.dataElementId(), 1, null, "兼容超长历史数据");
        ModelDraftView tbl = modelingService.createModelTable(ctx, 1L, 1L, 2L, "dw_core", "dwd_widen_safe", "安全放宽表", "FACT", "", "", List.of(widenedCol));

        // 5. Upgrade Data Element v1(100) -> v2(150) and run batchUpgrade -> column length MUST stay 200, NEVER shrink to 150!
        dataElementService.saveDraft(ctx, deDraft.dataElementId(),
                new DataElementDraftCommand(null, "测试字符串", "reg_str", "STRING", 150, null, true, null, null, null, null, "v2"),
                deDraft.lockVersion());
        dataElementService.publish(ctx, deDraft.dataElementId());

        upgradeService.batchUpgrade(ctx, deDraft.dataElementId(), List.of(tbl.modelTableId()));
        ModelDraftView afterUpgrade = modelingService.getDraft(1L, tbl.modelTableId());
        assertThat(afterUpgrade.columns().get(0).dataElementVersion()).isEqualTo(2);
        assertThat(afterUpgrade.columns().get(0).lengthVal()).isEqualTo(200);
    }

    @Test
    void deploymentPointerServiceEnforcesAtomicOptimisticConcurrency() {
        long fakeTableId = 999991L;
        long envId = 1L;
        // First insert succeeds (rev 0 -> 1)
        assertThat(deploymentPointerService.tryAdvancePointer(1L, fakeTableId, envId, 0, 1, 1, "h1", 1001L)).isTrue();
        // Concurrent second insert with expectedBaseRevision=0 fails cleanly!
        assertThat(deploymentPointerService.tryAdvancePointer(1L, fakeTableId, envId, 0, 1, 1, "h1", 1002L)).isFalse();
        // Valid advance rev 1 -> 2 succeeds
        assertThat(deploymentPointerService.tryAdvancePointer(1L, fakeTableId, envId, 1, 1, 2, "h2", 1003L)).isTrue();
        // Stale advance with rev 1 fails!
        assertThat(deploymentPointerService.tryAdvancePointer(1L, fakeTableId, envId, 1, 1, 1, "h1", 1004L)).isFalse();
        assertThat(deploymentPointerService.load(1L, fakeTableId, envId).deployedVersionNo()).isEqualTo(2);
    }
}
