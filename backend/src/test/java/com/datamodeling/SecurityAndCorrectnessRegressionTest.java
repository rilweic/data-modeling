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
import com.datamodeling.iam.service.EnvironmentService;
import com.datamodeling.iam.service.GovernanceAndUserService;
import com.datamodeling.iam.service.WorkspaceService;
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
    private WorkspaceService workspaceService;

    @Autowired
    private ModelingService modelingService;

    @Autowired
    private StandardUpgradeService upgradeService;

    @Autowired
    private EnvironmentService envService;

    @Autowired
    private GovernanceAndUserService governanceService;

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
    void compatibleDecimalUpgradePreservesOverriddenIntegerDigits() {
        RequestContext ctx = new RequestContext(1L, "reg-tester", RoleGuard.TENANT_ADMIN);
        var element = dataElementService.createDataElement(ctx, "DE_REG_AMOUNT",
                new DataElementDraftCommand(null, "金额", "amount", "DECIMAL", 10, 2, true, null, null, null, null, "v1"));
        long id = element.dataElementId();
        dataElementService.publish(ctx, id);
        var col = new ModelColumnInput(1, "amount", "金额", "decimal(12,2)", 12, 2,
                false, true, false, false, "NONE", null, false, "", "", id, 1, null, "保留十位整数");
        var table = modelingService.createModelTable(ctx, 1L, 1L, 2L, "dw_core", "dwd_decimal_override",
                "金额", "FACT", "", "", List.of(col));
        dataElementService.saveDraft(ctx, id, new DataElementDraftCommand(null, "金额", "amount", "DECIMAL",
                12, 4, true, null, null, null, null, "v2"), dataElementService.getDraft(1L, id).lockVersion());
        dataElementService.publish(ctx, id);
        upgradeService.batchUpgrade(ctx, id, List.of(table.modelTableId()));
        var upgraded = modelingService.getDraft(1L, table.modelTableId()).columns().get(0);
        assertThat(upgraded.dataElementVersion()).isEqualTo(2);
        assertThat(upgraded.lengthVal()).isEqualTo(14);
        assertThat(upgraded.scaleVal()).isEqualTo(4);
        assertThat(upgraded.physicalType()).isEqualTo("decimal(14,4)");
    }

    @Test
    void deploymentPointerServiceEnforcesAtomicOptimisticConcurrency() {
        RequestContext ctx = new RequestContext(1L, "ptr-tester", RoleGuard.TENANT_ADMIN);
        var ds = envService.createMysqlDatasource(ctx, 1L, "ptr-ds", "localhost", 13306, "root", "root");
        var mapV1 = envService.upsertDbMapping(ctx, 1L, 1L, "MYSQL", "dw_ptr_test", ds.id(), "dw_ptr_s1");
        ModelColumnInput pk = new ModelColumnInput(1, "id", "主键", "bigint", null, null, false, false, true, false,
                "NONE", null, false, "", "", null, null, null, "");
        ModelDraftView tbl = modelingService.createModelTable(ctx, 1L, 1L, 1L, "dw_ptr_test", "ods_ptr_occ", "并发指针测试", "NORMAL", "", "", List.of(pk));
        long tableId = tbl.modelTableId();
        long envId = 1L;
        int mVer1 = mapV1.mappingVersion();

        // Stale mapping version on initial INSERT must be rejected atomically!
        assertThat(deploymentPointerService.tryAdvancePointer(1L, tableId, envId, 0, mVer1 + 99, 1, "h1", 1000L)).isFalse();
        // First insert succeeds (rev 0 -> 1)
        assertThat(deploymentPointerService.tryAdvancePointer(1L, tableId, envId, 0, mVer1, 1, "h1", 1001L)).isTrue();
        // Concurrent second insert with expectedBaseRevision=0 fails cleanly!
        assertThat(deploymentPointerService.tryAdvancePointer(1L, tableId, envId, 0, mVer1, 1, "h1", 1002L)).isFalse();
        // Valid advance rev 1 -> 2 succeeds
        assertThat(deploymentPointerService.tryAdvancePointer(1L, tableId, envId, 1, mVer1, 2, "h2", 1003L)).isTrue();
        // Stale advance with rev 1 fails!
        assertThat(deploymentPointerService.tryAdvancePointer(1L, tableId, envId, 1, mVer1, 1, "h1", 1004L)).isFalse();

        // After MYSQL mapping advances to mVer2, even if another engine (POSTGRES) has mapping_version=mVer1 on the same logicalDb,
        // stale MYSQL plan pinned to mVer1 MUST NOT advance pointer!
        envService.upsertDbMapping(ctx, 1L, 1L, "POSTGRES", "dw_ptr_test", ds.id(), "pg_s1");
        var mapV2 = envService.upsertDbMapping(ctx, 1L, 1L, "MYSQL", "dw_ptr_test", ds.id(), "dw_ptr_s2");
        assertThat(deploymentPointerService.tryAdvancePointer(1L, tableId, envId, 2, mVer1, 3, "h3", 1005L)).isFalse();
        // New plan pinned to mVer2 succeeds!
        assertThat(deploymentPointerService.tryAdvancePointer(1L, tableId, envId, 2, mapV2.mappingVersion(), 3, "h3", 1006L)).isTrue();
        assertThat(deploymentPointerService.load(1L, tableId, envId).deployedVersionNo()).isEqualTo(3);
    }

    @Test
    void strictLayerBlocksEmbeddedParenthesesBypassAndUpgradeIsPerColumn() {
        RequestContext ctx = new RequestContext(1L, "sec-tester", RoleGuard.TENANT_ADMIN);

        // 1. Embedded physicalType='varchar(1)' with lengthVal=100 MUST NOT bypass STRING(100) check
        DataElementDraftView deDraft = dataElementService.createDataElement(ctx, "DE_BYPASS_TEST",
                new DataElementDraftCommand(null, "绕过测试", "bypass_str", "STRING", 100, null, true, null, null, null, null, "v1"));
        DataElementVersionSnapshot deV1 = dataElementService.publish(ctx, deDraft.dataElementId());

        ModelColumnInput bypassCol = new ModelColumnInput(1, "col_bypass", "绕过列", "varchar(1)", 100, null,
                false, true, false, false, "NONE", null, false, "", "", deV1.dataElementId(), 1, null, "");
        assertThatThrownBy(() -> modelingService.createModelTable(
                ctx, 1L, 1L, 2L, "dw_core", "dwd_bypass_fail", "绕过测试表", "FACT", "", "", List.of(bypassCol)))
                .isInstanceOf(DomainException.class);

        // 2. Same table has Col A pinned to v1 (breaking to v3: 100->50->80 is shrink from 100->80!)
        //    and Col B pinned to v2 (compatible to v3: 50->80 is widen!)
        //    Batch upgrade must ONLY upgrade Col B and NEVER touch breaking Col A!
        dataElementService.saveDraft(ctx, deDraft.dataElementId(),
                new DataElementDraftCommand(null, "绕过测试", "bypass_str", "STRING", 50, null, true, null, null, null, null, "v2"),
                deDraft.lockVersion());
        dataElementService.publish(ctx, deDraft.dataElementId()); // v2: length=50

        ModelColumnInput colA = new ModelColumnInput(1, "col_a", "列A", "varchar", 100, null,
                false, true, false, false, "NONE", null, false, "", "", deV1.dataElementId(), 1, null, "");
        ModelColumnInput colB = new ModelColumnInput(2, "col_b", "列B", "varchar", 50, null,
                false, true, false, false, "NONE", null, false, "", "", deV1.dataElementId(), 2, null, "");
        ModelDraftView tbl = modelingService.createModelTable(
                ctx, 1L, 1L, 2L, "dw_core", "dwd_per_col_upg", "按列升级测试表", "FACT", "", "", List.of(colA, colB));

        DataElementDraftView deDraft2 = dataElementService.getDraft(1L, deDraft.dataElementId());
        dataElementService.saveDraft(ctx, deDraft.dataElementId(),
                new DataElementDraftCommand(null, "绕过测试", "bypass_str", "STRING", 80, null, true, null, null, null, null, "v3"),
                deDraft2.lockVersion());
        dataElementService.publish(ctx, deDraft.dataElementId()); // v3: length=80 (v1->v3 breaking 100->80, v2->v3 widen 50->80)

        var res = upgradeService.batchUpgrade(ctx, deDraft.dataElementId(), List.of(tbl.modelTableId()));
        assertThat(res.upgradedTables()).isEqualTo(1);
        assertThat(res.skippedBreakingTables()).anyMatch(s -> s.contains("col_a"));

        ModelDraftView after = modelingService.getDraft(1L, tbl.modelTableId());
        var afterA = after.columns().stream().filter(c -> c.colName().equals("col_a")).findFirst().orElseThrow();
        var afterB = after.columns().stream().filter(c -> c.colName().equals("col_b")).findFirst().orElseThrow();
        assertThat(afterA.dataElementVersion()).isEqualTo(1); // MUST remain v1!
        assertThat(afterB.dataElementVersion()).isEqualTo(3); // Upgraded to v3!
        assertThat(afterB.lengthVal()).isEqualTo(80);

        // 3. VIEWER audit log masking & strict workspace isolation (must NOT leak tenant-level CREATE_USER logs where workspace_id IS NULL)
        governanceService.createUser(ctx, "tenant_secret_u", "租户用户", "Pwd123456!", RoleGuard.DW_DEVELOPER);
        RequestContext viewerCtx = new RequestContext(1L, "readonly-u", RoleGuard.VIEWER);
        var logs = governanceService.listAuditLogs(viewerCtx, 1L);
        assertThat(logs).noneMatch(l -> "CREATE_USER".equals(l.action()));
        assertThat(logs).allSatisfy(l -> {
            if (l.beforeJson() != null) assertThat(l.beforeJson()).isEqualTo("[只读访客已脱敏]");
            if (l.afterJson() != null) assertThat(l.afterJson()).isEqualTo("[只读访客已脱敏]");
            if (l.reason() != null) assertThat(l.reason()).isEqualTo("[只读访客已脱敏]");
        });
    }

    @Test
    void multiWorkspaceRbacEnforcesPerWorkspaceRolesAndDataIsolation() {
        RequestContext tenantAdmin = new RequestContext(1L, 1L, "admin", RoleGuard.TENANT_ADMIN);

        // 1. Create a second workspace -> automatically seeds default DEV/PROD environments & DW layers
        var ws2 = workspaceService.createWorkspace(tenantAdmin, "dw_fin_test", "财务数仓测试空间");
        assertThat(ws2.id()).isGreaterThan(1L);
        var ws2Layers = modelingService.listLayers(1L, ws2.id());
        assertThat(ws2Layers).extracting(ModelingService.LayerView::code).contains("ODS", "DWD", "DIM");
        var ws2Envs = envService.listEnvironments(1L, ws2.id());
        assertThat(ws2Envs).extracting(EnvironmentService.EnvironmentView::envCode).contains("DEV", "PROD");

        // 2. Create a user in ws1 as DW_DEVELOPER -> has access to ws1, DENIED in ws2 until explicitly granted
        governanceService.createUser(tenantAdmin, "multi_ws_dev", "跨空间开发", "Secret123!", RoleGuard.DW_DEVELOPER);
        assertThat(workspaceService.resolveEffectiveRole(1L, "multi_ws_dev", RoleGuard.DW_DEVELOPER, 1L))
                .isEqualTo(RoleGuard.DW_DEVELOPER);
        assertThatThrownBy(() -> workspaceService.resolveEffectiveRole(1L, "multi_ws_dev", RoleGuard.DW_DEVELOPER, ws2.id()))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("无权访问工作空间");

        // 3. Grant user WORKSPACE_ADMIN in ws2 -> effective role differs by workspace (DW_DEVELOPER in ws1, WORKSPACE_ADMIN in ws2)
        workspaceService.assignWorkspaceMemberRole(tenantAdmin, ws2.id(), "multi_ws_dev", RoleGuard.WORKSPACE_ADMIN);
        assertThat(workspaceService.resolveEffectiveRole(1L, "multi_ws_dev", RoleGuard.DW_DEVELOPER, ws2.id()))
                .isEqualTo(RoleGuard.WORKSPACE_ADMIN);
        assertThat(workspaceService.listAccessibleWorkspaces(1L, "multi_ws_dev", RoleGuard.DW_DEVELOPER))
                .extracting(WorkspaceService.WorkspaceView::id)
                .containsExactlyInAnyOrder(1L, ws2.id());

        // 4. Create a model table in ws2 -> visible & publishable in ws2, invisible in ws1 (strict workspace isolation)
        long ws2OdsLayerId = ws2Layers.stream().filter(l -> "ODS".equals(l.code())).findFirst().orElseThrow().id();
        RequestContext ws2AdminCtx = new RequestContext(1L, ws2.id(), "multi_ws_dev", RoleGuard.WORKSPACE_ADMIN);
        ModelColumnInput pk = new ModelColumnInput(1, "id", "主键", "bigint", null, null,
                false, false, true, true, "NONE", null, false, "", "主键", null, null, null, "");
        ModelDraftView ws2Draft = modelingService.createModelTable(
                ws2AdminCtx, ws2.id(), null, ws2OdsLayerId, "dw_fin", "ods_fin_ledger", "财务台账",
                "NORMAL", "", "", List.of(pk));
        var ws2Ver = modelingService.publishVersion(ws2AdminCtx, ws2Draft.modelTableId());
        assertThat(ws2Ver.versionNo()).isEqualTo(1);

        assertThat(modelingService.listModelTables(1L, ws2.id())).extracting(ModelingService.ModelTableSummary::id)
                .contains(ws2Draft.modelTableId());
        assertThat(modelingService.listModelTables(1L, 1L)).extracting(ModelingService.ModelTableSummary::id)
                .doesNotContain(ws2Draft.modelTableId());
        assertThatThrownBy(() -> modelingService.getDraft(1L, 1L, ws2Draft.modelTableId()))
                .isInstanceOf(DomainException.class);

        // 5. Removing user from ws2 revokes access immediately
        workspaceService.removeWorkspaceMember(tenantAdmin, ws2.id(), "multi_ws_dev");
        assertThatThrownBy(() -> workspaceService.resolveEffectiveRole(1L, "multi_ws_dev", RoleGuard.DW_DEVELOPER, ws2.id()))
                .isInstanceOf(DomainException.class);
    }
}
