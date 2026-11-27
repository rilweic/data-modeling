package com.datamodeling;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.iam.mapper.EnvDatasourceMapper;
import com.datamodeling.iam.mapper.IamSessionMapper;
import com.datamodeling.iam.mapper.IamUserMapper;
import com.datamodeling.iam.mapper.SysApprovalRequestMapper;
import com.datamodeling.iam.model.entity.EnvDatasourceEntity;
import com.datamodeling.iam.model.entity.IamUserEntity;
import com.datamodeling.iam.model.entity.SysApprovalRequestEntity;
import com.datamodeling.iam.service.AuthService;
import com.datamodeling.iam.service.EnvironmentService;
import com.datamodeling.iam.service.EnvironmentService.ApprovalConfigView;
import com.datamodeling.iam.service.GovernanceAndUserService;
import com.datamodeling.modeling.service.ModelingService;
import com.datamodeling.modeling.service.ModelingService.ModelColumnInput;
import com.datamodeling.modeling.service.ModelingService.ModelDraftView;
import com.datamodeling.modeling.service.ModelingService.ModelIndexColumnInput;
import com.datamodeling.modeling.service.ModelingService.ModelIndexInput;
import com.datamodeling.modeling.service.ReverseAndRelationService;
import com.datamodeling.publish.mapper.PubPublishPlanMapper;
import com.datamodeling.publish.mapper.PubPublishStatementMapper;
import com.datamodeling.publish.mapper.PubTargetLockMapper;
import com.datamodeling.publish.model.entity.PubPublishPlanEntity;
import com.datamodeling.publish.model.entity.PubPublishStatementEntity;
import com.datamodeling.publish.model.entity.PubTargetLockEntity;
import com.datamodeling.publish.service.AutoExecuteService;
import com.datamodeling.publish.service.ComplianceAuditService;
import com.datamodeling.publish.service.PublishAndAuditService;
import com.datamodeling.publish.service.PublishAndAuditService.BatchPlanItemInput;
import com.datamodeling.standards.domain.StandardModels.CodeSetItemInput;
import com.datamodeling.standards.service.CodeSetService;
import com.datamodeling.standards.service.DataElementService;
import com.datamodeling.standards.service.DataElementService.DataElementDraftCommand;
import com.datamodeling.standards.service.StandardUpgradeService;
import com.datamodeling.standards.service.WordRootAndClassificationService;
import com.datamodeling.publish.service.DeploymentPointerService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Transactional
class MybatisPlusMigrationVerificationTest {

    @Autowired private AuthService authService;
    @Autowired private IamUserMapper userMapper;
    @Autowired private IamSessionMapper sessionMapper;
    @Autowired private SysApprovalRequestMapper approvalMapper;
    @Autowired private GovernanceAndUserService governanceService;
    @Autowired private EnvironmentService envService;
    @Autowired private WordRootAndClassificationService wordRootService;
    @Autowired private CodeSetService codeSetService;
    @Autowired private DataElementService dataElementService;
    @Autowired private StandardUpgradeService standardUpgradeService;
    @Autowired private ModelingService modelingService;
    @Autowired private ReverseAndRelationService relationService;
    @Autowired private PublishAndAuditService publishService;
    @Autowired private DeploymentPointerService deploymentPointerService;
    @Autowired private ComplianceAuditService complianceAuditService;
    @Autowired private AutoExecuteService autoExecuteService;
    @Autowired private EnvDatasourceMapper datasourceMapper;
    @Autowired private PubPublishPlanMapper publishPlanMapper;
    @Autowired private PubPublishStatementMapper publishStatementMapper;
    @Autowired private PubTargetLockMapper targetLockMapper;

    @Value("${spring.datasource.url}") private String datasourceUrl;
    @Value("${spring.datasource.username}") private String datasourceUser;
    @Value("${spring.datasource.password}") private String datasourcePassword;

    @Test
    void authSessionLifecycleAndNullableUpdatesWorkWithMybatisPlus() {
        RequestContext admin = new RequestContext(1L, "mp-admin", RoleGuard.TENANT_ADMIN);

        // 1. User creation, login, session token join resolution, logout
        governanceService.createUser(admin, "mp_user_01", "MP测试用户", "Secret#123", RoleGuard.DW_DEVELOPER);
        var login = authService.login("mp_user_01", "Secret#123");
        assertThat(login.token()).isNotBlank();
        assertThat(authService.resolveToken(login.token())).isPresent()
                .get().extracting(AuthService.UserInfo::username).isEqualTo("mp_user_01");
        authService.logout(login.token());
        assertThat(authService.resolveToken(login.token())).isEmpty();

        // 2. Environment nullable description clear via LambdaUpdateWrapper
        var env = envService.createEnvironment(admin, 1L, "MP_STAGE", "MP演练", 25,
                EnvironmentService.MODE_DIRECT, "initial desc");
        assertThat(env.description()).isEqualTo("initial desc");
        var cleared = envService.updateEnvironment(admin, 1L, env.id(), "MP演练2", 26,
                EnvironmentService.MODE_CONTROLLED_EXPORT_ONLY, null);
        assertThat(cleared.description()).isNull();
        assertThat(cleared.controlMode()).isEqualTo(EnvironmentService.MODE_CONTROLLED_EXPORT_ONLY);
    }

    @Test
    void standardsModelingRelationsBatchApprovalAndComplianceAuditWorkEndToEnd() {
        RequestContext admin = new RequestContext(1L, "mp-tester", RoleGuard.TENANT_ADMIN);

        // 1. Standards: word root search/status, classification, code set deprecate, data element search/deprecate
        var root = wordRootService.createWordRoot(admin, "运单", "waybill", "waybill", "DRAFT");
        assertThat(wordRootService.listWordRoots(1L, "waybill")).anyMatch(r -> r.id() == root.id());
        assertThat(wordRootService.updateWordRootStatus(admin, root.id(), "PUBLISHED").status()).isEqualTo("PUBLISHED");

        var cls = wordRootService.createClassification(admin, null, "MP_L2", "内部数据MP", 2);
        assertThat(wordRootService.findSecurityLevel(1L, cls.id())).isEqualTo(2);

        var cs = codeSetService.createCodeSet(admin, "CS_MP_TEST", "MP码表",
                List.of(new CodeSetItemInput("A", "甲", 1)), "init");
        codeSetService.publish(admin, cs.codeSetId());
        codeSetService.deprecate(admin, cs.codeSetId(), "replaced");
        assertThat(codeSetService.listCodeSets(1L)).anyMatch(c -> c.id() == cs.codeSetId() && "DEPRECATED".equals(c.status()));

        var de = dataElementService.createDataElement(admin, "DE_MP_CODE",
                new DataElementDraftCommand(null, "运单号", "waybill_no", "STRING", 64, null, false, null,
                        cs.codeSetId(), 1, cls.id(), "init"));
        dataElementService.publish(admin, de.dataElementId());
        assertThat(dataElementService.listDataElements(1L, "DE_MP_CODE")).hasSize(1);
        dataElementService.deprecate(admin, de.dataElementId(), "done");

        // 2. Modeling: subject area nullable parent clear & delete, layer create/update, ER relation CRUD
        var parentSa = modelingService.createSubjectArea(admin, 1L, null, "SA_MP_P", "父域MP", "admin");
        var childSa = modelingService.createSubjectArea(admin, 1L, parentSa.id(), "SA_MP_C", "子域MP", "admin");
        var detachedSa = modelingService.updateSubjectArea(admin, 1L, childSa.id(), null, "独立域MP", "admin");
        assertThat(detachedSa.parentId()).isNull();
        modelingService.deleteSubjectArea(admin, childSa.id());

        var layer = modelingService.createLayer(admin, 1L, "MP_ODS", "MP贴源", "WARN", "mp_ods_*", false);
        var updLayer = modelingService.updateLayer(admin, layer.id(), "MP贴源2", "WARN", null, false);
        assertThat(updLayer.namingTemplate()).isNull();

        ModelColumnInput idCol = new ModelColumnInput(1, "id", "主键", "bigint", null, null,
                false, false, true, false, "NONE", null, false, "", "主键", null, null, null, "");
        ModelDraftView t1 = modelingService.createModelTable(admin, 1L, parentSa.id(), layer.id(),
                "dw_mp", "mp_ods_order", "订单", "NORMAL", "", "", List.of(idCol));
        ModelDraftView t2 = modelingService.createModelTable(admin, 1L, parentSa.id(), layer.id(),
                "dw_mp", "mp_ods_item", "明细", "NORMAL", "", "", List.of(idCol));
        modelingService.publishVersion(admin, t1.modelTableId());
        modelingService.publishVersion(admin, t2.modelTableId());

        var rel = relationService.createRelation(admin, 1L, t2.modelTableId(), "id", t1.modelTableId(), "id", "N_TO_1");
        assertThat(relationService.listRelations(1L, 1L)).anyMatch(r -> r.id() == rel.id() && "mp_ods_order".equals(r.targetTableName()));
        relationService.deleteRelation(1L, rel.id());

        // 3. Publish: batch creation, PUBLISH_BATCH approval binding & decision, listBatches, cancelBatch, compliance audit, locks
        java.net.URI uri = java.net.URI.create(datasourceUrl.substring("jdbc:".length()));
        String schema = uri.getPath().substring(1);
        var ds = envService.createMysqlDatasource(admin, 1L, "mp-ds", uri.getHost(),
                uri.getPort() < 0 ? 3306 : uri.getPort(), datasourceUser, datasourcePassword);
        envService.upsertDbMapping(admin, 1L, 1L, "MYSQL", "dw_mp", ds.id(), schema);

        var batchOut = publishService.createBatchAndPlans(admin, 1L, 1L,
                List.of(new BatchPlanItemInput(t1.modelTableId(), 1), new BatchPlanItemInput(t2.modelTableId(), 1)),
                "EXPORT_MANUAL", "MP整批测试", false);
        assertThat(batchOut.batchId()).isNotNull();
        assertThat(batchOut.createdPlans()).hasSize(2);

        var batchApproval = governanceService.createApproval(admin, 1L, "PUBLISH_BATCH",
                String.valueOf(batchOut.batchId()), "整批发布审批");
        assertThat(publishService.getBatch(1L, batchOut.batchId()).plans())
                .allMatch(p -> "PENDING_APPROVAL".equals(p.status()));

        governanceService.decideApproval(admin, batchApproval.id(), true, "批准整批");
        assertThat(publishService.getBatch(1L, batchOut.batchId()).plans())
                .allMatch(p -> "READY".equals(p.status()));
        assertThat(publishService.listBatches(1L, 1L)).anyMatch(b -> b.id() == batchOut.batchId());

        var cancelRes = autoExecuteService.cancelBatch(admin, batchOut.batchId());
        assertThat(cancelRes.succeededCount()).isEqualTo(2);

        var report = complianceAuditService.runComplianceAudit(admin, 1L, t1.modelTableId(), 1L);
        assertThat(report.namingOk()).isTrue();
        assertThat(complianceAuditService.listComplianceReports(1L, 1L)).anyMatch(r -> r.id() == report.id());
        assertThat(autoExecuteService.listTargetLocks(1L)).isNotNull();
    }

    @Test
    void standardApprovalGatesDeprecatedBlocksWorkspaceApprovalFilteringAndBootstrapPasswordSafety() {
        RequestContext tenantAdmin = new RequestContext(1L, "t-admin", RoleGuard.TENANT_ADMIN);
        RequestContext stdAdmin = new RequestContext(1L, "s-admin", RoleGuard.STANDARD_ADMIN);
        RequestContext wsAdmin = new RequestContext(1L, "w-admin", RoleGuard.WORKSPACE_ADMIN);

        // 1. Standard approval gate: PENDING / REJECTED blocks publish; APPROVED unblocks; policy requires approval
        var cs = codeSetService.createCodeSet(stdAdmin, "CS_GATE_T", "审批门禁码表",
                List.of(new CodeSetItemInput("Y", "是", 1)), "v1");
        var csAppr1 = governanceService.createApproval(stdAdmin, null, "CODE_SET", String.valueOf(cs.codeSetId()), "码表审批1");
        assertThatThrownBy(() -> codeSetService.publish(stdAdmin, cs.codeSetId()))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("审批");
        governanceService.decideApproval(stdAdmin, csAppr1.id(), false, "退回修改");
        assertThatThrownBy(() -> codeSetService.publish(stdAdmin, cs.codeSetId()))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("REJECTED");
        var csAppr2 = governanceService.createApproval(stdAdmin, null, "CODE_SET", String.valueOf(cs.codeSetId()), "码表审批2");
        governanceService.decideApproval(stdAdmin, csAppr2.id(), true, "通过");
        assertThat(codeSetService.publish(stdAdmin, cs.codeSetId()).versionNo()).isEqualTo(1);

        // 2. Approval config API round-trip & requireStandardApproval policy enforcement on DataElement
        ApprovalConfigView savedCfg = envService.updateApprovalConfig(tenantAdmin, 1L,
                new ApprovalConfigView(false, true, true, true));
        assertThat(savedCfg.requireStandardApproval()).isTrue();
        assertThat(envService.getApprovalConfig(1L, 1L).requireStandardApproval()).isTrue();

        var de = dataElementService.createDataElement(stdAdmin, "DE_GATE_T",
                new DataElementDraftCommand(null, "门禁数据元", "gate_de", "STRING", 32, null,
                        true, null, null, null, null, "v1"));
        assertThatThrownBy(() -> dataElementService.publish(stdAdmin, de.dataElementId()))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("审批门禁");
        var deAppr = governanceService.createApproval(stdAdmin, null, "DATA_ELEMENT", String.valueOf(de.dataElementId()), "数据元审批");
        assertThat(deAppr.resourceId()).startsWith(de.dataElementId() + "@d1:");
        governanceService.decideApproval(stdAdmin, deAppr.id(), true, "批准DraftA");

        // 2b. Modifying Draft A -> Draft B AFTER approval MUST block publish (frozen fingerprint mismatch!)
        dataElementService.saveDraft(stdAdmin, de.dataElementId(),
                new DataElementDraftCommand(null, "篡改后的数据元", "gate_de", "STRING", 64, null,
                        true, null, null, null, null, "tampered"), de.lockVersion());
        assertThatThrownBy(() -> dataElementService.publish(stdAdmin, de.dataElementId()))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("冻结版本不匹配");

        // 2c. Re-approving Draft B unlocks publish ONCE and consumes the approval
        var deApprB = governanceService.createApproval(stdAdmin, null, "DATA_ELEMENT", String.valueOf(de.dataElementId()), "数据元审批B");
        assertThat(deApprB.resourceId()).startsWith(de.dataElementId() + "@d2:");
        governanceService.decideApproval(stdAdmin, deApprB.id(), true, "批准DraftB");
        assertThat(dataElementService.publish(stdAdmin, de.dataElementId()).versionNo()).isEqualTo(1);

        // 2d. Consumed approval MUST NOT be reusable for a second publish without a fresh approval
        assertThatThrownBy(() -> dataElementService.publish(stdAdmin, de.dataElementId()))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("审批门禁");

        // 3. Deprecated standards MUST NOT be publishable or accept new approvals
        codeSetService.deprecate(stdAdmin, cs.codeSetId(), "retired");
        assertThatThrownBy(() -> codeSetService.publish(stdAdmin, cs.codeSetId()))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("已废弃");
        assertThatThrownBy(() -> governanceService.createApproval(stdAdmin, null, "CODE_SET", String.valueOf(cs.codeSetId()), "废弃后审批"))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("已废弃");

        dataElementService.deprecate(stdAdmin, de.dataElementId(), "retired");
        assertThatThrownBy(() -> dataElementService.publish(stdAdmin, de.dataElementId()))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("已废弃");

        // 4. Approval list workspace & role filtering (must NEVER leak workspace_id=2 rows!)
        SysApprovalRequestEntity otherWsRow = new SysApprovalRequestEntity();
        otherWsRow.setTenantId(1L);
        otherWsRow.setWorkspaceId(2L);
        otherWsRow.setResourceType("PUBLISH_PLAN");
        otherWsRow.setResourceId("999");
        otherWsRow.setTitle("其他工作空间机密审批");
        otherWsRow.setStatus("PENDING");
        otherWsRow.setRequesterId("ws2-user");
        approvalMapper.insert(otherWsRow);

        assertThat(governanceService.listApprovals(tenantAdmin, 1L, null))
                .noneMatch(a -> "其他工作空间机密审批".equals(a.title()))
                .anyMatch(a -> a.id() == deApprB.id());
        assertThat(governanceService.listApprovals(stdAdmin, 1L, null))
                .noneMatch(a -> "其他工作空间机密审批".equals(a.title()))
                .allMatch(a -> List.of("WORD_ROOT", "CODE_SET", "DATA_ELEMENT", "CLASSIFICATION").contains(a.resourceType()));
        assertThat(governanceService.listApprovals(wsAdmin, 1L, null))
                .noneMatch(a -> "其他工作空间机密审批".equals(a.title()))
                .noneMatch(a -> a.id() == deApprB.id());

        // 4b. Target lock list MUST filter by active workspace (must NEVER leak workspace_id=2 locks!)
        PubPublishPlanEntity ws2Plan = new PubPublishPlanEntity();
        ws2Plan.setTenantId(1L);
        ws2Plan.setWorkspaceId(2L);
        ws2Plan.setPlanType("NORMAL");
        ws2Plan.setModelTableId(999999L);
        ws2Plan.setModelVersionNo(1);
        ws2Plan.setEnvironmentId(1L);
        ws2Plan.setEnvMappingVersion(1);
        ws2Plan.setBaseDeploymentRevision(0);
        ws2Plan.setPhysicalInstanceId(999999L);
        ws2Plan.setDatasourceId(999999L);
        ws2Plan.setCanonicalTargetKey("mysql://secret_ws2/secret_tbl");
        ws2Plan.setBaselineSnapshotId(1L);
        ws2Plan.setTargetSchemaHash("h");
        ws2Plan.setMaxDataRisk("SAFE");
        ws2Plan.setMaxRuntimeImpact("INSTANT");
        ws2Plan.setExecMode("AUTO");
        ws2Plan.setStatus("EXECUTION_UNKNOWN");
        ws2Plan.setCreatedBy("ws2-user");
        ws2Plan.setUpdatedBy("ws2-user");
        publishPlanMapper.insert(ws2Plan);

        PubTargetLockEntity ws2Lock = new PubTargetLockEntity();
        ws2Lock.setTenantId(1L);
        ws2Lock.setPhysicalInstanceId(999999L);
        ws2Lock.setCanonicalTargetKey("mysql://secret_ws2/secret_tbl");
        ws2Lock.setPublishPlanId(ws2Plan.getId());
        ws2Lock.setLockOwnerId("ws2-owner");
        ws2Lock.setLockState("QUARANTINED");
        ws2Lock.setLeaseExpireAt(java.time.LocalDateTime.now().plusMinutes(5));
        ws2Lock.setQuarantineReason("ws2 secret error");
        targetLockMapper.insert(ws2Lock);

        assertThat(autoExecuteService.listTargetLocks(1L))
                .noneMatch(l -> "mysql://secret_ws2/secret_tbl".equals(l.canonicalTargetKey()));

        // 5. Bootstrap admin creation requires explicit controlled password (never auto-generates & logs password)
        userMapper.delete(Wrappers.<IamUserEntity>lambdaQuery()
                .eq(IamUserEntity::getTenantId, 1L)
                .eq(IamUserEntity::getUsername, "admin"));
        org.springframework.mock.env.MockEnvironment devEnv = new org.springframework.mock.env.MockEnvironment();
        devEnv.setActiveProfiles("test");
        new AuthService(userMapper, sessionMapper, "", devEnv).seedDefaultAdmin();
        assertThat(userMapper.selectCount(Wrappers.<IamUserEntity>lambdaQuery()
                .eq(IamUserEntity::getTenantId, 1L)
                .eq(IamUserEntity::getUsername, "admin"))).isEqualTo(0L);

        new AuthService(userMapper, sessionMapper, "Controlled#Admin99", devEnv).seedDefaultAdmin();
        assertThat(authService.login("admin", "Controlled#Admin99").token()).isNotBlank();
    }

    @Test
    void workspaceOwnershipIsolationAndExportApprovalGateEnforced() {
        RequestContext admin = new RequestContext(1L, "ws-tester", RoleGuard.TENANT_ADMIN);

        // 1. Cross-workspace EXPORTED publish plan MUST NOT be readable or exportable from workspace 1
        PubPublishPlanEntity ws2ExportedPlan = new PubPublishPlanEntity();
        ws2ExportedPlan.setTenantId(1L);
        ws2ExportedPlan.setWorkspaceId(2L);
        ws2ExportedPlan.setPlanType("NORMAL");
        ws2ExportedPlan.setModelTableId(888888L);
        ws2ExportedPlan.setModelVersionNo(1);
        ws2ExportedPlan.setEnvironmentId(1L);
        ws2ExportedPlan.setEnvMappingVersion(1);
        ws2ExportedPlan.setBaseDeploymentRevision(0);
        ws2ExportedPlan.setPhysicalInstanceId(888888L);
        ws2ExportedPlan.setDatasourceId(888888L);
        ws2ExportedPlan.setCanonicalTargetKey("mysql://ws2_db/secret_tbl");
        ws2ExportedPlan.setBaselineSnapshotId(1L);
        ws2ExportedPlan.setTargetSchemaHash("h2");
        ws2ExportedPlan.setMaxDataRisk("SAFE");
        ws2ExportedPlan.setMaxRuntimeImpact("INSTANT");
        ws2ExportedPlan.setExecMode("EXPORT_MANUAL");
        ws2ExportedPlan.setStatus("EXPORTED");
        ws2ExportedPlan.setCreatedBy("ws2-user");
        ws2ExportedPlan.setUpdatedBy("ws2-user");
        publishPlanMapper.insert(ws2ExportedPlan);

        assertThatThrownBy(() -> publishService.getPublishPlan(1L, ws2ExportedPlan.getId()))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("not found");
        assertThatThrownBy(() -> publishService.exportPlansBatch(admin, List.of(ws2ExportedPlan.getId())))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("not found");

        // 2. Cross-workspace datasource secret MUST NOT be loadable from workspace 1
        EnvDatasourceEntity ws2Ds = new EnvDatasourceEntity();
        ws2Ds.setTenantId(1L);
        ws2Ds.setWorkspaceId(2L);
        ws2Ds.setPhysicalInstanceId(1L);
        ws2Ds.setName("ws2-secret-ds");
        ws2Ds.setHost("127.0.0.1");
        ws2Ds.setPort(3306);
        ws2Ds.setUsername("ws2_ro");
        ws2Ds.setEncryptedSecret("enc-secret");
        ws2Ds.setKeyVersion("v1");
        ws2Ds.setCreatedBy("ws2-user");
        ws2Ds.setUpdatedBy("ws2-user");
        datasourceMapper.insert(ws2Ds);

        assertThatThrownBy(() -> envService.loadDatasourceSecret(1L, ws2Ds.getId()))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("不存在");

        // 3. PENDING_APPROVAL plan in workspace 1 MUST be rejected by exportPlansBatch with 403
        PubPublishPlanEntity pendingPlan = new PubPublishPlanEntity();
        pendingPlan.setTenantId(1L);
        pendingPlan.setWorkspaceId(1L);
        pendingPlan.setPlanType("NORMAL");
        pendingPlan.setModelTableId(888889L);
        pendingPlan.setModelVersionNo(1);
        pendingPlan.setEnvironmentId(1L);
        pendingPlan.setEnvMappingVersion(1);
        pendingPlan.setBaseDeploymentRevision(0);
        pendingPlan.setPhysicalInstanceId(888889L);
        pendingPlan.setDatasourceId(888889L);
        pendingPlan.setCanonicalTargetKey("mysql://ws1_db/pending_tbl");
        pendingPlan.setBaselineSnapshotId(1L);
        pendingPlan.setTargetSchemaHash("h3");
        pendingPlan.setMaxDataRisk("SAFE");
        pendingPlan.setMaxRuntimeImpact("INSTANT");
        pendingPlan.setExecMode("EXPORT_MANUAL");
        pendingPlan.setStatus("PENDING_APPROVAL");
        pendingPlan.setCreatedBy("ws1-user");
        pendingPlan.setUpdatedBy("ws1-user");
        publishPlanMapper.insert(pendingPlan);

        assertThatThrownBy(() -> publishService.exportPlansBatch(admin, List.of(pendingPlan.getId())))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("审批");

        // 4. Atomic batch export: if a later plan fails validation, earlier READY plan MUST stay READY
        PubPublishPlanEntity readyPlan = new PubPublishPlanEntity();
        readyPlan.setTenantId(1L);
        readyPlan.setWorkspaceId(1L);
        readyPlan.setPlanType("NORMAL");
        readyPlan.setModelTableId(888890L);
        readyPlan.setModelVersionNo(1);
        readyPlan.setEnvironmentId(1L);
        readyPlan.setEnvMappingVersion(1);
        readyPlan.setBaseDeploymentRevision(0);
        readyPlan.setPhysicalInstanceId(888890L);
        readyPlan.setDatasourceId(888890L);
        readyPlan.setCanonicalTargetKey("mysql://ws1_db/ready_tbl");
        readyPlan.setBaselineSnapshotId(1L);
        readyPlan.setTargetSchemaHash("h4");
        readyPlan.setMaxDataRisk("SAFE");
        readyPlan.setMaxRuntimeImpact("INSTANT");
        readyPlan.setExecMode("EXPORT_MANUAL");
        readyPlan.setStatus("READY");
        readyPlan.setCreatedBy("ws1-user");
        readyPlan.setUpdatedBy("ws1-user");
        publishPlanMapper.insert(readyPlan);

        assertThatThrownBy(() -> publishService.exportPlansBatch(admin, List.of(readyPlan.getId(), pendingPlan.getId())))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("审批");
        assertThat(publishPlanMapper.selectById(readyPlan.getId()).getStatus()).isEqualTo("READY");

        // 5. Mixed batch [READY, CANCELLED, EXECUTION_UNKNOWN]: only READY transitions and is returned
        PubPublishPlanEntity cancelledPlan = new PubPublishPlanEntity();
        cancelledPlan.setTenantId(1L);
        cancelledPlan.setWorkspaceId(1L);
        cancelledPlan.setPlanType("NORMAL");
        cancelledPlan.setModelTableId(888891L);
        cancelledPlan.setModelVersionNo(1);
        cancelledPlan.setEnvironmentId(1L);
        cancelledPlan.setEnvMappingVersion(1);
        cancelledPlan.setBaseDeploymentRevision(0);
        cancelledPlan.setPhysicalInstanceId(888891L);
        cancelledPlan.setDatasourceId(888891L);
        cancelledPlan.setCanonicalTargetKey("mysql://ws1_db/cancelled_tbl");
        cancelledPlan.setBaselineSnapshotId(1L);
        cancelledPlan.setTargetSchemaHash("h5");
        cancelledPlan.setMaxDataRisk("SAFE");
        cancelledPlan.setMaxRuntimeImpact("INSTANT");
        cancelledPlan.setExecMode("EXPORT_MANUAL");
        cancelledPlan.setStatus("CANCELLED");
        cancelledPlan.setCreatedBy("ws1-user");
        cancelledPlan.setUpdatedBy("ws1-user");
        publishPlanMapper.insert(cancelledPlan);

        PubPublishPlanEntity unknownPlan = new PubPublishPlanEntity();
        unknownPlan.setTenantId(1L);
        unknownPlan.setWorkspaceId(1L);
        unknownPlan.setPlanType("NORMAL");
        unknownPlan.setModelTableId(888892L);
        unknownPlan.setModelVersionNo(1);
        unknownPlan.setEnvironmentId(1L);
        unknownPlan.setEnvMappingVersion(1);
        unknownPlan.setBaseDeploymentRevision(0);
        unknownPlan.setPhysicalInstanceId(888892L);
        unknownPlan.setDatasourceId(888892L);
        unknownPlan.setCanonicalTargetKey("mysql://ws1_db/unknown_tbl");
        unknownPlan.setBaselineSnapshotId(1L);
        unknownPlan.setTargetSchemaHash("h6");
        unknownPlan.setMaxDataRisk("SAFE");
        unknownPlan.setMaxRuntimeImpact("INSTANT");
        unknownPlan.setExecMode("AUTO");
        unknownPlan.setStatus("EXECUTION_UNKNOWN");
        unknownPlan.setCreatedBy("ws1-user");
        unknownPlan.setUpdatedBy("ws1-user");
        publishPlanMapper.insert(unknownPlan);

        var mixedExported = publishService.exportPlansBatch(admin,
                List.of(readyPlan.getId(), cancelledPlan.getId(), unknownPlan.getId()));
        assertThat(mixedExported).hasSize(1);
        assertThat(mixedExported.get(0).id()).isEqualTo(readyPlan.getId());
        assertThat(mixedExported.get(0).status()).isEqualTo("EXPORTED");

        // Pure CANCELLED / EXECUTION_UNKNOWN batch MUST be rejected
        assertThatThrownBy(() -> publishService.exportPlansBatch(admin,
                List.of(cancelledPlan.getId(), unknownPlan.getId())))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("不支持导出");

        // 6. Managed B-Tree DROP INDEX in a completed/exported plan is now permitted (secondary indexes are managed)
        PubPublishPlanEntity managedDropPlan = new PubPublishPlanEntity();
        managedDropPlan.setTenantId(1L);
        managedDropPlan.setWorkspaceId(1L);
        managedDropPlan.setPlanType("NORMAL");
        managedDropPlan.setModelTableId(888893L);
        managedDropPlan.setModelVersionNo(1);
        managedDropPlan.setEnvironmentId(1L);
        managedDropPlan.setEnvMappingVersion(1);
        managedDropPlan.setBaseDeploymentRevision(0);
        managedDropPlan.setPhysicalInstanceId(888893L);
        managedDropPlan.setDatasourceId(888893L);
        managedDropPlan.setCanonicalTargetKey("mysql://ws1_db/managed_drop_tbl");
        managedDropPlan.setBaselineSnapshotId(1L);
        managedDropPlan.setTargetSchemaHash("h7");
        managedDropPlan.setMaxDataRisk("NONE");
        managedDropPlan.setMaxRuntimeImpact("LOW");
        managedDropPlan.setExecMode("EXPORT_MANUAL");
        managedDropPlan.setStatus("SUCCEEDED");
        managedDropPlan.setCreatedBy("ws1-user");
        managedDropPlan.setUpdatedBy("ws1-user");
        publishPlanMapper.insert(managedDropPlan);

        PubPublishStatementEntity managedDropStmt = new PubPublishStatementEntity();
        managedDropStmt.setTenantId(1L);
        managedDropStmt.setPublishPlanId(managedDropPlan.getId());
        managedDropStmt.setSeqNo(1);
        managedDropStmt.setDdlSql("ALTER TABLE `ws1_db`.`managed_drop_tbl` DROP INDEX `idx_old`;");
        managedDropStmt.setDataRisk("NONE");
        managedDropStmt.setRuntimeImpact("LOW");
        managedDropStmt.setStatus("SUCCEEDED");
        publishStatementMapper.insert(managedDropStmt);

        var exportedDrop = publishService.exportPlansBatch(admin, List.of(managedDropPlan.getId()));
        assertThat(exportedDrop).singleElement()
                .satisfies(p -> assertThat(p.statements().get(0).ddlSql()).contains("DROP INDEX `idx_old`"));
    }

    @Test
    void managedBTreeSecondaryIndexesWorkEndToEndAcrossDraftSnapshotDdlAndValidation() {
        RequestContext admin = new RequestContext(1L, "idx-admin", RoleGuard.TENANT_ADMIN);
        ModelColumnInput pk = new ModelColumnInput(1, "id", "主键", "bigint", null, null,
                false, false, true, false, "NONE", null, false, "", "主键", null, null, null, "");
        ModelColumnInput userId = new ModelColumnInput(2, "user_id", "用户ID", "bigint", null, null,
                false, false, false, false, "NONE", null, false, "", "用户ID", null, null, null, "");
        ModelColumnInput bizNo = new ModelColumnInput(3, "biz_no", "业务号", "varchar", 128, null,
                false, false, false, false, "NONE", null, false, "", "业务号", null, null, null, "");
        ModelColumnInput statusCol = new ModelColumnInput(4, "status", "状态", "varchar", 32, null,
                false, true, false, false, "NONE", null, false, "", "状态", null, null, null, "");

        List<ModelIndexInput> v1Indexes = List.of(
                new ModelIndexInput(1, "uk_biz_no", true, List.of(new ModelIndexColumnInput("biz_no", 64)), "业务号唯一"),
                new ModelIndexInput(2, "idx_user_status", false,
                        List.of(new ModelIndexColumnInput("user_id", null), new ModelIndexColumnInput("status", null)), "组合索引")
        );

        // Validation blocks non-existent column, reserved "primary", and duplicate names
        assertThatThrownBy(() -> modelingService.createModelTable(admin, 1L, null, 1L,
                "dw_idx", "ods_bad_idx", "错索引", "NORMAL", "", "", List.of(pk, userId),
                List.of(new ModelIndexInput(1, "idx_ghost", false, List.of(new ModelIndexColumnInput("missing_col", null)), ""))))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("不存在的字段");
        assertThatThrownBy(() -> modelingService.createModelTable(admin, 1L, null, 1L,
                "dw_idx", "ods_bad_idx2", "错索引2", "NORMAL", "", "", List.of(pk, userId),
                List.of(new ModelIndexInput(1, "PRIMARY", false, List.of(new ModelIndexColumnInput("user_id", null)), ""))))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("primary");

        // Create & publish v1 with two B-Tree indexes
        var draft = modelingService.createModelTable(admin, 1L, null, 1L,
                "dw_idx", "ods_idx_order", "索引测试表", "NORMAL", "", "订单表",
                List.of(pk, userId, bizNo, statusCol), v1Indexes);
        assertThat(draft.indexes()).hasSize(2);

        var v1 = modelingService.publishVersion(admin, draft.modelTableId());
        assertThat(v1.indexes()).hasSize(2);
        var ddlV1 = modelingService.previewCreateDdl(1L, draft.modelTableId(), 1);
        assertThat(ddlV1.ddlSql()).contains("UNIQUE KEY `uk_biz_no` (`biz_no`(64))");
        assertThat(ddlV1.ddlSql()).contains("KEY `idx_user_status` (`user_id`, `status`)");

        // Update draft indexes (drop uk_biz_no, keep idx_user_status, add idx_status) -> DDL_CHANGE v2
        var curDraft = modelingService.getDraft(1L, draft.modelTableId());
        List<ModelIndexInput> v2Indexes = List.of(
                new ModelIndexInput(1, "idx_user_status", false,
                        List.of(new ModelIndexColumnInput("user_id", null), new ModelIndexColumnInput("status", null)), "组合索引"),
                new ModelIndexInput(2, "idx_status", false, List.of(new ModelIndexColumnInput("status", null)), "状态查询")
        );
        modelingService.saveDraft(admin, draft.modelTableId(), curDraft.subjectAreaId(), curDraft.layerId(),
                curDraft.tableName(), curDraft.cnName(), curDraft.tableType(), curDraft.bizDescription(),
                curDraft.dbComment(), curDraft.lockVersion(), curDraft.columns(), v2Indexes);
        assertThat(modelingService.hasUnpublishedChanges(1L, draft.modelTableId())).isTrue();

        var v2 = modelingService.publishVersion(admin, draft.modelTableId());
        assertThat(v2.changeType()).isEqualTo("DDL_CHANGE");
        assertThat(v2.canonicalSchemaHash()).isNotEqualTo(v1.canonicalSchemaHash());
        // Historical v1 snapshot MUST remain immutable with original 2 indexes
        assertThat(modelingService.getVersion(1L, draft.modelTableId(), 1).indexes())
                .extracting(ModelIndexInput::indexName).containsExactly("uk_biz_no", "idx_user_status");
        assertThat(v2.indexes())
                .extracting(ModelIndexInput::indexName).containsExactly("idx_user_status", "idx_status");
    }

    @Test
    void specFixesVarcharUpgradeCommentChangeTypeMetadataAdvanceAndApprovalWithdrawalWorkEndToEnd() {
        RequestContext admin = new RequestContext(1L, "spec-tester", RoleGuard.TENANT_ADMIN);

        // 1. Embedded varchar(50) widens to varchar(128) cleanly on STRICT layer (id=2 DWD)
        var deDraft = dataElementService.createDataElement(admin, "DE_SPEC_VC",
                new DataElementDraftCommand(null, "渠道编码", "channel_code", "STRING", 50, null,
                        true, null, null, null, null, "v1"));
        dataElementService.publish(admin, deDraft.dataElementId());

        ModelColumnInput pk = new ModelColumnInput(1, "id", "主键", "bigint", null, null,
                false, false, true, false, "NONE", null, false, "", "主键", null, null, null, "");
        ModelColumnInput vcCol = new ModelColumnInput(2, "channel_code", "渠道编码", "varchar(50)", 50, null,
                false, true, false, false, "NONE", null, false, "", "旧列注释", deDraft.dataElementId(), 1, null, "");
        var tbl = modelingService.createModelTable(admin, 1L, null, 2L,
                "dw_spec", "dwd_spec_fix", "规格测试表", "FACT", "", "表注释", List.of(pk, vcCol));
        var v1 = modelingService.publishVersion(admin, tbl.modelTableId());
        assertThat(v1.versionNo()).isEqualTo(1);

        // 1b. Widen DataElement v1(50) -> v2(128) and batchUpgrade -> updates physicalType to varchar(128) & publishes cleanly
        dataElementService.saveDraft(admin, deDraft.dataElementId(),
                new DataElementDraftCommand(null, "渠道编码", "channel_code", "STRING", 128, null,
                        true, null, null, null, null, "widen"), deDraft.lockVersion());
        dataElementService.publish(admin, deDraft.dataElementId());
        standardUpgradeService.batchUpgrade(admin, deDraft.dataElementId(), List.of(tbl.modelTableId()));
        var afterWiden = modelingService.getDraft(1L, tbl.modelTableId()).columns().get(1);
        assertThat(afterWiden.physicalType()).isEqualTo("varchar(128)");
        assertThat(afterWiden.lengthVal()).isEqualTo(128);
        var v2 = modelingService.publishVersion(admin, tbl.modelTableId());
        assertThat(v2.changeType()).isEqualTo("DDL_CHANGE");

        // 2. Column dbComment-only edit MUST be DDL_CHANGE (not METADATA_ONLY)
        var d2 = modelingService.getDraft(1L, tbl.modelTableId());
        ModelColumnInput commentChangedCol = new ModelColumnInput(2, "channel_code", "渠道编码", "varchar(128)", 128, null,
                false, true, false, false, "NONE", null, false, "", "新列物理注释", deDraft.dataElementId(), 2, null, "");
        modelingService.saveDraft(admin, tbl.modelTableId(), d2.subjectAreaId(), d2.layerId(),
                d2.tableName(), d2.cnName(), d2.tableType(), d2.bizDescription(), d2.dbComment(),
                d2.lockVersion(), List.of(pk, commentChangedCol));
        var v3 = modelingService.publishVersion(admin, tbl.modelTableId());
        assertThat(v3.changeType()).isEqualTo("DDL_CHANGE");

        // 3. Lossless DataElement upgrade (cnName only) auto-publishes a METADATA_ONLY version v4!
        var deDraft2 = dataElementService.getDraft(1L, deDraft.dataElementId());
        dataElementService.saveDraft(admin, deDraft.dataElementId(),
                new DataElementDraftCommand(null, "渠道编码(新)", "channel_code", "STRING", 128, null,
                        true, null, null, null, null, "lossless metadata"), deDraft2.lockVersion());
        dataElementService.publish(admin, deDraft.dataElementId());
        standardUpgradeService.batchUpgrade(admin, deDraft.dataElementId(), List.of(tbl.modelTableId()));
        var versions = modelingService.listVersions(1L, tbl.modelTableId());
        assertThat(versions.get(0).versionNo()).isEqualTo(4);
        assertThat(versions.get(0).changeType()).isEqualTo("METADATA_ONLY");

        // 4. Advance METADATA_ONLY deployment pointer without DDL (preserving lastPublishPlanId)
        java.net.URI uri = java.net.URI.create(datasourceUrl.substring("jdbc:".length()));
        String schema = uri.getPath().substring(1);
        var ds = envService.createMysqlDatasource(admin, 1L, "spec-ds", uri.getHost(),
                uri.getPort() < 0 ? 3306 : uri.getPort(), datasourceUser, datasourcePassword);
        var map = envService.upsertDbMapping(admin, 1L, 1L, "MYSQL", "dw_spec", ds.id(), schema);
        assertThat(deploymentPointerService.tryAdvancePointer(
                1L, tbl.modelTableId(), 1L, 0, map.mappingVersion(), 3, v3.canonicalSchemaHash(), 7777L)).isTrue();
        var advanced = publishService.advanceMetadataOnlyDeployment(admin, 1L, tbl.modelTableId(), 4, 1L);
        assertThat(advanced.deployedVersionNo()).isEqualTo(4);
        assertThat(advanced.deploymentRevision()).isEqualTo(2);
        assertThat(advanced.lastPublishPlanId()).isEqualTo(7777L);

        // 5. Approval withdrawal transitions PENDING -> CANCELLED and bound plan PENDING_APPROVAL -> CANCELLED;
        //    EXPORTED plan cannot be cancelled directly; DIRECT_EXEC skips PENDING_APPROVAL cleanly
        var planA = publishService.createPublishPlan(admin, 1L, tbl.modelTableId(), 4, 1L);
        var apprA = governanceService.createApproval(admin, 1L, "PUBLISH_PLAN", String.valueOf(planA.id()), "撤回测试");
        assertThat(publishService.getPublishPlan(1L, planA.id()).status()).isEqualTo("PENDING_APPROVAL");
        var withdrawn = governanceService.withdrawApproval(admin, apprA.id(), "需求变更撤回");
        assertThat(withdrawn.status()).isEqualTo("CANCELLED");
        assertThat(publishService.getPublishPlan(1L, planA.id()).status()).isEqualTo("CANCELLED");

        // EXPORTED cannot be cancelled directly
        var planB = publishService.createPublishPlan(admin, 1L, tbl.modelTableId(), 4, 1L);
        publishService.exportPlan(admin, planB.id());
        assertThatThrownBy(() -> autoExecuteService.cancelPlan(admin, planB.id()))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("不允许撤销");

        // DIRECT_EXEC commitBatch under requirePublishApproval skips PENDING_APPROVAL instead of failing
        envService.updateApprovalConfig(admin, 1L, new ApprovalConfigView(true, false, false, false));
        var directRes = autoExecuteService.commitBatch(admin, 1L, 1L,
                List.of(new BatchPlanItemInput(tbl.modelTableId(), 4)), "DIRECT_EXEC", "门禁直连测试", false);
        assertThat(directRes.execItems()).singleElement().satisfies(item -> {
            assertThat(item.outcome()).isEqualTo("SKIPPED");
            assertThat(item.message()).contains("待审批");
        });
    }

    @Test
    void sharedBatchApprovalCancelMetadataMonotonicityLosslessPhysicalGuardAndRbacParityEnforced() {
        RequestContext admin = new RequestContext(1L, "guard-admin", RoleGuard.TENANT_ADMIN);
        RequestContext stdAdmin = new RequestContext(1L, "guard-std", RoleGuard.STANDARD_ADMIN);

        // 1. Two-plan batch bound to a shared PUBLISH_BATCH approval:
        //    single-plan cancel MUST be rejected (cannot strand sibling plan B);
        //    cancelBatch MUST atomically withdraw the shared approval & cancel BOTH plans!
        ModelColumnInput pk = new ModelColumnInput(1, "id", "主键", "bigint", null, null,
                false, false, true, false, "NONE", null, false, "", "主键", null, null, null, "");
        var tA = modelingService.createModelTable(admin, 1L, null, 1L,
                "dw_share", "ods_share_a", "共享审批A", "NORMAL", "", "", List.of(pk));
        var tB = modelingService.createModelTable(admin, 1L, null, 1L,
                "dw_share", "ods_share_b", "共享审批B", "NORMAL", "", "", List.of(pk));
        modelingService.publishVersion(admin, tA.modelTableId());
        modelingService.publishVersion(admin, tB.modelTableId());

        java.net.URI uri = java.net.URI.create(datasourceUrl.substring("jdbc:".length()));
        String schema = uri.getPath().substring(1);
        var ds = envService.createMysqlDatasource(admin, 1L, "share-ds", uri.getHost(),
                uri.getPort() < 0 ? 3306 : uri.getPort(), datasourceUser, datasourcePassword);
        var map = envService.upsertDbMapping(admin, 1L, 1L, "MYSQL", "dw_share", ds.id(), schema);

        var batchOut = publishService.createBatchAndPlans(admin, 1L, 1L,
                List.of(new BatchPlanItemInput(tA.modelTableId(), 1), new BatchPlanItemInput(tB.modelTableId(), 1)),
                "EXPORT_MANUAL", "双单批次审批测试", false);
        long planAId = batchOut.createdPlans().get(0).id();
        long planBId = batchOut.createdPlans().get(1).id();

        var sharedAppr = governanceService.createApproval(admin, 1L, "PUBLISH_BATCH",
                String.valueOf(batchOut.batchId()), "双单共享批次审批");
        assertThat(publishService.getPublishPlan(1L, planAId).status()).isEqualTo("PENDING_APPROVAL");
        assertThat(publishService.getPublishPlan(1L, planBId).status()).isEqualTo("PENDING_APPROVAL");

        // Single-plan cancel MUST fail so plan B is never stranded!
        assertThatThrownBy(() -> autoExecuteService.cancelPlan(admin, planAId))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("共享批次审批");
        assertThat(publishService.getPublishPlan(1L, planAId).status()).isEqualTo("PENDING_APPROVAL");
        assertThat(publishService.getPublishPlan(1L, planBId).status()).isEqualTo("PENDING_APPROVAL");
        assertThat(governanceService.findApprovalStatus(1L, sharedAppr.id())).isEqualTo("PENDING");

        // Whole-batch cancel withdraws shared approval and cancels BOTH A and B cleanly
        var cancelBatchRes = autoExecuteService.cancelBatch(admin, batchOut.batchId());
        assertThat(cancelBatchRes.succeededCount()).isEqualTo(2);
        assertThat(governanceService.findApprovalStatus(1L, sharedAppr.id())).isEqualTo("CANCELLED");
        assertThat(publishService.getPublishPlan(1L, planAId).status()).isEqualTo("CANCELLED");
        assertThat(publishService.getPublishPlan(1L, planBId).status()).isEqualTo("CANCELLED");

        // 2. METADATA_ONLY advance MUST reject rollback to older version AND be idempotent on same-version retry
        var dA1 = modelingService.getDraft(1L, tA.modelTableId());
        modelingService.saveDraft(admin, tA.modelTableId(), dA1.subjectAreaId(), dA1.layerId(),
                dA1.tableName(), "共享审批A-元v2", dA1.tableType(), "说明v2", dA1.dbComment(), dA1.lockVersion(), dA1.columns());
        var v2Meta = modelingService.publishVersion(admin, tA.modelTableId());
        assertThat(v2Meta.changeType()).isEqualTo("METADATA_ONLY");

        var dA2 = modelingService.getDraft(1L, tA.modelTableId());
        modelingService.saveDraft(admin, tA.modelTableId(), dA2.subjectAreaId(), dA2.layerId(),
                dA2.tableName(), "共享审批A-元v3", dA2.tableType(), "说明v3", dA2.dbComment(), dA2.lockVersion(), dA2.columns());
        var v3Meta = modelingService.publishVersion(admin, tA.modelTableId());
        assertThat(v3Meta.changeType()).isEqualTo("METADATA_ONLY");

        // Seed environment deployment at v2 (revision=1), advance to v3 (revision=2)
        assertThat(deploymentPointerService.tryAdvancePointer(
                1L, tA.modelTableId(), 1L, 0, map.mappingVersion(), 2, v2Meta.canonicalSchemaHash(), 8888L)).isTrue();
        var advV3 = publishService.advanceMetadataOnlyDeployment(admin, 1L, tA.modelTableId(), 3, 1L);
        assertThat(advV3.deployedVersionNo()).isEqualTo(3);
        assertThat(advV3.deploymentRevision()).isEqualTo(2);

        // Retrying v3 MUST be idempotent (deploymentRevision MUST stay 2!)
        var retryV3 = publishService.advanceMetadataOnlyDeployment(admin, 1L, tA.modelTableId(), 3, 1L);
        assertThat(retryV3.deployedVersionNo()).isEqualTo(3);
        assertThat(retryV3.deploymentRevision()).isEqualTo(2);

        // Passing older METADATA_ONLY version v2 MUST be rejected (no rollback!)
        assertThatThrownBy(() -> publishService.advanceMetadataOnlyDeployment(admin, 1L, tA.modelTableId(), 2, 1L))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("older than deployed version");
        assertThat(deploymentPointerService.load(1L, tA.modelTableId(), 1L).deployedVersionNo()).isEqualTo(3);
        assertThat(deploymentPointerService.load(1L, tA.modelTableId(), 1L).deploymentRevision()).isEqualTo(2);

        // 3. WARN-layer table with varchar(20) bound to STRING(50) DataElement:
        //    lossless upgrade MUST NOT widen column to 50 and MUST auto-publish METADATA_ONLY (not DDL_CHANGE)
        var deDraft = dataElementService.createDataElement(admin, "DE_WARN_LOSSLESS",
                new DataElementDraftCommand(null, "短码", "short_code", "STRING", 50, null,
                        true, null, null, null, null, "v1"));
        dataElementService.publish(admin, deDraft.dataElementId());

        ModelColumnInput narrowCol = new ModelColumnInput(2, "short_code", "短码", "varchar(20)", 20, null,
                false, true, false, false, "NONE", null, false, "", "短码", deDraft.dataElementId(), 1, null, "");
        var warnTbl = modelingService.createModelTable(admin, 1L, null, 1L,
                "dw_share", "ods_warn_narrow", "窄字段表", "NORMAL", "", "", List.of(pk, narrowCol));
        modelingService.publishVersion(admin, warnTbl.modelTableId());

        // Publish lossless v2 of DataElement (cnName only)
        dataElementService.saveDraft(admin, deDraft.dataElementId(),
                new DataElementDraftCommand(null, "短码(修订)", "short_code", "STRING", 50, null,
                        true, null, null, null, null, "desc only"), deDraft.lockVersion());
        dataElementService.publish(admin, deDraft.dataElementId());

        standardUpgradeService.batchUpgrade(admin, deDraft.dataElementId(), List.of(warnTbl.modelTableId()));
        var warnDraftAfterV2 = modelingService.getDraft(1L, warnTbl.modelTableId()).columns().get(1);
        assertThat(warnDraftAfterV2.dataElementVersion()).isEqualTo(2);
        assertThat(warnDraftAfterV2.lengthVal()).isEqualTo(20);
        assertThat(warnDraftAfterV2.physicalType()).isEqualTo("varchar(20)");
        var warnV2 = modelingService.listVersions(1L, warnTbl.modelTableId()).get(0);
        assertThat(warnV2.versionNo()).isEqualTo(2);
        assertThat(warnV2.changeType()).isEqualTo("METADATA_ONLY");

        // 4. STANDARD_ADMIN running lossless batchUpgrade updates draft ONLY (MUST NOT auto-publish model version)
        var deDraft2 = dataElementService.getDraft(1L, deDraft.dataElementId());
        dataElementService.saveDraft(admin, deDraft.dataElementId(),
                new DataElementDraftCommand(null, "短码(修订2)", "short_code", "STRING", 50, null,
                        true, null, null, null, null, "desc only 2"), deDraft2.lockVersion());
        dataElementService.publish(admin, deDraft.dataElementId());

        standardUpgradeService.batchUpgrade(stdAdmin, deDraft.dataElementId(), List.of(warnTbl.modelTableId()));
        assertThat(modelingService.getDraft(1L, warnTbl.modelTableId()).columns().get(1).dataElementVersion()).isEqualTo(3);
        assertThat(modelingService.listVersions(1L, warnTbl.modelTableId()).get(0).versionNo()).isEqualTo(2);

        // Direct publishVersion by STANDARD_ADMIN MUST also be rejected with 403
        assertThatThrownBy(() -> modelingService.publishVersion(stdAdmin, warnTbl.modelTableId()))
                .isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).getStatus())
                .isEqualTo(org.springframework.http.HttpStatus.FORBIDDEN);
    }
}
