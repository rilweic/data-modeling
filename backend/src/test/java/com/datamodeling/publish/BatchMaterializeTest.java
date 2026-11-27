package com.datamodeling.publish;

import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector;
import com.datamodeling.engine.spi.EngineDialect.IntrospectState;
import com.datamodeling.publish.domain.PublishStateMachine.PublishStatus;
import org.springframework.boot.test.mock.mockito.SpyBean;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.iam.service.EnvironmentService;
import com.datamodeling.iam.service.EnvironmentService.EnvironmentView;
import com.datamodeling.iam.service.GovernanceAndUserService;
import com.datamodeling.modeling.service.ModelingService;
import com.datamodeling.modeling.service.ModelingService.ModelColumnInput;
import com.datamodeling.modeling.service.ModelingService.ModelDraftView;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.datamodeling.publish.mapper.PubPublishPlanMapper;
import com.datamodeling.publish.model.entity.PubPublishPlanEntity;
import com.datamodeling.publish.service.AutoExecuteService;
import com.datamodeling.publish.service.PublishAndAuditService;
import com.datamodeling.publish.service.PublishAndAuditService.BatchCreatePlanResult;
import com.datamodeling.publish.service.PublishAndAuditService.BatchPlanItemInput;
import com.datamodeling.publish.service.PublishAndAuditService.MaterializePreviewResult;
import com.datamodeling.publish.service.PublishAndAuditService.PublishBatchView;
import com.datamodeling.standards.domain.StandardModels.CodeSetItemInput;
import com.datamodeling.standards.service.CodeSetService;
import com.datamodeling.standards.service.DataElementService;
import com.datamodeling.standards.service.DataElementService.DataElementDraftCommand;
import com.datamodeling.standards.service.StandardUpgradeService;
import com.datamodeling.standards.service.StandardUpgradeService.UpgradeTier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Transactional
class BatchMaterializeTest {

    @Autowired
    private ModelingService modelingService;

    @Autowired
    private PublishAndAuditService publishService;

    @Autowired
    private EnvironmentService envService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private CodeSetService codeSetService;

    @Autowired
    private DataElementService dataElementService;

    @Autowired
    private StandardUpgradeService standardUpgradeService;

    @Autowired
    private GovernanceAndUserService governanceService;

    @Value("${spring.datasource.url}") private String datasourceUrl;
    @Value("${spring.datasource.username}") private String datasourceUser;
    @Value("${spring.datasource.password}") private String datasourcePassword;

    @Autowired private PubPublishPlanMapper planMapper;
    @Autowired private AutoExecuteService autoExecuteService;
    @SpyBean private AuditAndOutboxWriter auditWriter;
    @SpyBean private Mysql8JdbcIntrospector introspector;

    @BeforeEach
    void configureTestTarget() {
        // Tests must not depend on a developer's pre-existing environment mappings.
        java.net.URI uri = java.net.URI.create(datasourceUrl.substring("jdbc:".length()));
        String schema = uri.getPath().substring(1);
        RequestContext ctx = new RequestContext(1L, "fixture", RoleGuard.TENANT_ADMIN);
        var ds = envService.createMysqlDatasource(ctx, 1L, "test-target", uri.getHost(),
                uri.getPort() < 0 ? 3306 : uri.getPort(), datasourceUser, datasourcePassword);
        envService.upsertDbMapping(ctx, 1L, 1L, "MYSQL", "dw_core", ds.id(), schema);
    }

    @Test
    void expiredExecutingLeaseRequiresManualRecoveryAndBatchCountsReflectRealStates() {
        var ctx = new RequestContext(1L, "lease-test", RoleGuard.WORKSPACE_ADMIN);
        long tableId = createPublishedTable(ctx, "ods_expired_lease");
        var plan = publishService.createPublishPlan(ctx, 1L, tableId, 1, 1L);
        planMapper.update(null, Wrappers.<PubPublishPlanEntity>lambdaUpdate()
                .eq(PubPublishPlanEntity::getId, plan.id()).set(PubPublishPlanEntity::getStatus, "PENDING_APPROVAL"));
        var pending = publishService.getBatch(1L, -plan.id());
        assertThat(pending.overallStatus()).isEqualTo("PENDING_APPROVAL");
        assertThat(pending.pendingVerifyCount()).isZero();
        assertThat(pending.approvalCount()).isOne();
        planMapper.update(null, Wrappers.<PubPublishPlanEntity>lambdaUpdate()
                .eq(PubPublishPlanEntity::getId, plan.id()).set(PubPublishPlanEntity::getStatus, "EXECUTING"));
        jdbcTemplate.update("UPDATE pub_publish_statement SET status='RUNNING' WHERE publish_plan_id=?", plan.id());
        jdbcTemplate.update("""
                INSERT INTO pub_target_lock(tenant_id,physical_instance_id,canonical_target_key,publish_plan_id,
                    lock_owner_id,lock_state,lease_expire_at)
                SELECT tenant_id,physical_instance_id,canonical_target_key,id,'old-worker','ACTIVE',NOW()-INTERVAL 1 MINUTE
                FROM pub_publish_plan WHERE id=?
                """, plan.id());
        assertThat(publishService.getBatch(1L, -plan.id()).overallStatus()).isEqualTo("EXECUTING");
        autoExecuteService.quarantineExpiredTargets();
        assertThat(publishService.getPublishPlan(1L, plan.id()).status()).isEqualTo("EXECUTION_UNKNOWN");
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM pub_publish_statement WHERE publish_plan_id=?",
                String.class, plan.id())).isEqualTo("UNKNOWN");
        assertThat(jdbcTemplate.queryForObject("SELECT lock_state FROM pub_target_lock WHERE publish_plan_id=?",
                String.class, plan.id())).isEqualTo("QUARANTINED");
    }

    @Test
    void failedSuccessAuditRollsBackPointerAndQuarantinesPlan() {
        var ctx = new RequestContext(1L, "audit-test", RoleGuard.WORKSPACE_ADMIN);
        long tableId = createPublishedTable(ctx, "ods_finalize_tx");
        var plan = publishService.createPublishPlan(ctx, 1L, tableId, 1, 1L);
        var before = new Mysql8JdbcIntrospector.IntrospectResult(IntrospectState.TARGET_NOT_EXISTS, null, null, null);
        var after = new Mysql8JdbcIntrospector.IntrospectResult(IntrospectState.EXISTS, null,
                modelingService.getVersion(1L, tableId, 1).canonicalSchemaHash(), null);
        doReturn(before, after).when(introspector).introspectTable(anyString(), anyInt(), anyString(), anyString(),
                anyString(), eq("ods_finalize_tx"), any());
        doReturn(new Mysql8JdbcIntrospector.StatementExecResult(true, false, 1L, null)).when(introspector)
                .executeDdlStatement(anyString(), anyInt(), anyString(), anyString(), anyString(), anyString());
        doThrow(new IllegalStateException("模拟成功审计失败")).when(auditWriter).recordAudit(
                eq(1L), eq(1L), anyString(), eq("AUTO_EXECUTE_PLAN"), eq("PUBLISH_PLAN"), anyString(),
                any(), any(), isNull());
        assertThatThrownBy(() -> autoExecuteService.executePlan(ctx, plan.id(), true)).hasMessageContaining("模拟成功审计失败");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM pub_env_deployment WHERE model_table_id=?",
                Integer.class, tableId)).isZero();
        assertThat(publishService.getPublishPlan(1L, plan.id()).status()).isEqualTo("EXECUTION_UNKNOWN");
        assertThat(jdbcTemplate.queryForObject("SELECT lock_state FROM pub_target_lock WHERE publish_plan_id=?",
                String.class, plan.id())).isEqualTo("QUARANTINED");
    }

    @Test
    void failedItemRollsBackAfterStatementInsertWhileSiblingRemainsExportable() {
        RequestContext ctx = new RequestContext(1L, "batch-tester", RoleGuard.WORKSPACE_ADMIN);
        long first = createPublishedTable(ctx, "ods_batch_ok");
        long second = createPublishedTable(ctx, "ods_batch_fail");
        doThrow(new IllegalStateException("模拟写单失败")).when(auditWriter).recordAudit(
                eq(1L), eq(1L), anyString(), eq("CREATE_PUBLISH_PLAN"), eq("PUBLISH_PLAN"),
                anyString(), isNull(), contains("ods_batch_fail"), isNull());
        var items = List.of(new BatchPlanItemInput(first, 1), new BatchPlanItemInput(second, 1));
        var result = publishService.createBatchAndPlans(ctx, 1L, 1L, items, "EXPORT_MANUAL", null, true);
        assertThat(result.errors()).singleElement().asString().contains("模拟写单失败");
        assertThat(publishService.getBatch(1L, result.batchId()).plans()).singleElement()
                .satisfies(plan -> assertThat(plan.modelTableId()).isEqualTo(first));
        assertThat(result.createdPlans().get(0).statements()).singleElement()
                .satisfies(stmt -> assertThat(stmt.ddlSql()).contains("CREATE TABLE"));

        var standalone = publishService.createPublishPlansBatch(ctx, 1L, 1L, items, false);
        assertThat(standalone.createdCount()).isEqualTo(1);
        assertThat(standalone.failedCount()).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM pub_publish_plan WHERE model_table_id=?",
                Integer.class, second)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM mdl_table_target_lock WHERE model_table_id=?",
                Integer.class, second)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM pub_publish_statement WHERE ddl_sql LIKE '%ods_batch_fail%'",
                Integer.class)).isZero();
    }

    @Test
    void manualVerificationReadsOriginalPhysicalSchemaAfterRemap() {
        RequestContext ctx = new RequestContext(1L, "verifier", RoleGuard.WORKSPACE_ADMIN);
        long tableId = createPublishedTable(ctx, "ods_verify_remap");
        var plan = publishService.createPublishPlan(ctx, 1L, tableId, 1, 1L);
        publishService.exportPlan(ctx, plan.id());
        var mapping = envService.listDbMappings(1L, 1L).stream()
                .filter(m -> m.environmentId() == 1L && m.logicalDbName().equals("dw_core")).findFirst().orElseThrow();
        envService.upsertDbMapping(ctx, 1L, 1L, "MYSQL", "dw_core", mapping.datasourceId(), "new_schema");
        var live = new Mysql8JdbcIntrospector.IntrospectResult(IntrospectState.EXISTS, null,
                modelingService.getVersion(1L, tableId, 1).canonicalSchemaHash(), null);
        doReturn(live).when(introspector).introspectTable(anyString(), anyInt(), anyString(), anyString(),
                eq(mapping.physicalSchema()), eq("ods_verify_remap"), any());
        var outcome = publishService.verifyManualExecution(ctx, plan.id());
        assertThat(outcome.newStatus()).isEqualTo(PublishStatus.VERIFIED_STALE);
        assertThat(outcome.deploymentPointerAdvanced()).isFalse();
    }

    private long createPublishedTable(RequestContext ctx, String name) {
        var pk = new ModelColumnInput(1, "id", "主键", "bigint", null, null, false, false, true,
                false, "NONE", null, false, "", "主键", null, null, null, "");
        var draft = modelingService.createModelTable(ctx, 1L, null, 1L, "dw_core", name, "测试表",
                "NORMAL", "", "", List.of(pk));
        modelingService.publishVersion(ctx, draft.modelTableId());
        return draft.modelTableId();
    }

    @Test
    void batchCreatePlansHandlesUnpublishedAndValidTablesCleanly() {
        RequestContext ctx = new RequestContext(1L, "batch-tester", RoleGuard.DW_DEVELOPER);

        ModelColumnInput pk = new ModelColumnInput(
                1, "id", "主键", "bigint", null, null, false, false, true, false,
                "NONE", null, false, "", "主键", null, null, null, "");

        ModelDraftView unpublished = modelingService.createModelTable(
                ctx, 1L, null, 1L, "dw_core", "ods_batch_unpub", "未定版表", "NORMAL", "", "", List.of(pk));

        ModelDraftView published = modelingService.createModelTable(
                ctx, 1L, null, 1L, "dw_core", "ods_batch_pub_test", "批量物化测试表", "NORMAL", "", "", List.of(pk));
        modelingService.publishVersion(ctx, published.modelTableId());

        BatchCreatePlanResult res = publishService.createPublishPlansBatch(
                ctx, 1L, 1L,
                List.of(
                        new BatchPlanItemInput(unpublished.modelTableId(), null),
                        new BatchPlanItemInput(published.modelTableId(), 1)
                ),
                true
        );

        assertThat(res.totalRequested()).isEqualTo(2);
        assertThat(res.createdCount()).isEqualTo(1);
        assertThat(res.failedCount()).isEqualTo(1);
        assertThat(res.createdPlans().get(0).tableName()).isEqualTo("ods_batch_pub_test");
        assertThat(res.errors().get(0)).contains("尚未定版");

        var exported = publishService.exportPlansBatch(ctx, List.of(res.createdPlans().get(0).id()));
        assertThat(exported).hasSize(1);
        assertThat(exported.get(0).status()).isEqualTo("EXPORTED");
    }

    @Test
    void dryRunPreviewCreatesNoDbRecordsAndBatchLifecycleWorks() {
        RequestContext adminCtx = new RequestContext(1L, "admin-tester", RoleGuard.WORKSPACE_ADMIN);

        // 1. Create & update custom logical environment with control_mode
        EnvironmentView uat = envService.createEnvironment(
                adminCtx, 1L, "UAT", "预发环境", 15,
                EnvironmentService.MODE_CONTROLLED_EXPORT_ONLY, "预发受控库");
        assertThat(uat.controlMode()).isEqualTo(EnvironmentService.MODE_CONTROLLED_EXPORT_ONLY);
        assertThat(uat.highRiskPolicy()).isEqualTo("BLOCK_EXPORT_ONLY");

        EnvironmentView uatUpdated = envService.updateEnvironment(
                adminCtx, 1L, uat.id(), "准生产环境", 15,
                EnvironmentService.MODE_CONTROLLED_ALLOW_SAFE_DIRECT, "允许安全变更直连");
        assertThat(uatUpdated.envName()).isEqualTo("准生产环境");
        assertThat(uatUpdated.controlMode()).isEqualTo(EnvironmentService.MODE_CONTROLLED_ALLOW_SAFE_DIRECT);

        // 2. Dry-run preview must NOT write any pub_batch or pub_publish_plan rows
        ModelColumnInput pk = new ModelColumnInput(
                1, "id", "主键", "bigint", null, null, false, false, true, false,
                "NONE", null, false, "", "主键", null, null, null, "");
        ModelDraftView t1 = modelingService.createModelTable(
                adminCtx, 1L, null, 1L, "dw_core", "ods_preview_only_t1", "只读预览测试表", "NORMAL", "", "", List.of(pk));
        modelingService.publishVersion(adminCtx, t1.modelTableId());

        Integer planCntBefore = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM pub_publish_plan", Integer.class);
        Integer batchCntBefore = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM pub_batch", Integer.class);

        MaterializePreviewResult preview = publishService.previewMaterialize(
                adminCtx, 1L, 1L, List.of(new BatchPlanItemInput(t1.modelTableId(), 1)));
        assertThat(preview.hasChangeCount()).isEqualTo(1);
        assertThat(preview.items().get(0).status()).isEqualTo("HAS_CHANGES");
        assertThat(preview.items().get(0).statements()).isNotEmpty();

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM pub_publish_plan", Integer.class))
                .isEqualTo(planCntBefore);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM pub_batch", Integer.class))
                .isEqualTo(batchCntBefore);

        // 3. Create batch in EXPORT_MANUAL mode -> lands directly in PENDING_VERIFY
        var batchOut = publishService.createBatchAndPlans(
                adminCtx, 1L, 1L,
                List.of(new BatchPlanItemInput(t1.modelTableId(), 1)),
                "EXPORT_MANUAL", "订单域第一批上线", true);
        assertThat(batchOut.batchId()).isNotNull();
        PublishBatchView bv = publishService.getBatch(1L, batchOut.batchId());
        assertThat(bv.batchNo()).startsWith("MAT-");
        assertThat(bv.overallStatus()).isEqualTo("PENDING_VERIFY");
        assertThat(bv.pendingVerifyCount()).isEqualTo(1);
        assertThat(bv.remark()).isEqualTo("订单域第一批上线");
    }

    @Test
    void publishVersionBlocksDuplicateWhenDraftUnchanged() {
        RequestContext ctx = new RequestContext(1L, "modeler", RoleGuard.DW_DEVELOPER);
        ModelColumnInput pk = new ModelColumnInput(
                1, "id", "主键", "bigint", null, null, false, false, true, false,
                "NONE", null, false, "", "主键", null, null, null, "");
        ModelDraftView draft = modelingService.createModelTable(
                ctx, 1L, null, 1L, "dw_core", "ods_nodup_pub_test", "防重复定版测试", "NORMAL", "", "", List.of(pk));
        assertThat(modelingService.hasUnpublishedChanges(1L, draft.modelTableId())).isTrue();

        var v1 = modelingService.publishVersion(ctx, draft.modelTableId());
        assertThat(v1.versionNo()).isEqualTo(1);
        assertThat(modelingService.hasUnpublishedChanges(1L, draft.modelTableId())).isFalse();

        // Trying to publish again with zero changes must fail with 409 CONFLICT
        assertThatThrownBy(() -> modelingService.publishVersion(ctx, draft.modelTableId()))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("无需重复定版");

        // After a real edit, hasUnpublishedChanges becomes true and v2 succeeds
        ModelDraftView cur = modelingService.getDraft(1L, draft.modelTableId());
        ModelColumnInput extra = new ModelColumnInput(
                2, "memo", "备注", "varchar", 128, null, false, true, false, false,
                "NONE", null, false, "", "备注", null, null, null, "");
        modelingService.saveDraft(ctx, draft.modelTableId(), cur.subjectAreaId(), cur.layerId(),
                cur.tableName(), cur.cnName(), cur.tableType(), cur.bizDescription(), cur.dbComment(),
                cur.lockVersion(), List.of(pk, extra));
        assertThat(modelingService.hasUnpublishedChanges(1L, draft.modelTableId())).isTrue();

        var v2 = modelingService.publishVersion(ctx, draft.modelTableId());
        assertThat(v2.versionNo()).isEqualTo(2);
        assertThat(modelingService.hasUnpublishedChanges(1L, draft.modelTableId())).isFalse();
    }

    @Test
    void codeSetAdditiveEnumIsCompatibleWhileRemovalIsBreakingAndDevCannotVerifyControlledEnv() {
        RequestContext adminCtx = new RequestContext(1L, "admin", RoleGuard.TENANT_ADMIN);
        RequestContext devCtx = new RequestContext(1L, "dev", RoleGuard.DW_DEVELOPER);

        // 1. CodeSet v1 -> v2 (add enum) => COMPATIBLE_WIDEN; v2 -> v3 (remove enum) => BREAKING_MANUAL_ONLY
        var csDraft = codeSetService.createCodeSet(adminCtx, "CS_UPG_TEST", "状态码测试",
                List.of(new CodeSetItemInput("INIT", "初始化", 1), new CodeSetItemInput("PAID", "已支付", 2)), "v1");
        var csV1 = codeSetService.publish(adminCtx, csDraft.codeSetId());

        var deDraft = dataElementService.createDataElement(adminCtx, "DE_CS_UPG_TEST",
                new DataElementDraftCommand(null, "订单状态测试", "order_status_t", "STRING", 32, null,
                        false, null, csDraft.codeSetId(), csV1.versionNo(), null, "v1"));
        var deV1 = dataElementService.publish(adminCtx, deDraft.dataElementId());

        // Add enum -> v2
        var csCur1 = codeSetService.getDraft(1L, csDraft.codeSetId());
        codeSetService.saveDraft(adminCtx, csDraft.codeSetId(), "状态码测试",
                List.of(new CodeSetItemInput("INIT", "初始化", 1), new CodeSetItemInput("PAID", "已支付", 2),
                        new CodeSetItemInput("REFUND", "已退款", 3)), "add REFUND", csCur1.lockVersion());
        var csV2 = codeSetService.publish(adminCtx, csDraft.codeSetId());

        var deCur1 = dataElementService.getDraft(1L, deDraft.dataElementId());
        dataElementService.saveDraft(adminCtx, deDraft.dataElementId(),
                new DataElementDraftCommand(null, "订单状态测试", "order_status_t", "STRING", 32, null,
                        false, null, csDraft.codeSetId(), csV2.versionNo(), null, "v2"), deCur1.lockVersion());
        var deV2 = dataElementService.publish(adminCtx, deDraft.dataElementId());

        assertThat(standardUpgradeService.classifyUpgradeTier(1L, deV1, deV2))
                .isEqualTo(UpgradeTier.COMPATIBLE_WIDEN);

        // Remove enum PAID -> v3
        var csCur2 = codeSetService.getDraft(1L, csDraft.codeSetId());
        codeSetService.saveDraft(adminCtx, csDraft.codeSetId(), "状态码测试",
                List.of(new CodeSetItemInput("INIT", "初始化", 1), new CodeSetItemInput("REFUND", "已退款", 2)),
                "drop PAID", csCur2.lockVersion());
        var csV3 = codeSetService.publish(adminCtx, csDraft.codeSetId());

        var deCur2 = dataElementService.getDraft(1L, deDraft.dataElementId());
        dataElementService.saveDraft(adminCtx, deDraft.dataElementId(),
                new DataElementDraftCommand(null, "订单状态测试", "order_status_t", "STRING", 32, null,
                        false, null, csDraft.codeSetId(), csV3.versionNo(), null, "v3"), deCur2.lockVersion());
        var deV3 = dataElementService.publish(adminCtx, deDraft.dataElementId());

        assertThat(standardUpgradeService.classifyUpgradeTier(1L, deV2, deV3))
                .isEqualTo(UpgradeTier.BREAKING_MANUAL_ONLY);

        // 2. DW_DEVELOPER must NOT be allowed to verify a controlled environment plan
        EnvironmentView controlled = envService.createEnvironment(adminCtx, 1L, "PROD_VERIFY_T", "受控核验测试", 99,
                EnvironmentService.MODE_CONTROLLED_EXPORT_ONLY, "test");
        var ds = envService.listDatasources(1L, 1L).get(0);
        String schema = java.net.URI.create(datasourceUrl.substring("jdbc:".length())).getPath().substring(1);
        envService.upsertDbMapping(adminCtx, 1L, controlled.id(), "MYSQL", "dw_core", ds.id(), schema);

        ModelColumnInput pk = new ModelColumnInput(
                1, "id", "主键", "bigint", null, null, false, false, true, false,
                "NONE", null, false, "", "主键", null, null, null, "");
        ModelDraftView t = modelingService.createModelTable(
                adminCtx, 1L, null, 1L, "dw_core", "ods_ctrl_verify_t", "受控核验测试表", "NORMAL", "", "", List.of(pk));
        modelingService.publishVersion(adminCtx, t.modelTableId());
        var batchOut = publishService.createBatchAndPlans(
                devCtx, 1L, controlled.id(), List.of(new BatchPlanItemInput(t.modelTableId(), 1)),
                "EXPORT_MANUAL", "test", true);
        long planId = batchOut.createdPlans().get(0).id();

        assertThatThrownBy(() -> publishService.verifyManualExecution(devCtx, planId))
                .isInstanceOf(DomainException.class);

        // 3. Approval gate blocks export until approved, and unlocks after approval
        var readyPlan = publishService.createPublishPlan(devCtx, 1L, t.modelTableId(), 1, 1L);
        var approval = governanceService.createApproval(devCtx, 1L, "PUBLISH_PLAN",
                String.valueOf(readyPlan.id()), "测试物化审批");
        assertThat(publishService.getPublishPlan(1L, readyPlan.id()).status()).isEqualTo("PENDING_APPROVAL");
        assertThatThrownBy(() -> publishService.exportPlan(devCtx, readyPlan.id()))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("审批");

        governanceService.decideApproval(adminCtx, approval.id(), true, "同意发布");
        assertThat(publishService.getPublishPlan(1L, readyPlan.id()).status()).isEqualTo("READY");
        assertThat(publishService.exportPlan(devCtx, readyPlan.id()).status()).isEqualTo("EXPORTED");
    }

    @Test
    void workspaceApprovalPolicyAndApprovalRbacAndBindingValidationAreEnforced() {
        RequestContext adminCtx = new RequestContext(1L, "admin", RoleGuard.TENANT_ADMIN);
        RequestContext wsAdminCtx = new RequestContext(1L, "ws-admin", RoleGuard.WORKSPACE_ADMIN);
        RequestContext stdAdminCtx = new RequestContext(1L, "std-admin", RoleGuard.STANDARD_ADMIN);
        RequestContext devCtx = new RequestContext(1L, "dev", RoleGuard.DW_DEVELOPER);

        // Enable workspace policy requiring approval for controlled environments
        jdbcTemplate.update(
                "UPDATE iam_workspace SET approval_config_json = ? WHERE tenant_id = 1 AND id = 1",
                "{\"requireApprovalForControlled\": true}");

        EnvironmentView controlled = envService.createEnvironment(adminCtx, 1L, "PROD_POLICY_T", "策略受控环境", 98,
                EnvironmentService.MODE_CONTROLLED_EXPORT_ONLY, "policy test");
        var ds = envService.listDatasources(1L, 1L).get(0);
        String schema = java.net.URI.create(datasourceUrl.substring("jdbc:".length())).getPath().substring(1);
        envService.upsertDbMapping(adminCtx, 1L, controlled.id(), "MYSQL", "dw_core", ds.id(), schema);

        ModelColumnInput pk = new ModelColumnInput(
                1, "id", "主键", "bigint", null, null, false, false, true, false,
                "NONE", null, false, "", "主键", null, null, null, "");
        ModelDraftView t = modelingService.createModelTable(
                adminCtx, 1L, null, 1L, "dw_core", "ods_policy_gate_t", "审批策略门禁表", "NORMAL", "", "", List.of(pk));
        modelingService.publishVersion(adminCtx, t.modelTableId());

        // 1. Plan created under policy MUST start in PENDING_APPROVAL and block export
        var plan = publishService.createPublishPlan(devCtx, 1L, t.modelTableId(), 1, controlled.id());
        assertThat(plan.status()).isEqualTo("PENDING_APPROVAL");
        var preview = publishService.previewMaterialize(devCtx, 1L, controlled.id(),
                List.of(new BatchPlanItemInput(t.modelTableId(), 1)));
        var batch = publishService.listBatches(1L, 1L).stream()
                .flatMap(b -> b.plans().stream()).filter(p -> p.id() == plan.id()).findFirst().orElseThrow();
        var listed = publishService.listPublishPlans(1L, 1L).stream()
                .filter(p -> p.id() == plan.id()).findFirst().orElseThrow();
        for (var statements : List.of(plan.statements(), batch.statements(), listed.statements(),
                preview.items().get(0).statements(), publishService.getPublishPlan(1L, plan.id()).statements())) {
            assertThat(statements).isNotEmpty().allSatisfy(stmt -> {
                assertThat(stmt.ddlSql()).isEmpty();
                assertThat(stmt.dataRisk()).isNotBlank();
            });
        }
        assertThatThrownBy(() -> publishService.exportPlan(devCtx, plan.id()))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("审批");

        // Even if status were manually forced to READY without an APPROVED approval, policy check still blocks export
        jdbcTemplate.update("UPDATE pub_publish_plan SET status = 'READY' WHERE id = ?", plan.id());
        assertThatThrownBy(() -> publishService.exportPlan(devCtx, plan.id()))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("审批");

        // 2. Creating approval for non-existent plan fails with 409 CONFLICT
        assertThatThrownBy(() -> governanceService.createApproval(devCtx, 1L, "PUBLISH_PLAN", "999999999", "不存在的发布单"))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("未找到可绑定审批的发布单");

        // 3. STANDARD_ADMIN must NOT be allowed to decide PUBLISH_PLAN approval; WORKSPACE_ADMIN succeeds
        var approval = governanceService.createApproval(devCtx, 1L, "PUBLISH_PLAN", String.valueOf(plan.id()), "受控环境审批");
        assertThatThrownBy(() -> governanceService.decideApproval(stdAdminCtx, approval.id(), true, "越权审批"))
                .isInstanceOf(DomainException.class);

        governanceService.decideApproval(wsAdminCtx, approval.id(), true, "工作空间管理员批准");
        assertThat(publishService.getPublishPlan(1L, plan.id()).status()).isEqualTo("READY");
        var exported = publishService.exportPlan(devCtx, plan.id());
        assertThat(exported.status()).isEqualTo("EXPORTED");
        assertThat(exported.statements()).singleElement().satisfies(stmt -> assertThat(stmt.ddlSql()).contains("CREATE TABLE"));
    }
}
