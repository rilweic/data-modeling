package com.datamodeling.publish.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.engine.mysql.Mysql8Dialect;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector.IntrospectResult;
import com.datamodeling.engine.spi.CanonicalTableSchema;
import com.datamodeling.engine.spi.EngineDialect.CaseSensitivityMode;
import com.datamodeling.engine.spi.EngineDialect.IntrospectState;
import com.datamodeling.iam.service.EnvironmentService;
import com.datamodeling.iam.service.EnvironmentService.ApprovalConfigView;
import com.datamodeling.iam.service.EnvironmentService.DatasourceWithSecret;
import com.datamodeling.iam.service.EnvironmentService.DbMappingView;
import com.datamodeling.iam.service.EnvironmentService.EnvironmentView;
import com.datamodeling.iam.service.GovernanceAndUserService;
import com.datamodeling.modeling.service.ModelingService;
import com.datamodeling.modeling.service.ModelingService.LayerView;
import com.datamodeling.modeling.service.ModelingService.ModelColumnInput;
import com.datamodeling.modeling.service.ModelingService.ModelTableIdentity;
import com.datamodeling.modeling.service.ModelingService.ModelTableSummary;
import com.datamodeling.modeling.service.ModelingService.ModelVersionSnapshot;
import com.datamodeling.publish.domain.PublishStateMachine.EnvDeploymentState;
import com.datamodeling.publish.mapper.AudComplianceReportMapper;
import com.datamodeling.publish.mapper.PubBatchMapper;
import com.datamodeling.publish.mapper.PubEnvDeploymentMapper;
import com.datamodeling.publish.mapper.PubLiveSnapshotMapper;
import com.datamodeling.publish.mapper.PubPublishPlanMapper;
import com.datamodeling.publish.mapper.PubPublishStatementMapper;
import com.datamodeling.publish.mapper.PubTargetLockMapper;
import com.datamodeling.publish.model.entity.AudComplianceReportEntity;
import com.datamodeling.publish.model.entity.PubBatchEntity;
import com.datamodeling.publish.model.entity.PubLiveSnapshotEntity;
import com.datamodeling.publish.model.entity.PubPublishPlanEntity;
import com.datamodeling.publish.model.entity.PubPublishStatementEntity;
import com.datamodeling.publish.service.PublishAndAuditService.BatchPlanItemInput;
import com.datamodeling.publish.service.PublishAndAuditService.PublishPlanView;
import com.datamodeling.standards.service.DataElementService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PublishAndComplianceRegressionTest {

    @Test
    void complianceAuditUsesDeployedVersionSnapshotWhenTableWasRenamed() {
        AudComplianceReportMapper reportMapper = mock(AudComplianceReportMapper.class);
        ModelingService modelingService = mock(ModelingService.class);
        EnvironmentService envService = mock(EnvironmentService.class);
        DataElementService dataElementService = mock(DataElementService.class);
        Mysql8JdbcIntrospector introspector = mock(Mysql8JdbcIntrospector.class);
        DeploymentPointerService deploymentPointerService = mock(DeploymentPointerService.class);

        PubPublishPlanMapper planMapper = mock(PubPublishPlanMapper.class);
        ComplianceAuditService service = new ComplianceAuditService(
                reportMapper, modelingService, envService, dataElementService,
                introspector, deploymentPointerService, new ObjectMapper(), planMapper);

        RequestContext ctx = new RequestContext(1L, "auditor", RoleGuard.TENANT_ADMIN);
        ModelColumnInput idCol = new ModelColumnInput(1, "id", "主键", "bigint", null, null,
                false, false, true, false, "NONE", null, false, "", "主键", null, null, null, "");

        // Latest design v2 was renamed to dw_new.dwd_order_v2; environment still has v1 (dw_old.dwd_order_v1) deployed
        ModelVersionSnapshot latestV2 = new ModelVersionSnapshot(
                20L, 100L, 2, "MINOR", null, 1L, "MYSQL",
                "dw_new", "dwd_order_v2", "订单v2", "NORMAL", "", "", "hash-v2",
                "dev", LocalDateTime.now(), List.of(idCol));
        ModelVersionSnapshot deployedV1 = new ModelVersionSnapshot(
                10L, 100L, 1, "MAJOR", null, 1L, "MYSQL",
                "dw_old", "dwd_order_v1", "订单v1", "NORMAL", "", "", "hash-v1",
                "dev", LocalDateTime.now(), List.of(idCol));

        when(modelingService.listVersions(1L, 1L, 100L)).thenReturn(List.of(latestV2, deployedV1));
        when(modelingService.getVersion(1L, 1L, 100L, 1)).thenReturn(deployedV1);
        when(modelingService.getLayer(1L, 1L)).thenReturn(new LayerView(1L, "DWD", "明细层", "WARN", null, false));
        when(modelingService.listTableNamesInWorkspace(1L, 1L)).thenReturn(Map.of(100L, "dwd_order_v2"));

        when(deploymentPointerService.load(1L, 100L, 2L))
                .thenReturn(new EnvDeploymentState(2L, 1, "hash-v1", 1, 1));
        PubPublishPlanEntity deployedPlan = new PubPublishPlanEntity();
        deployedPlan.setCanonicalTargetKey("mysql://phys_old/dwd_order_v1");
        deployedPlan.setPhysicalInstanceId(30L);
        deployedPlan.setDatasourceId(3L);
        when(planMapper.findDeployedPlan(1L, 1L, 100L, 2L, 1)).thenReturn(deployedPlan);
        when(envService.listDbMappings(1L, 1L)).thenReturn(List.of(
                new DbMappingView(1L, 2L, "PROD", "MYSQL", "dw_old", 4L, "new-ds", "phys_new", 2)));
        when(envService.loadDatasourceSecret(1L, 1L, 3L)).thenReturn(
                new DatasourceWithSecret(3L, 30L, "MYSQL", CaseSensitivityMode.CASE_SENSITIVE, "127.0.0.1", 3306, "ro", "pw"));
        when(envService.listEnvironments(1L, 1L)).thenReturn(List.of(
                new EnvironmentView(2L, 1L, "PROD", "生产", 10, EnvironmentService.MODE_CONTROLLED_EXPORT_ONLY, "WARN", null)));

        CanonicalTableSchema liveSchema = new CanonicalTableSchema(
                "dwd_order_v1", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "",
                List.of(), List.of("id"), List.of(), null, null);
        when(introspector.introspectTable("127.0.0.1", 3306, "ro", "pw", "phys_old", "dwd_order_v1", CaseSensitivityMode.CASE_SENSITIVE))
                .thenReturn(new IntrospectResult(IntrospectState.EXISTS, liveSchema, "hash-v1", null, List.of()));

        AtomicReference<AudComplianceReportEntity> saved = new AtomicReference<>();
        doAnswer(inv -> {
            AudComplianceReportEntity e = inv.getArgument(0);
            e.setId(77L);
            e.setAuditedAt(LocalDateTime.now());
            saved.set(e);
            return 1;
        }).when(reportMapper).insert(any(AudComplianceReportEntity.class));

        when(reportMapper.selectPage(any(), any())).thenAnswer(inv -> {
            Page<AudComplianceReportEntity> page = new Page<>(1, 50);
            page.setRecords(saved.get() == null ? List.of() : List.of(saved.get()));
            return page;
        });

        var report = service.runComplianceAudit(ctx, 1L, 100L, 2L);

        assertThat(report.schemaDriftStatus()).isEqualTo("NONE");
        verify(introspector).introspectTable("127.0.0.1", 3306, "ro", "pw", "phys_old", "dwd_order_v1", CaseSensitivityMode.CASE_SENSITIVE);
        verify(introspector, never()).introspectTable(anyString(), anyInt(), anyString(), anyString(), anyString(), eq("dwd_order_v2"), any());
    }

    @Test
    void createBatchAndPlansRollsBackItemWhenImmediateExportFails() {
        PubBatchMapper batchMapper = mock(PubBatchMapper.class);
        PubPublishPlanMapper publishPlanMapper = mock(PubPublishPlanMapper.class);
        PubPublishStatementMapper publishStatementMapper = mock(PubPublishStatementMapper.class);
        PubLiveSnapshotMapper liveSnapshotMapper = mock(PubLiveSnapshotMapper.class);
        PubEnvDeploymentMapper envDeploymentMapper = mock(PubEnvDeploymentMapper.class);
        PubTargetLockMapper targetLockMapper = mock(PubTargetLockMapper.class);
        ModelingService modelingService = mock(ModelingService.class);
        EnvironmentService envService = mock(EnvironmentService.class);
        GovernanceAndUserService governanceService = mock(GovernanceAndUserService.class);
        Mysql8JdbcIntrospector introspector = mock(Mysql8JdbcIntrospector.class);
        DeploymentPointerService deploymentPointerService = mock(DeploymentPointerService.class);
        AuditAndOutboxWriter auditWriter = mock(AuditAndOutboxWriter.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);

        PublishAndAuditService service = new PublishAndAuditService(
                batchMapper, publishPlanMapper, publishStatementMapper, liveSnapshotMapper, envDeploymentMapper,
                targetLockMapper, modelingService, envService, governanceService, new Mysql8Dialect(), introspector,
                deploymentPointerService, auditWriter, new ObjectMapper(), txManager) {
            @Override
            public PublishPlanView exportPlan(RequestContext ctx, long planId) {
                throw new DomainException(HttpStatus.FORBIDDEN, "模拟立即导出失败");
            }
        };

        RequestContext ctx = new RequestContext(1L, "dev", RoleGuard.TENANT_ADMIN);
        ModelColumnInput idCol = new ModelColumnInput(1, "id", "主键", "bigint", null, null,
                false, false, true, false, "NONE", null, false, "", "主键", null, null, null, "");
        ModelTableSummary tblSummary = new ModelTableSummary(
                10L, 1L, null, 1L, "DWD", "MYSQL", "dw_test", "dwd_t1", "测试表", "NORMAL", 1, false, "ACTIVE");
        ModelVersionSnapshot ver1 = new ModelVersionSnapshot(
                100L, 10L, 1, "MAJOR", null, 1L, "MYSQL",
                "dw_test", "dwd_t1", "测试表", "NORMAL", "", "", "hash-1",
                "dev", LocalDateTime.now(), List.of(idCol));

        when(modelingService.listModelTables(1L, 1L)).thenReturn(List.of(tblSummary));
        when(modelingService.getVersion(1L, 1L, 10L, 1)).thenReturn(ver1);
        when(modelingService.findTableIdentity(1L, 1L, 10L)).thenReturn(new ModelTableIdentity(10L, 1L, "MYSQL", "dw_test", "dwd_t1"));
        when(modelingService.toCanonicalSchema(eq("dwd_t1"), anyString(), any(), any())).thenReturn(
                new CanonicalTableSchema("dwd_t1", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "",
                        List.of(new CanonicalTableSchema.CanonicalColumn(
                                "id", "bigint", false, false, CanonicalTableSchema.DefaultKind.NONE, null,
                                false, false, null, null, "主键", 1)),
                        List.of("id"), List.of(), null, null));

        when(envService.listDbMappings(1L, 1L)).thenReturn(List.of(
                new DbMappingView(1L, 1L, "DEV", "MYSQL", "dw_test", 2L, "dev-ds", "phys_dev", 1)));
        when(envService.loadDatasourceSecret(1L, 1L, 2L)).thenReturn(
                new DatasourceWithSecret(2L, 20L, "MYSQL", CaseSensitivityMode.CASE_SENSITIVE, "127.0.0.1", 3306, "ro", "pw"));
        EnvironmentView devEnv = new EnvironmentView(1L, 1L, "DEV", "开发", 1, EnvironmentService.MODE_DIRECT, "WARN", null);
        when(envService.getEnvironment(1L, 1L)).thenReturn(devEnv);
        when(envService.getEnvironment(1L, 1L, 1L)).thenReturn(devEnv);
        when(envService.getApprovalConfig(1L, 1L)).thenReturn(new ApprovalConfigView(false, false, false, false));

        when(introspector.introspectTable("127.0.0.1", 3306, "ro", "pw", "phys_dev", "dwd_t1", CaseSensitivityMode.CASE_SENSITIVE))
                .thenReturn(new IntrospectResult(IntrospectState.TARGET_NOT_EXISTS, null, null, null, List.of()));

        doAnswer(inv -> {
            PubBatchEntity b = inv.getArgument(0);
            b.setId(500L);
            return 1;
        }).when(batchMapper).insert(any(PubBatchEntity.class));

        doAnswer(inv -> {
            PubLiveSnapshotEntity s = inv.getArgument(0);
            s.setId(600L);
            return 1;
        }).when(liveSnapshotMapper).insert(any(PubLiveSnapshotEntity.class));

        AtomicReference<PubPublishPlanEntity> insertedPlan = new AtomicReference<>();
        doAnswer(inv -> {
            PubPublishPlanEntity p = inv.getArgument(0);
            p.setId(900L);
            insertedPlan.set(p);
            return 1;
        }).when(publishPlanMapper).insert(any(PubPublishPlanEntity.class));

        when(publishPlanMapper.selectOne(any())).thenAnswer(inv -> insertedPlan.get());
        when(publishPlanMapper.selectList(any())).thenReturn(List.of());
        when(publishStatementMapper.selectList(any())).thenReturn(List.of());

        var out = service.createBatchAndPlans(
                ctx, 1L, 1L, List.of(new BatchPlanItemInput(10L, 1)), "EXPORT_MANUAL", "test", true);

        assertThat(out.batchId()).isNull();
        assertThat(out.createdPlans()).isEmpty();
        assertThat(out.errors()).hasSize(1);
        assertThat(out.errors().get(0)).contains("模拟立即导出失败");
        verify(txManager).rollback(any());
        verify(batchMapper).deleteById(500L);
    }

    @Test
    void createRollbackPlanEnforcesDownwardVersionAndCreatesRollbackPlan() {
        PubBatchMapper batchMapper = mock(PubBatchMapper.class);
        PubPublishPlanMapper publishPlanMapper = mock(PubPublishPlanMapper.class);
        PubPublishStatementMapper publishStatementMapper = mock(PubPublishStatementMapper.class);
        PubLiveSnapshotMapper liveSnapshotMapper = mock(PubLiveSnapshotMapper.class);
        PubEnvDeploymentMapper envDeploymentMapper = mock(PubEnvDeploymentMapper.class);
        PubTargetLockMapper targetLockMapper = mock(PubTargetLockMapper.class);
        ModelingService modelingService = mock(ModelingService.class);
        EnvironmentService envService = mock(EnvironmentService.class);
        GovernanceAndUserService governanceService = mock(GovernanceAndUserService.class);
        Mysql8JdbcIntrospector introspector = mock(Mysql8JdbcIntrospector.class);
        DeploymentPointerService deploymentPointerService = mock(DeploymentPointerService.class);
        AuditAndOutboxWriter auditWriter = mock(AuditAndOutboxWriter.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);

        PublishAndAuditService service = new PublishAndAuditService(
                batchMapper, publishPlanMapper, publishStatementMapper, liveSnapshotMapper, envDeploymentMapper,
                targetLockMapper, modelingService, envService, governanceService, new Mysql8Dialect(), introspector,
                deploymentPointerService, auditWriter, new ObjectMapper(), txManager);

        RequestContext ctx = new RequestContext(1L, "admin", RoleGuard.TENANT_ADMIN);
        EnvironmentView prodEnv = new EnvironmentView(2L, 1L, "PROD", "生产", 2, EnvironmentService.MODE_CONTROLLED_EXPORT_ONLY, "BLOCK_EXPORT_ONLY", null);
        when(envService.getEnvironment(1L, 2L)).thenReturn(prodEnv);
        when(envService.getEnvironment(1L, 1L, 2L)).thenReturn(prodEnv);
        when(deploymentPointerService.load(1L, 10L, 2L)).thenReturn(
                new EnvDeploymentState(2L, 2, "hash-v2", 1, 3));

        // 1. Reject rollback to current or newer version
        org.junit.jupiter.api.Assertions.assertThrows(DomainException.class,
                () -> service.createRollbackPlan(ctx, 1L, 10L, 2, 2L, "same version"));

        // 2. Reject DW_DEVELOPER on PROD rollback
        RequestContext devCtx = new RequestContext(1L, "dev", RoleGuard.DW_DEVELOPER);
        org.junit.jupiter.api.Assertions.assertThrows(DomainException.class,
                () -> service.createRollbackPlan(devCtx, 1L, 10L, 1, 2L, "no perm"));

        // 3. Valid rollback v2 -> v1 generates ROLLBACK plan with DROP COLUMN extra_col
        ModelColumnInput idCol = new ModelColumnInput(1, "id", "主键", "bigint", null, null,
                false, false, true, false, "NONE", null, false, "", "主键", null, null, null, "");
        ModelVersionSnapshot ver1 = new ModelVersionSnapshot(
                101L, 10L, 1, "DDL_CHANGE", null, 1L, "MYSQL",
                "dw_test", "dwd_t1", "测试表", "NORMAL", "", "", "hash-v1",
                "admin", LocalDateTime.now(), List.of(idCol));
        when(modelingService.getVersion(1L, 1L, 10L, 1)).thenReturn(ver1);
        when(modelingService.findTableIdentity(1L, 1L, 10L)).thenReturn(new ModelTableIdentity(10L, 1L, "MYSQL", "dw_test", "dwd_t1"));
        CanonicalTableSchema v1Schema = new CanonicalTableSchema("dwd_t1", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "",
                List.of(new CanonicalTableSchema.CanonicalColumn(
                        "id", "bigint", false, false, CanonicalTableSchema.DefaultKind.NONE, null,
                        false, false, null, null, "主键", 1)),
                List.of("id"), List.of(), null, null);
        CanonicalTableSchema liveV2Schema = new CanonicalTableSchema("dwd_t1", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "",
                List.of(
                        new CanonicalTableSchema.CanonicalColumn(
                                "id", "bigint", false, false, CanonicalTableSchema.DefaultKind.NONE, null,
                                false, false, null, null, "主键", 1),
                        new CanonicalTableSchema.CanonicalColumn(
                                "extra_col", "varchar(64)", false, true, CanonicalTableSchema.DefaultKind.NONE, null,
                                false, false, null, null, "", 2)),
                List.of("id"), List.of(), null, null);
        when(modelingService.toCanonicalSchema(eq("dwd_t1"), anyString(), any(), any())).thenReturn(v1Schema);
        when(envService.listDbMappings(1L, 1L)).thenReturn(List.of(
                new DbMappingView(1L, 2L, "PROD", "MYSQL", "dw_test", 2L, "prod-ds", "phys_prod", 1)));
        when(envService.loadDatasourceSecret(1L, 1L, 2L)).thenReturn(
                new DatasourceWithSecret(2L, 20L, "MYSQL", CaseSensitivityMode.CASE_SENSITIVE, "127.0.0.1", 3306, "ro", "pw"));
        when(envService.getApprovalConfig(1L, 1L)).thenReturn(new ApprovalConfigView(false, false, true, false));
        when(targetLockMapper.selectCount(any())).thenReturn(0L);
        when(introspector.introspectTable("127.0.0.1", 3306, "ro", "pw", "phys_prod", "dwd_t1", CaseSensitivityMode.CASE_SENSITIVE))
                .thenReturn(new IntrospectResult(IntrospectState.EXISTS, liveV2Schema, "hash-v2", null, List.of()));

        doAnswer(inv -> { ((PubBatchEntity) inv.getArgument(0)).setId(700L); return 1; }).when(batchMapper).insert(any(PubBatchEntity.class));
        doAnswer(inv -> { ((PubLiveSnapshotEntity) inv.getArgument(0)).setId(701L); return 1; }).when(liveSnapshotMapper).insert(any(PubLiveSnapshotEntity.class));
        AtomicReference<PubPublishPlanEntity> inserted = new AtomicReference<>();
        doAnswer(inv -> {
            PubPublishPlanEntity p = inv.getArgument(0);
            p.setId(702L);
            inserted.set(p);
            return 1;
        }).when(publishPlanMapper).insert(any(PubPublishPlanEntity.class));
        List<PubPublishStatementEntity> stmts = new java.util.ArrayList<>();
        doAnswer(inv -> { stmts.add(inv.getArgument(0)); return 1; }).when(publishStatementMapper).insert(any(PubPublishStatementEntity.class));
        when(publishPlanMapper.selectOne(any())).thenAnswer(inv -> inserted.get());
        when(publishStatementMapper.selectList(any())).thenAnswer(inv -> stmts);

        PublishPlanView rollbackPlan = service.createRollbackPlan(ctx, 1L, 10L, 1, 2L, "回滚异常变更");
        assertThat(rollbackPlan.planType()).isEqualTo("ROLLBACK");
        assertThat(rollbackPlan.modelVersionNo()).isEqualTo(1);
        assertThat(rollbackPlan.status()).isEqualTo("PENDING_APPROVAL");
        assertThat(stmts).hasSize(1);
        assertThat(stmts.get(0).getDdlSql()).contains("DROP COLUMN `extra_col`");
    }

    @Test
    void createContinuationPlanBlocksWhileQuarantinedAndPlansRemainingDeltaWhenCleared() {
        PubBatchMapper batchMapper = mock(PubBatchMapper.class);
        PubPublishPlanMapper publishPlanMapper = mock(PubPublishPlanMapper.class);
        PubPublishStatementMapper publishStatementMapper = mock(PubPublishStatementMapper.class);
        PubLiveSnapshotMapper liveSnapshotMapper = mock(PubLiveSnapshotMapper.class);
        PubEnvDeploymentMapper envDeploymentMapper = mock(PubEnvDeploymentMapper.class);
        PubTargetLockMapper targetLockMapper = mock(PubTargetLockMapper.class);
        ModelingService modelingService = mock(ModelingService.class);
        EnvironmentService envService = mock(EnvironmentService.class);
        GovernanceAndUserService governanceService = mock(GovernanceAndUserService.class);
        Mysql8JdbcIntrospector introspector = mock(Mysql8JdbcIntrospector.class);
        DeploymentPointerService deploymentPointerService = mock(DeploymentPointerService.class);
        AuditAndOutboxWriter auditWriter = mock(AuditAndOutboxWriter.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);

        PublishAndAuditService service = new PublishAndAuditService(
                batchMapper, publishPlanMapper, publishStatementMapper, liveSnapshotMapper, envDeploymentMapper,
                targetLockMapper, modelingService, envService, governanceService, new Mysql8Dialect(), introspector,
                deploymentPointerService, auditWriter, new ObjectMapper(), txManager);

        RequestContext ctx = new RequestContext(1L, "admin", RoleGuard.TENANT_ADMIN);
        PubPublishPlanEntity parent = new PubPublishPlanEntity();
        parent.setId(800L);
        parent.setTenantId(1L);
        parent.setWorkspaceId(1L);
        parent.setPlanType("NORMAL");
        parent.setModelTableId(10L);
        parent.setModelVersionNo(2);
        parent.setEnvironmentId(1L);
        parent.setPhysicalInstanceId(20L);
        parent.setDatasourceId(2L);
        parent.setCanonicalTargetKey("phys_dev.dwd_t1");
        parent.setExecMode("DIRECT_EXEC");
        parent.setStatus("PARTIAL_FAILED");

        EnvironmentView devEnv2 = new EnvironmentView(1L, 1L, "DEV", "开发", 1, EnvironmentService.MODE_DIRECT, "WARN", null);
        when(envService.getEnvironment(1L, 1L)).thenReturn(devEnv2);
        when(envService.getEnvironment(1L, 1L, 1L)).thenReturn(devEnv2);
        when(publishPlanMapper.selectOne(any())).thenReturn(parent);

        // 1. Blocked if target lock / quarantine still exists
        when(targetLockMapper.selectCount(any())).thenReturn(1L);
        org.junit.jupiter.api.Assertions.assertThrows(DomainException.class,
                () -> service.createContinuationPlan(ctx, 800L));

        // 2. Once cleared, re-introspects live (col_a already added; only col_b remains)
        when(targetLockMapper.selectCount(any())).thenReturn(0L);
        ModelVersionSnapshot ver2 = new ModelVersionSnapshot(
                102L, 10L, 2, "DDL_CHANGE", null, 1L, "MYSQL",
                "dw_test", "dwd_t1", "测试表", "NORMAL", "", "", "hash-v2",
                "admin", LocalDateTime.now(), List.of());
        when(modelingService.getVersion(1L, 1L, 10L, 2)).thenReturn(ver2);
        when(modelingService.findTableIdentity(1L, 1L, 10L)).thenReturn(new ModelTableIdentity(10L, 1L, "MYSQL", "dw_test", "dwd_t1"));
        CanonicalTableSchema livePartial = new CanonicalTableSchema("dwd_t1", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "",
                List.of(
                        new CanonicalTableSchema.CanonicalColumn("id", "bigint", false, false, CanonicalTableSchema.DefaultKind.NONE, null, false, false, null, null, "", 1),
                        new CanonicalTableSchema.CanonicalColumn("col_a", "varchar(32)", false, true, CanonicalTableSchema.DefaultKind.NONE, null, false, false, null, null, "", 2)),
                List.of("id"), List.of(), null, null);
        CanonicalTableSchema targetV2 = new CanonicalTableSchema("dwd_t1", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "",
                List.of(
                        new CanonicalTableSchema.CanonicalColumn("id", "bigint", false, false, CanonicalTableSchema.DefaultKind.NONE, null, false, false, null, null, "", 1),
                        new CanonicalTableSchema.CanonicalColumn("col_a", "varchar(32)", false, true, CanonicalTableSchema.DefaultKind.NONE, null, false, false, null, null, "", 2),
                        new CanonicalTableSchema.CanonicalColumn("col_b", "varchar(32)", false, true, CanonicalTableSchema.DefaultKind.NONE, null, false, false, null, null, "", 3)),
                List.of("id"), List.of(), null, null);
        when(modelingService.toCanonicalSchema(eq("dwd_t1"), anyString(), any(), any())).thenReturn(targetV2);
        when(envService.listDbMappings(1L, 1L)).thenReturn(List.of(
                new DbMappingView(1L, 1L, "DEV", "MYSQL", "dw_test", 2L, "dev-ds", "phys_dev", 1)));
        when(envService.loadDatasourceSecret(1L, 1L, 2L)).thenReturn(
                new DatasourceWithSecret(2L, 20L, "MYSQL", CaseSensitivityMode.CASE_SENSITIVE, "127.0.0.1", 3306, "ro", "pw"));
        when(envService.getApprovalConfig(1L, 1L)).thenReturn(new ApprovalConfigView(false, false, false, false));
        when(introspector.introspectTable("127.0.0.1", 3306, "ro", "pw", "phys_dev", "dwd_t1", CaseSensitivityMode.CASE_SENSITIVE))
                .thenReturn(new IntrospectResult(IntrospectState.EXISTS, livePartial, "hash-partial", null, List.of()));

        doAnswer(inv -> { ((PubBatchEntity) inv.getArgument(0)).setId(801L); return 1; }).when(batchMapper).insert(any(PubBatchEntity.class));
        doAnswer(inv -> { ((PubLiveSnapshotEntity) inv.getArgument(0)).setId(802L); return 1; }).when(liveSnapshotMapper).insert(any(PubLiveSnapshotEntity.class));
        AtomicReference<PubPublishPlanEntity> contPlan = new AtomicReference<>();
        doAnswer(inv -> {
            PubPublishPlanEntity p = inv.getArgument(0);
            p.setId(803L);
            contPlan.set(p);
            return 1;
        }).when(publishPlanMapper).insert(any(PubPublishPlanEntity.class));
        List<PubPublishStatementEntity> stmts = new java.util.ArrayList<>();
        doAnswer(inv -> { stmts.add(inv.getArgument(0)); return 1; }).when(publishStatementMapper).insert(any(PubPublishStatementEntity.class));
        when(publishPlanMapper.selectOne(any())).thenAnswer(inv -> contPlan.get() != null ? contPlan.get() : parent);
        when(publishStatementMapper.selectList(any())).thenAnswer(inv -> stmts);

        PublishPlanView continued = service.createContinuationPlan(ctx, 800L);
        assertThat(continued.id()).isEqualTo(803L);
        assertThat(continued.parentPlanId()).isEqualTo(800L);
        assertThat(continued.planType()).isEqualTo("NORMAL");
        assertThat(stmts).hasSize(1);
        assertThat(stmts.get(0).getDdlSql()).contains("ADD COLUMN `col_b`");
        assertThat(stmts.get(0).getDdlSql()).doesNotContain("col_a");
    }
}
