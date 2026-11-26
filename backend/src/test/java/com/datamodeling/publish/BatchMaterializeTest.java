package com.datamodeling.publish;

import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.iam.service.EnvironmentService;
import com.datamodeling.iam.service.EnvironmentService.EnvironmentView;
import com.datamodeling.modeling.service.ModelingService;
import com.datamodeling.modeling.service.ModelingService.ModelColumnInput;
import com.datamodeling.modeling.service.ModelingService.ModelDraftView;
import com.datamodeling.publish.service.PublishAndAuditService;
import com.datamodeling.publish.service.PublishAndAuditService.BatchCreatePlanResult;
import com.datamodeling.publish.service.PublishAndAuditService.BatchPlanItemInput;
import com.datamodeling.publish.service.PublishAndAuditService.MaterializePreviewResult;
import com.datamodeling.publish.service.PublishAndAuditService.PublishBatchView;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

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
}
