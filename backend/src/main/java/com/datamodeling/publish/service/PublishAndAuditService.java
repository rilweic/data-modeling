package com.datamodeling.publish.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.engine.mysql.Mysql8Dialect;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector.IntrospectResult;
import com.datamodeling.engine.spi.CanonicalTableSchema;
import com.datamodeling.engine.spi.EngineDialect.DdlStatement;
import com.datamodeling.engine.spi.EngineDialect.DiffPlan;
import com.datamodeling.engine.spi.EngineDialect.IntrospectState;
import com.datamodeling.iam.service.EnvironmentService;
import com.datamodeling.iam.service.EnvironmentService.DatasourceWithSecret;
import com.datamodeling.iam.service.EnvironmentService.DbMappingView;
import com.datamodeling.iam.service.EnvironmentService.EnvironmentView;
import com.datamodeling.iam.service.GovernanceAndUserService;
import com.datamodeling.modeling.service.ModelingService;
import com.datamodeling.modeling.service.ModelingService.ModelTableIdentity;
import com.datamodeling.modeling.service.ModelingService.ModelVersionSnapshot;
import com.datamodeling.publish.domain.PublishStateMachine;
import com.datamodeling.publish.domain.PublishStateMachine.*;
import com.datamodeling.publish.mapper.PubBatchMapper;
import com.datamodeling.publish.mapper.PubEnvDeploymentMapper;
import com.datamodeling.publish.mapper.PubLiveSnapshotMapper;
import com.datamodeling.publish.mapper.PubPublishPlanMapper;
import com.datamodeling.publish.mapper.PubPublishStatementMapper;
import com.datamodeling.publish.mapper.PubTargetLockMapper;
import com.datamodeling.publish.model.entity.PubBatchEntity;
import com.datamodeling.publish.model.entity.PubEnvDeploymentEntity;
import com.datamodeling.publish.model.entity.PubLiveSnapshotEntity;
import com.datamodeling.publish.model.entity.PubPublishPlanEntity;
import com.datamodeling.publish.model.entity.PubPublishStatementEntity;
import com.datamodeling.publish.model.entity.PubTargetLockEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class PublishAndAuditService {

    private static final Logger log = LoggerFactory.getLogger(PublishAndAuditService.class);

    private final PubBatchMapper batchMapper;
    private final PubPublishPlanMapper publishPlanMapper;
    private final PubPublishStatementMapper publishStatementMapper;
    private final PubLiveSnapshotMapper liveSnapshotMapper;
    private final PubEnvDeploymentMapper envDeploymentMapper;
    private final PubTargetLockMapper targetLockMapper;
    private final ModelingService modelingService;
    private final EnvironmentService envService;
    private final GovernanceAndUserService governanceService;
    private final Mysql8Dialect mysql8Dialect;
    private final Mysql8JdbcIntrospector introspector;
    private final DeploymentPointerService deploymentPointerService;
    private final AuditAndOutboxWriter auditWriter;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate verifyTransaction;
    private final TransactionTemplate createItemTransaction;
    private final PublishStateMachine stateMachine = new PublishStateMachine();

    public PublishAndAuditService(
            PubBatchMapper batchMapper,
            PubPublishPlanMapper publishPlanMapper,
            PubPublishStatementMapper publishStatementMapper,
            PubLiveSnapshotMapper liveSnapshotMapper,
            PubEnvDeploymentMapper envDeploymentMapper,
            PubTargetLockMapper targetLockMapper,
            ModelingService modelingService,
            EnvironmentService envService,
            GovernanceAndUserService governanceService,
            Mysql8Dialect mysql8Dialect,
            Mysql8JdbcIntrospector introspector,
            DeploymentPointerService deploymentPointerService,
            AuditAndOutboxWriter auditWriter,
            ObjectMapper objectMapper,
            PlatformTransactionManager transactionManager
    ) {
        this.batchMapper = batchMapper;
        this.publishPlanMapper = publishPlanMapper;
        this.publishStatementMapper = publishStatementMapper;
        this.liveSnapshotMapper = liveSnapshotMapper;
        this.envDeploymentMapper = envDeploymentMapper;
        this.targetLockMapper = targetLockMapper;
        this.modelingService = modelingService;
        this.envService = envService;
        this.governanceService = governanceService;
        this.mysql8Dialect = mysql8Dialect;
        this.introspector = introspector;
        this.deploymentPointerService = deploymentPointerService;
        this.auditWriter = auditWriter;
        this.objectMapper = objectMapper;
        this.verifyTransaction = new TransactionTemplate(transactionManager);
        this.createItemTransaction = new TransactionTemplate(transactionManager);
        this.createItemTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    public record PublishStatementView(int seqNo, String ddlSql, String dataRisk, String runtimeImpact, String status) {}

    public record PublishPlanView(
            long id,
            String planType,
            Long parentPlanId,
            long modelTableId,
            String tableName,
            int modelVersionNo,
            long environmentId,
            String envCode,
            String canonicalTargetKey,
            String maxDataRisk,
            String maxRuntimeImpact,
            String execMode,
            String status,
            LocalDateTime createdAt,
            List<PublishStatementView> statements
    ) {}

    public record ComplianceReportView(
            long id,
            long modelTableId,
            String tableName,
            long environmentId,
            String envCode,
            BigDecimal complianceScore,
            boolean namingOk,
            int versionDriftCount,
            String schemaDriftStatus,
            String detailJson,
            LocalDateTime auditedAt
    ) {}

    public record EnvDeploymentView(
            long modelTableId,
            long environmentId,
            String envCode,
            int deployedVersionNo,
            int deploymentRevision,
            Long lastPublishPlanId,
            LocalDateTime deployedAt
    ) {}

    public record BatchAuditResult(
            int totalTables,
            int succeededCount,
            int failedCount,
            List<ComplianceReportView> reports,
            List<String> errors
    ) {}

    public record BatchPlanItemInput(long modelTableId, Integer modelVersionNo) {}

    public record BatchCreatePlanResult(
            int totalRequested,
            int createdCount,
            int skippedNoDiffCount,
            int failedCount,
            List<PublishPlanView> createdPlans,
            List<String> skippedTables,
            List<String> errors
    ) {}

    public record BatchActionItemResult(long planId, String tableName, String outcome, String message) {}

    public record BatchPlanActionResult(
            int totalRequested,
            int succeededCount,
            int skippedCount,
            int failedCount,
            List<BatchActionItemResult> items
    ) {}

    public record MaterializePreviewItem(
            long modelTableId,
            String tableName,
            String cnName,
            int modelVersionNo,
            Integer deployedVersionNo,
            String canonicalTargetKey,
            String status, // HAS_CHANGES / NO_CHANGES / ERROR
            String maxDataRisk,
            String maxRuntimeImpact,
            boolean highRisk,
            String message,
            List<PublishStatementView> statements
    ) {}

    public record MaterializePreviewResult(
            long environmentId,
            String envCode,
            String envName,
            String controlMode,
            int totalRequested,
            int hasChangeCount,
            int noChangeCount,
            int errorCount,
            int highRiskCount,
            int safeCount,
            List<MaterializePreviewItem> items
    ) {}

    public record PublishBatchView(
            long id,
            String batchNo,
            long environmentId,
            String envCode,
            String envName,
            String controlMode,
            String execMode,
            String remark,
            String overallStatus,
            int totalPlans,
            int approvalCount,
            int executingCount,
            int succeededCount,
            int pendingVerifyCount,
            int failedCount,
            int cancelledCount,
            String createdBy,
            LocalDateTime createdAt,
            List<PublishPlanView> plans
    ) {}

    public record BatchCreationOutput(
            Long batchId,
            List<PublishPlanView> createdPlans,
            List<String> skippedTables,
            List<String> errors
    ) {}

    public record CommitBatchResult(
            PublishBatchView batch,
            int totalRequested,
            int createdCount,
            int skippedNoDiffCount,
            int failedCount,
            List<String> skippedTables,
            List<String> errors,
            List<BatchActionItemResult> execItems
    ) {}

    public EnvironmentView getEnvironment(long tenantId, long environmentId) {
        return envService.getEnvironment(tenantId, environmentId);
    }

    /**
     * Pure read-only dry-run preview: introspects live MySQL schema and calculates diff/DDL/risk
     * WITHOUT inserting any pub_batch, pub_publish_plan, or pub_live_snapshot records.
     */
    public MaterializePreviewResult previewMaterialize(
            RequestContext ctx, long workspaceId, long environmentId, List<BatchPlanItemInput> items
    ) {
        EnvironmentView env = envService.getEnvironment(ctx.tenantId(), environmentId);
        if (items == null || items.isEmpty()) {
            return new MaterializePreviewResult(
                    env.id(), env.envCode(), env.envName(), env.controlMode(),
                    0, 0, 0, 0, 0, 0, List.of());
        }
        var tableMap = modelingService.listModelTables(ctx.tenantId(), workspaceId).stream()
                .collect(Collectors.toMap(ModelingService.ModelTableSummary::id, t -> t));
        boolean approvalRequired = isApprovalRequiredByPolicy(ctx.tenantId(), workspaceId, env.envCode(), env.controlMode());
        var mappings = envService.listDbMappings(ctx.tenantId(), workspaceId);
        var deployMap = listDeployments(ctx.tenantId(), workspaceId).stream()
                .filter(d -> d.environmentId() == environmentId)
                .collect(Collectors.toMap(EnvDeploymentView::modelTableId, d -> d, (a, b) -> a));

        List<MaterializePreviewItem> out = new ArrayList<>();
        int hasChange = 0, noChange = 0, errCnt = 0, highRiskCnt = 0, safeCnt = 0;

        for (BatchPlanItemInput item : items) {
            var tbl = tableMap.get(item.modelTableId());
            if (tbl == null) {
                errCnt++;
                out.add(new MaterializePreviewItem(
                        item.modelTableId(), "#" + item.modelTableId(), "", 0, null, null,
                        "ERROR", "SAFE", "INSTANT", false, "模型表不存在", List.of()));
                continue;
            }
            var dep = deployMap.get(tbl.id());
            Integer depVer = dep == null ? null : dep.deployedVersionNo();
            int verNo = (item.modelVersionNo() != null && item.modelVersionNo() > 0)
                    ? item.modelVersionNo()
                    : tbl.latestPublishedVersion();
            if (verNo <= 0) {
                errCnt++;
                out.add(new MaterializePreviewItem(
                        tbl.id(), tbl.tableName(), tbl.cnName(), 0, depVer, null,
                        "ERROR", "SAFE", "INSTANT", false, "该表尚未定版快照，请先定版后再物化", List.of()));
                continue;
            }
            try {
                ModelVersionSnapshot ver = modelingService.getVersion(ctx.tenantId(), workspaceId, tbl.id(), verNo);
                if (!"MYSQL".equalsIgnoreCase(ver.engineType())) {
                    errCnt++;
                    out.add(new MaterializePreviewItem(
                            tbl.id(), tbl.tableName(), tbl.cnName(), verNo, depVer, null,
                            "ERROR", "SAFE", "INSTANT", false,
                            "当前仅支持 MySQL 8.0 真实采集与物化，引擎 [" + ver.engineType() + "] 暂未接入", List.of()));
                    continue;
                }
                DbMappingView mapping = mappings.stream()
                        .filter(m -> m.environmentId() == environmentId && m.engineType().equalsIgnoreCase(ver.engineType())
                                && m.logicalDbName().equals(ver.logicalDbName()))
                        .findFirst()
                        .orElse(null);
                if (mapping == null) {
                    errCnt++;
                    out.add(new MaterializePreviewItem(
                            tbl.id(), tbl.tableName(), tbl.cnName(), verNo, depVer, null,
                            "ERROR", "SAFE", "INSTANT", false,
                            "环境 [" + env.envCode() + "] 未配置逻辑库 [" + ver.logicalDbName() + "] 的物理库映射，请先到「数据源与环境」配置",
                            List.of()));
                    continue;
                }
                DatasourceWithSecret ds = envService.loadDatasourceSecret(ctx.tenantId(), workspaceId, mapping.datasourceId());
                String targetKey = mysql8Dialect.normalizeTargetKey(
                        mapping.physicalSchema(), null, ver.tableName(), ds.caseSensitivityMode());

                IntrospectResult live = introspector.introspectTable(
                        ds.host(), ds.port(), ds.username(), ds.password(),
                        mapping.physicalSchema(), ver.tableName(), ds.caseSensitivityMode());
                if (live.state() == IntrospectState.INTROSPECTION_UNKNOWN) {
                    errCnt++;
                    out.add(new MaterializePreviewItem(
                            tbl.id(), tbl.tableName(), tbl.cnName(), verNo, depVer, targetKey,
                            "ERROR", "SAFE", "INSTANT", false,
                            "无法连接或采集目标库表结构：" + live.errorMessage(), List.of()));
                    continue;
                }

                ensureNoUnmanagedIndexes(live);
                CanonicalTableSchema targetSchema = modelingService.toCanonicalSchema(
                        ver.tableName(), ver.dbComment(), ver.columns(), ver.indexes());
                DiffPlan diff = mysql8Dialect.planDiff(mapping.physicalSchema(), live.schema(), targetSchema);
                if (diff.statements().isEmpty()) {
                    noChange++;
                    out.add(new MaterializePreviewItem(
                            tbl.id(), tbl.tableName(), tbl.cnName(), verNo, depVer, targetKey,
                            "NO_CHANGES", "SAFE", "INSTANT", false,
                            "线上物理表结构与设计 v" + verNo + " 完全一致，无需变更", List.of()));
                    continue;
                }

                boolean highRisk = "BREAKING".equals(diff.maxDataRisk().name())
                        || "HIGH_LOCK_OR_REBUILD".equals(diff.maxRuntimeImpact().name());
                hasChange++;
                if (highRisk) highRiskCnt++;
                else safeCnt++;

                List<PublishStatementView> stmtViews = diff.statements().stream()
                        .map(s -> new PublishStatementView(s.seqNo(), approvalRequired ? "" : s.ddlSql(), s.dataRisk().name(), s.runtimeImpact().name(), "PREVIEW"))
                        .toList();

                out.add(new MaterializePreviewItem(
                        tbl.id(), tbl.tableName(), tbl.cnName(), verNo, depVer, targetKey,
                        "HAS_CHANGES", diff.maxDataRisk().name(), diff.maxRuntimeImpact().name(), highRisk,
                        live.state() == IntrospectState.TARGET_NOT_EXISTS ? "目标库尚未建表，将新建物理表" : "检测到结构差异，共 " + stmtViews.size() + " 条变更语句",
                        stmtViews));
            } catch (Exception ex) {
                errCnt++;
                out.add(new MaterializePreviewItem(
                        tbl.id(), tbl.tableName(), tbl.cnName(), verNo, depVer, null,
                        "ERROR", "SAFE", "INSTANT", false,
                        ex.getMessage() != null ? ex.getMessage() : "采集预览失败", List.of()));
            }
        }

        return new MaterializePreviewResult(
                env.id(), env.envCode(), env.envName(), env.controlMode(),
                items.size(), hasChange, noChange, errCnt, highRiskCnt, safeCnt, out);
    }

    @Transactional
    public PublishPlanView createPublishPlan(RequestContext ctx, long workspaceId, long modelTableId,
                                             int modelVersionNo, long environmentId) {
        return createPublishPlanInternal(ctx, workspaceId, modelTableId, modelVersionNo, environmentId, false, null, "EXPORT_MANUAL")
                .orElseThrow();
    }

    /**
     * Generates an explicit ROLLBACK publish plan targeting a historical published version older than
     * the environment's currently deployed version. Performs live JDBC introspection OUTSIDE any DB transaction.
     */
    public PublishPlanView createRollbackPlan(
            RequestContext ctx, long workspaceId, long modelTableId,
            int targetModelVersionNo, long environmentId, String reason
    ) {
        EnvironmentView env = envService.getEnvironment(ctx.tenantId(), environmentId);
        if (env.workspaceId() != workspaceId) {
            throw new DomainException(HttpStatus.NOT_FOUND, "逻辑环境不属于当前工作空间: " + environmentId);
        }
        boolean isControlled = !EnvironmentService.MODE_DIRECT.equalsIgnoreCase(env.controlMode());
        if (isControlled || "PROD".equalsIgnoreCase(env.envCode())) {
            RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        } else {
            RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        }

        modelingService.requireTableInWorkspace(ctx.tenantId(), workspaceId, modelTableId);
        EnvDeploymentState currentDeploy = deploymentPointerService.load(ctx.tenantId(), modelTableId, environmentId);
        if (currentDeploy == null) {
            throw new DomainException(HttpStatus.CONFLICT, "目标环境 [" + env.envCode() + "] 尚未部署该模型表，无法发起版本回滚");
        }
        if (targetModelVersionNo <= 0 || targetModelVersionNo >= currentDeploy.deployedVersionNo()) {
            throw new DomainException(HttpStatus.BAD_REQUEST,
                    "回滚目标版本 v" + targetModelVersionNo + " 必须低于当前环境已部署版本 v" + currentDeploy.deployedVersionNo());
        }

        ModelVersionSnapshot ver = modelingService.getVersion(ctx.tenantId(), workspaceId, modelTableId, targetModelVersionNo);
        if (!"MYSQL".equalsIgnoreCase(ver.engineType())) {
            throw new DomainException(HttpStatus.NOT_IMPLEMENTED,
                    "当前版本仅支持 MySQL 8.0 的显式回滚发布单，引擎 [" + ver.engineType() + "] 暂未接入");
        }
        DbMappingView mapping = envService.listDbMappings(ctx.tenantId(), workspaceId).stream()
                .filter(m -> m.environmentId() == environmentId && m.engineType().equalsIgnoreCase(ver.engineType())
                        && m.logicalDbName().equals(ver.logicalDbName()))
                .findFirst()
                .orElseThrow(() -> new DomainException(HttpStatus.BAD_REQUEST,
                        "当前环境未配置逻辑库 [" + ver.logicalDbName() + "] 的物理数据源映射"));

        DatasourceWithSecret ds = envService.loadDatasourceSecret(ctx.tenantId(), workspaceId, mapping.datasourceId());
        String targetKey = mysql8Dialect.normalizeTargetKey(mapping.physicalSchema(), null, ver.tableName(), ds.caseSensitivityMode());
        requireNoActiveOrQuarantinedLock(ctx.tenantId(), ds.physicalInstanceId(), targetKey);

        // Remote JDBC introspection strictly OUTSIDE DB transaction
        IntrospectResult live = introspector.introspectTable(
                ds.host(), ds.port(), ds.username(), ds.password(),
                mapping.physicalSchema(), ver.tableName(), ds.caseSensitivityMode());
        if (live.state() == IntrospectState.INTROSPECTION_UNKNOWN) {
            throw new DomainException(HttpStatus.BAD_GATEWAY,
                    "无法采集目标表结构 (INTROSPECTION_UNKNOWN)，已阻断生成回滚发布单：" + live.errorMessage());
        }
        ensureNoUnmanagedIndexes(live);

        CanonicalTableSchema targetSchema = modelingService.toCanonicalSchema(
                ver.tableName(), ver.dbComment(), ver.columns(), ver.indexes());
        DiffPlan diff = mysql8Dialect.planDiff(mapping.physicalSchema(), live.schema(), targetSchema);
        if (diff.statements().isEmpty()) {
            throw new DomainException(HttpStatus.CONFLICT,
                    "线上物理表结构已与目标历史版本 v" + targetModelVersionNo + " 一致，无需生成回滚 DDL 发布单");
        }

        boolean approvalRequired = isApprovalRequiredByPolicy(ctx.tenantId(), workspaceId, env.envCode(), env.controlMode());
        String initialStatus = approvalRequired ? PublishStatus.PENDING_APPROVAL.name() : PublishStatus.READY.name();
        String batchRemark = "显式回滚：v" + currentDeploy.deployedVersionNo() + " → v" + targetModelVersionNo
                + (reason != null && !reason.isBlank() ? "（" + reason.trim() + "）" : "");

        return verifyTransaction.execute(tx -> {
            modelingService.claimOrVerifyTargetOwner(ctx, ds.physicalInstanceId(), targetKey, modelTableId, environmentId);
            long snapshotId = saveLiveSnapshot(ctx.tenantId(), ds.physicalInstanceId(), ds.id(), targetKey, live);
            EnvDeploymentState latestDeploy = deploymentPointerService.load(ctx.tenantId(), modelTableId, environmentId);
            int baseRev = latestDeploy == null ? 0 : latestDeploy.deploymentRevision();

            long batchId = insertSinglePlanBatch(ctx.tenantId(), workspaceId, environmentId, "RBK", "EXPORT_MANUAL", batchRemark, ctx.actorId());
            long planId = insertPlanAndStatements(
                    ctx, workspaceId, batchId, null, "ROLLBACK", modelTableId, targetModelVersionNo,
                    environmentId, mapping.mappingVersion(), baseRev, ds.physicalInstanceId(), ds.id(),
                    targetKey, snapshotId, live.schemaHash(), ver.canonicalSchemaHash(), diff,
                    "EXPORT_MANUAL", initialStatus);

            auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "CREATE_ROLLBACK_PLAN",
                    "PUBLISH_PLAN", String.valueOf(planId),
                    "v" + currentDeploy.deployedVersionNo(), targetKey + " v" + targetModelVersionNo, batchRemark);
            return getPublishPlan(ctx.tenantId(), workspaceId, planId);
        });
    }

    /**
     * Creates a continuation / recovery publish plan linked via parent_plan_id after an interrupted
     * PARTIAL_FAILED or EXECUTION_UNKNOWN plan, once any target lock / quarantine has been cleared.
     * Re-introspects live MySQL OUTSIDE DB transaction so only remaining delta statements are planned.
     */
    public PublishPlanView createContinuationPlan(RequestContext ctx, long parentPlanId) {
        long activeWsId = ctx.workspaceId();
        PubPublishPlanEntity parent = publishPlanMapper.selectOne(Wrappers.<PubPublishPlanEntity>lambdaQuery()
                .eq(PubPublishPlanEntity::getTenantId, ctx.tenantId())
                .eq(PubPublishPlanEntity::getWorkspaceId, activeWsId)
                .eq(PubPublishPlanEntity::getId, parentPlanId)
                .last("LIMIT 1"));
        if (parent == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "原发布单不存在或不属于当前工作空间: " + parentPlanId);
        }

        EnvironmentView env = envService.getEnvironment(ctx.tenantId(), parent.getEnvironmentId());
        boolean isControlled = !EnvironmentService.MODE_DIRECT.equalsIgnoreCase(env.controlMode());
        if (isControlled || "PROD".equalsIgnoreCase(env.envCode())) {
            RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        } else {
            RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        }

        String parentStatus = parent.getStatus();
        if (!PublishStatus.PARTIAL_FAILED.name().equals(parentStatus)
                && !PublishStatus.EXECUTION_UNKNOWN.name().equals(parentStatus)) {
            throw new DomainException(HttpStatus.CONFLICT,
                    "仅 PARTIAL_FAILED 或 EXECUTION_UNKNOWN 状态的中断发布单支持生成续单，当前状态：" + parentStatus);
        }

        // Fail-closed: MUST ensure target lock / quarantine is completely cleared before generating continuation plan
        requireNoActiveOrQuarantinedLock(ctx.tenantId(), parent.getPhysicalInstanceId(), parent.getCanonicalTargetKey());

        long workspaceId = parent.getWorkspaceId();
        long modelTableId = parent.getModelTableId();
        int targetVersionNo = parent.getModelVersionNo();
        long environmentId = parent.getEnvironmentId();

        ModelVersionSnapshot ver = modelingService.getVersion(ctx.tenantId(), workspaceId, modelTableId, targetVersionNo);
        DbMappingView mapping = envService.listDbMappings(ctx.tenantId(), workspaceId).stream()
                .filter(m -> m.environmentId() == environmentId && m.engineType().equalsIgnoreCase(ver.engineType())
                        && m.logicalDbName().equals(ver.logicalDbName()))
                .findFirst()
                .orElseThrow(() -> new DomainException(HttpStatus.BAD_REQUEST,
                        "当前环境未配置逻辑库 [" + ver.logicalDbName() + "] 的物理数据源映射"));

        DatasourceWithSecret ds = envService.loadDatasourceSecret(ctx.tenantId(), workspaceId, mapping.datasourceId());
        String targetKey = mysql8Dialect.normalizeTargetKey(mapping.physicalSchema(), null, ver.tableName(), ds.caseSensitivityMode());
        if (!Objects.equals(targetKey, parent.getCanonicalTargetKey()) || ds.physicalInstanceId() != parent.getPhysicalInstanceId()) {
            requireNoActiveOrQuarantinedLock(ctx.tenantId(), ds.physicalInstanceId(), targetKey);
        }

        // Fresh live introspection OUTSIDE DB transaction so already-applied DDL statements are NOT repeated
        IntrospectResult live = introspector.introspectTable(
                ds.host(), ds.port(), ds.username(), ds.password(),
                mapping.physicalSchema(), ver.tableName(), ds.caseSensitivityMode());
        if (live.state() == IntrospectState.INTROSPECTION_UNKNOWN) {
            throw new DomainException(HttpStatus.BAD_GATEWAY,
                    "无法重新采集目标表结构 (INTROSPECTION_UNKNOWN)，已阻断生成续单：" + live.errorMessage());
        }
        ensureNoUnmanagedIndexes(live);

        CanonicalTableSchema targetSchema = modelingService.toCanonicalSchema(
                ver.tableName(), ver.dbComment(), ver.columns(), ver.indexes());
        DiffPlan diff = mysql8Dialect.planDiff(mapping.physicalSchema(), live.schema(), targetSchema);
        if (diff.statements().isEmpty()) {
            throw new DomainException(HttpStatus.CONFLICT,
                    "重新采集发现目标物理表已与目标版本 v" + targetVersionNo + " 完全一致，无需继续执行剩余 DDL");
        }

        boolean approvalRequired = isApprovalRequiredByPolicy(ctx.tenantId(), workspaceId, env.envCode(), env.controlMode());
        String initialStatus = approvalRequired ? PublishStatus.PENDING_APPROVAL.name() : PublishStatus.READY.name();
        String planType = parent.getPlanType() != null && !parent.getPlanType().isBlank() ? parent.getPlanType() : "NORMAL";
        String execMode = parent.getExecMode() != null && !parent.getExecMode().isBlank() ? parent.getExecMode() : "EXPORT_MANUAL";
        String batchRemark = "中断续单（继承自单 #" + parentPlanId + "，目标 v" + targetVersionNo + "）";

        return verifyTransaction.execute(tx -> {
            modelingService.claimOrVerifyTargetOwner(ctx, ds.physicalInstanceId(), targetKey, modelTableId, environmentId);
            long snapshotId = saveLiveSnapshot(ctx.tenantId(), ds.physicalInstanceId(), ds.id(), targetKey, live);
            EnvDeploymentState latestDeploy = deploymentPointerService.load(ctx.tenantId(), modelTableId, environmentId);
            int baseRev = latestDeploy == null ? 0 : latestDeploy.deploymentRevision();

            long batchId = insertSinglePlanBatch(ctx.tenantId(), workspaceId, environmentId, "CNT", execMode, batchRemark, ctx.actorId());
            long newPlanId = insertPlanAndStatements(
                    ctx, workspaceId, batchId, parentPlanId, planType, modelTableId, targetVersionNo,
                    environmentId, mapping.mappingVersion(), baseRev, ds.physicalInstanceId(), ds.id(),
                    targetKey, snapshotId, live.schemaHash(), ver.canonicalSchemaHash(), diff,
                    execMode, initialStatus);

            auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "CREATE_CONTINUATION_PLAN",
                    "PUBLISH_PLAN", String.valueOf(newPlanId),
                    "parent:#" + parentPlanId, targetKey + " v" + targetVersionNo, batchRemark);
            return getPublishPlan(ctx.tenantId(), workspaceId, newPlanId);
        });
    }

    private void requireNoActiveOrQuarantinedLock(long tenantId, long physicalInstanceId, String targetKey) {
        Long activeLocks = targetLockMapper.selectCount(Wrappers.<PubTargetLockEntity>lambdaQuery()
                .eq(PubTargetLockEntity::getTenantId, tenantId)
                .eq(PubTargetLockEntity::getPhysicalInstanceId, physicalInstanceId)
                .eq(PubTargetLockEntity::getCanonicalTargetKey, targetKey));
        if (activeLocks != null && activeLocks > 0L) {
            throw new DomainException(HttpStatus.CONFLICT,
                    "目标表 [" + targetKey + "] 仍存在执行锁或 QUARANTINED 隔离锁，请先在「物化记录」完成人工核查并解除隔离后再操作");
        }
    }

    private long insertSinglePlanBatch(long tenantId, long workspaceId, long environmentId,
                                       String prefix, String execMode, String remark, String actorId) {
        String tempBatchNo = prefix + "-TMP-" + UUID.randomUUID().toString().substring(0, 8);
        PubBatchEntity batchEntity = new PubBatchEntity();
        batchEntity.setTenantId(tenantId);
        batchEntity.setWorkspaceId(workspaceId);
        batchEntity.setBatchNo(tempBatchNo);
        batchEntity.setEnvironmentId(environmentId);
        batchEntity.setExecMode(execMode);
        batchEntity.setRemark(remark);
        batchEntity.setCreatedBy(actorId);
        batchEntity.setUpdatedBy(actorId);
        batchMapper.insert(batchEntity);

        long batchId = batchEntity.getId();
        String finalBatchNo = prefix + "-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"))
                + "-" + String.format("%04d", batchId);
        batchMapper.update(null, Wrappers.<PubBatchEntity>lambdaUpdate()
                .set(PubBatchEntity::getBatchNo, finalBatchNo)
                .eq(PubBatchEntity::getId, batchId));
        return batchId;
    }

    private long insertPlanAndStatements(
            RequestContext ctx, long workspaceId, Long batchId, Long parentPlanId, String planType,
            long modelTableId, int modelVersionNo, long environmentId, int mappingVersion, int baseRevision,
            long physicalInstanceId, long datasourceId, String targetKey, long snapshotId,
            String baselineHash, String targetHash, DiffPlan diff, String execMode, String initialStatus
    ) {
        PubPublishPlanEntity planEntity = new PubPublishPlanEntity();
        planEntity.setTenantId(ctx.tenantId());
        planEntity.setWorkspaceId(workspaceId);
        planEntity.setBatchId(batchId);
        planEntity.setParentPlanId(parentPlanId);
        planEntity.setPlanType(planType);
        planEntity.setModelTableId(modelTableId);
        planEntity.setModelVersionNo(modelVersionNo);
        planEntity.setEnvironmentId(environmentId);
        planEntity.setEnvMappingVersion(mappingVersion);
        planEntity.setBaseDeploymentRevision(baseRevision);
        planEntity.setPhysicalInstanceId(physicalInstanceId);
        planEntity.setDatasourceId(datasourceId);
        planEntity.setCanonicalTargetKey(targetKey);
        planEntity.setBaselineSnapshotId(snapshotId);
        planEntity.setBaselineSchemaHash(baselineHash);
        planEntity.setTargetSchemaHash(targetHash);
        planEntity.setMaxDataRisk(diff.maxDataRisk().name());
        planEntity.setMaxRuntimeImpact(diff.maxRuntimeImpact().name());
        planEntity.setExecMode(execMode != null ? execMode : "EXPORT_MANUAL");
        planEntity.setStatus(initialStatus);
        planEntity.setCreatedBy(ctx.actorId());
        planEntity.setUpdatedBy(ctx.actorId());
        publishPlanMapper.insert(planEntity);

        long planId = planEntity.getId();
        for (DdlStatement stmt : diff.statements()) {
            PubPublishStatementEntity st = new PubPublishStatementEntity();
            st.setTenantId(ctx.tenantId());
            st.setPublishPlanId(planId);
            st.setSeqNo(stmt.seqNo());
            st.setDdlSql(stmt.ddlSql());
            st.setDataRisk(stmt.dataRisk().name());
            st.setRuntimeImpact(stmt.runtimeImpact().name());
            st.setStatus("PENDING");
            publishStatementMapper.insert(st);
        }
        return planId;
    }

    private Optional<PublishPlanView> createPublishPlanInternal(
            RequestContext ctx, long workspaceId, long modelTableId,
            int modelVersionNo, long environmentId, boolean skipIfNoDiff,
            Long batchId, String execMode
    ) {
        modelingService.requireTableInWorkspace(ctx.tenantId(), workspaceId, modelTableId);
        ModelVersionSnapshot ver = modelingService.getVersion(ctx.tenantId(), workspaceId, modelTableId, modelVersionNo);
        if (!"MYSQL".equalsIgnoreCase(ver.engineType())) {
            throw new DomainException(HttpStatus.NOT_IMPLEMENTED,
                    "当前版本仅开放 MySQL 8.0 的真实采集与物化闭环，引擎 [" + ver.engineType() + "] 尚未接入端到端物化");
        }
        DbMappingView mapping = envService.listDbMappings(ctx.tenantId(), workspaceId).stream()
                .filter(m -> m.environmentId() == environmentId && m.engineType().equalsIgnoreCase(ver.engineType())
                        && m.logicalDbName().equals(ver.logicalDbName()))
                .findFirst()
                .orElseThrow(() -> new DomainException(HttpStatus.BAD_REQUEST,
                        "当前环境未配置逻辑库 [" + ver.logicalDbName() + "] 的物理数据源映射，请先到「数据源与环境」配置"));

        DatasourceWithSecret ds = envService.loadDatasourceSecret(ctx.tenantId(), workspaceId, mapping.datasourceId());
        String targetKey = mysql8Dialect.normalizeTargetKey(mapping.physicalSchema(), null, ver.tableName(), ds.caseSensitivityMode());

        // Single-owner check on physical target via ModelingService
        modelingService.claimOrVerifyTargetOwner(ctx, ds.physicalInstanceId(), targetKey, modelTableId, environmentId);

        // Live MySQL 8.0 introspection
        IntrospectResult live = introspector.introspectTable(
                ds.host(), ds.port(), ds.username(), ds.password(),
                mapping.physicalSchema(), ver.tableName(), ds.caseSensitivityMode());
        long snapshotId = saveLiveSnapshot(ctx.tenantId(), ds.physicalInstanceId(), ds.id(), targetKey, live);

        if (live.state() == IntrospectState.INTROSPECTION_UNKNOWN) {
            throw new DomainException(HttpStatus.BAD_GATEWAY,
                    "无法采集目标表结构 (INTROSPECTION_UNKNOWN)，已阻断生成物化单：" + live.errorMessage());
        }

        ensureNoUnmanagedIndexes(live);
        CanonicalTableSchema targetSchema = modelingService.toCanonicalSchema(
                ver.tableName(), ver.dbComment(), ver.columns(), ver.indexes());
        DiffPlan diff = mysql8Dialect.planDiff(mapping.physicalSchema(), live.schema(), targetSchema);

        if (skipIfNoDiff && diff.statements().isEmpty()) {
            return Optional.empty();
        }

        EnvDeploymentState currentDeploy = deploymentPointerService.load(ctx.tenantId(), modelTableId, environmentId);
        int baseRevision = currentDeploy == null ? 0 : currentDeploy.deploymentRevision();

        EnvironmentView env = envService.getEnvironment(ctx.tenantId(), environmentId);
        boolean approvalRequired = isApprovalRequiredByPolicy(ctx.tenantId(), workspaceId, env.envCode(), env.controlMode());
        String initialStatus = approvalRequired ? "PENDING_APPROVAL" : "READY";

        PubPublishPlanEntity planEntity = new PubPublishPlanEntity();
        planEntity.setTenantId(ctx.tenantId());
        planEntity.setWorkspaceId(workspaceId);
        planEntity.setBatchId(batchId);
        planEntity.setPlanType("NORMAL");
        planEntity.setModelTableId(modelTableId);
        planEntity.setModelVersionNo(modelVersionNo);
        planEntity.setEnvironmentId(environmentId);
        planEntity.setEnvMappingVersion(mapping.mappingVersion());
        planEntity.setBaseDeploymentRevision(baseRevision);
        planEntity.setPhysicalInstanceId(ds.physicalInstanceId());
        planEntity.setDatasourceId(ds.id());
        planEntity.setCanonicalTargetKey(targetKey);
        planEntity.setBaselineSnapshotId(snapshotId);
        planEntity.setBaselineSchemaHash(live.schemaHash());
        planEntity.setTargetSchemaHash(ver.canonicalSchemaHash());
        planEntity.setMaxDataRisk(diff.maxDataRisk().name());
        planEntity.setMaxRuntimeImpact(diff.maxRuntimeImpact().name());
        planEntity.setExecMode(execMode != null ? execMode : "EXPORT_MANUAL");
        planEntity.setStatus(initialStatus);
        planEntity.setCreatedBy(ctx.actorId());
        planEntity.setUpdatedBy(ctx.actorId());
        publishPlanMapper.insert(planEntity);

        long planId = planEntity.getId();
        for (DdlStatement stmt : diff.statements()) {
            PubPublishStatementEntity st = new PubPublishStatementEntity();
            st.setTenantId(ctx.tenantId());
            st.setPublishPlanId(planId);
            st.setSeqNo(stmt.seqNo());
            st.setDdlSql(stmt.ddlSql());
            st.setDataRisk(stmt.dataRisk().name());
            st.setRuntimeImpact(stmt.runtimeImpact().name());
            st.setStatus("PENDING");
            publishStatementMapper.insert(st);
        }

        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "CREATE_PUBLISH_PLAN",
                "PUBLISH_PLAN", String.valueOf(planId), null, targetKey + " v" + modelVersionNo, null);
        return Optional.of(getPublishPlan(ctx.tenantId(), workspaceId, planId));
    }

    static void ensureNoUnmanagedIndexes(IntrospectResult live) {
        if (live == null) return;
        if (live.unmanagedIndexes() != null && !live.unmanagedIndexes().isEmpty()) {
            throw new DomainException(HttpStatus.CONFLICT,
                    "目标表存在非受管索引（" + String.join("、", live.unmanagedIndexes())
                            + "），已阻止生成可能连带破坏索引的物化单");
        }
    }

    private record ItemCreationSummary(
            List<PublishPlanView> created,
            List<String> skippedTables,
            List<String> errors
    ) {}

    private ItemCreationSummary createPlansForItems(
            RequestContext ctx, long workspaceId, long environmentId,
            List<BatchPlanItemInput> items, boolean skipIfNoDiff,
            Long batchId, String execMode, boolean exportImmediately
    ) {
        var tableMap = modelingService.listModelTables(ctx.tenantId(), workspaceId).stream()
                .collect(Collectors.toMap(ModelingService.ModelTableSummary::id, t -> t));

        List<PublishPlanView> created = new ArrayList<>();
        List<String> skippedTables = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        for (BatchPlanItemInput item : items) {
            var tbl = tableMap.get(item.modelTableId());
            String tName = tbl != null ? tbl.tableName() : ("#" + item.modelTableId());
            if (tbl == null) {
                errors.add(tName + ": 模型表不存在");
                continue;
            }
            int verNo = (item.modelVersionNo() != null && item.modelVersionNo() > 0)
                    ? item.modelVersionNo()
                    : tbl.latestPublishedVersion();
            if (verNo <= 0) {
                errors.add(tName + ": 尚未定版快照，无法物化");
                continue;
            }
            try {
                Optional<PublishPlanView> plan = createBatchItem(ctx, workspaceId, item.modelTableId(),
                        verNo, environmentId, skipIfNoDiff, batchId, execMode, exportImmediately);
                if (plan.isPresent()) {
                    created.add(plan.get());
                } else {
                    skippedTables.add(tName + " (v" + verNo + " 线上已一致)");
                }
            } catch (Exception ex) {
                errors.add(tName + ": " + (ex.getMessage() != null ? ex.getMessage() : "生成物化单失败"));
            }
        }
        return new ItemCreationSummary(created, skippedTables, errors);
    }

    public BatchCreationOutput createBatchAndPlans(
            RequestContext ctx, long workspaceId, long environmentId,
            List<BatchPlanItemInput> items, String execMode, String remark, boolean exportImmediately
    ) {
        if (items == null || items.isEmpty()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "请至少选择一张已定版模型表");
        }

        // Create batch row first so plans attach to it; delete if 0 plans created
        String tempBatchNo = "MAT-TMP-" + UUID.randomUUID().toString().substring(0, 8);
        PubBatchEntity batchEntity = new PubBatchEntity();
        batchEntity.setTenantId(ctx.tenantId());
        batchEntity.setWorkspaceId(workspaceId);
        batchEntity.setBatchNo(tempBatchNo);
        batchEntity.setEnvironmentId(environmentId);
        batchEntity.setExecMode(execMode);
        batchEntity.setRemark(remark == null || remark.isBlank() ? null : remark.trim());
        batchEntity.setCreatedBy(ctx.actorId());
        batchEntity.setUpdatedBy(ctx.actorId());
        batchMapper.insert(batchEntity);

        long batchId = batchEntity.getId();
        String finalBatchNo = "MAT-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"))
                + "-" + String.format("%04d", batchId);
        batchMapper.update(null, Wrappers.<PubBatchEntity>lambdaUpdate()
                .set(PubBatchEntity::getBatchNo, finalBatchNo)
                .eq(PubBatchEntity::getId, batchId));

        ItemCreationSummary summary = createPlansForItems(
                ctx, workspaceId, environmentId, items, true, batchId, execMode, exportImmediately);

        if (summary.created().isEmpty()) {
            batchMapper.deleteById(batchId);
            return new BatchCreationOutput(null, List.of(), summary.skippedTables(), summary.errors());
        }

        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "CREATE_PUBLISH_BATCH",
                "PUBLISH_BATCH", String.valueOf(batchId), null, finalBatchNo + " (" + summary.created().size() + " tables)", remark);
        return new BatchCreationOutput(batchId, summary.created(), summary.skippedTables(), summary.errors());
    }

    public List<PublishBatchView> listBatches(long tenantId, long workspaceId) {
        Map<Long, EnvironmentView> envMap = envService.listEnvironments(tenantId, workspaceId).stream()
                .collect(Collectors.toMap(EnvironmentView::id, e -> e));
        Map<Long, String> tableNames = modelingService.listTableNamesInWorkspace(tenantId, workspaceId);

        List<PubBatchEntity> batchRows = batchMapper.selectList(Wrappers.<PubBatchEntity>lambdaQuery()
                .eq(PubBatchEntity::getTenantId, tenantId)
                .eq(PubBatchEntity::getWorkspaceId, workspaceId)
                .orderByDesc(PubBatchEntity::getId));

        List<PubPublishPlanEntity> planEntities = publishPlanMapper.selectList(Wrappers.<PubPublishPlanEntity>lambdaQuery()
                .eq(PubPublishPlanEntity::getTenantId, tenantId)
                .eq(PubPublishPlanEntity::getWorkspaceId, workspaceId)
                .orderByDesc(PubPublishPlanEntity::getId));

        Map<Long, List<PublishStatementView>> statementsByPlan = loadStatementsByPlanIds(
                tenantId, planEntities.stream().map(PubPublishPlanEntity::getId).toList(), false);

        Map<Long, List<PublishPlanView>> byBatch = new LinkedHashMap<>();
        List<PublishBatchView> out = new ArrayList<>();

        for (PubPublishPlanEntity pe : planEntities) {
            PublishPlanView pv = toPublishPlanView(pe, tableNames, envMap, statementsByPlan.getOrDefault(pe.getId(), List.of()));
            if (pe.getBatchId() != null) {
                byBatch.computeIfAbsent(pe.getBatchId(), k -> new ArrayList<>()).add(pv);
            } else {
                // Legacy plan created before V5 pub_batch -> present cleanly as single-plan batch
                EnvironmentView env = envMap.get(pv.environmentId());
                out.add(buildBatchView(
                        -pv.id(), "#" + pv.id(), pv.environmentId(),
                        env != null ? env.envCode() : pv.envCode(),
                        env != null ? env.envName() : pv.envCode(),
                        env != null ? env.controlMode() : EnvironmentService.MODE_DIRECT,
                        pv.execMode(), null, pe.getCreatedBy(), pv.createdAt(), List.of(pv)));
            }
        }

        for (PubBatchEntity br : batchRows) {
            List<PublishPlanView> plans = byBatch.getOrDefault(br.getId(), List.of());
            if (plans.isEmpty()) continue;
            EnvironmentView env = envMap.get(br.getEnvironmentId());
            out.add(buildBatchView(
                    br.getId(), br.getBatchNo(), br.getEnvironmentId(),
                    env != null ? env.envCode() : plans.get(0).envCode(),
                    env != null ? env.envName() : plans.get(0).envCode(),
                    env != null ? env.controlMode() : EnvironmentService.MODE_DIRECT,
                    br.getExecMode(), br.getRemark(), br.getCreatedBy(), br.getCreatedAt(), plans));
        }

        out.sort(Comparator.comparing(PublishBatchView::createdAt, Comparator.nullsLast(Comparator.reverseOrder())));
        return out;
    }

    public PublishBatchView getBatch(long tenantId, long batchId) {
        return getBatch(tenantId, RoleGuard.DEFAULT_WORKSPACE_ID, batchId, null);
    }

    PublishBatchView getBatch(long tenantId, long batchId, List<PublishPlanView> createdPlans) {
        return getBatch(tenantId, RoleGuard.DEFAULT_WORKSPACE_ID, batchId, createdPlans);
    }

    PublishBatchView getBatch(long tenantId, long workspaceId, long batchId, List<PublishPlanView> createdPlans) {
        if (batchId < 0) {
            PublishPlanView pv = getPublishPlan(tenantId, workspaceId, -batchId);
            EnvironmentView env = envService.getEnvironment(tenantId, workspaceId, pv.environmentId());
            PubPublishPlanEntity meta = publishPlanMapper.selectOne(Wrappers.<PubPublishPlanEntity>lambdaQuery()
                    .select(PubPublishPlanEntity::getCreatedBy)
                    .eq(PubPublishPlanEntity::getTenantId, tenantId)
                    .eq(PubPublishPlanEntity::getWorkspaceId, workspaceId)
                    .eq(PubPublishPlanEntity::getId, pv.id())
                    .last("LIMIT 1"));
            String createdBy = meta == null ? null : meta.getCreatedBy();
            return buildBatchView(
                    -pv.id(), "#" + pv.id(), pv.environmentId(), env.envCode(), env.envName(), env.controlMode(),
                    pv.execMode(), null, createdBy, pv.createdAt(), List.of(pv));
        }
        PubBatchEntity br = batchMapper.selectOne(Wrappers.<PubBatchEntity>lambdaQuery()
                .eq(PubBatchEntity::getTenantId, tenantId)
                .eq(PubBatchEntity::getWorkspaceId, workspaceId)
                .eq(PubBatchEntity::getId, batchId)
                .last("LIMIT 1"));
        if (br == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "物化批次不存在或不属于当前工作空间: " + batchId);
        }
        EnvironmentView env = envService.getEnvironment(tenantId, workspaceId, br.getEnvironmentId());
        Map<Long, String> tableNames = modelingService.listTableNamesInWorkspace(tenantId, workspaceId);
        Map<Long, EnvironmentView> envMap = Map.of(env.id(), env);
        List<PublishPlanView> plans;
        if (createdPlans != null) {
            plans = createdPlans;
        } else {
            List<PubPublishPlanEntity> batchPlanEntities = publishPlanMapper.selectList(Wrappers.<PubPublishPlanEntity>lambdaQuery()
                    .eq(PubPublishPlanEntity::getTenantId, tenantId)
                    .eq(PubPublishPlanEntity::getWorkspaceId, workspaceId)
                    .eq(PubPublishPlanEntity::getBatchId, batchId)
                    .orderByAsc(PubPublishPlanEntity::getId));
            Map<Long, List<PublishStatementView>> stmtMap = loadStatementsByPlanIds(
                    tenantId, batchPlanEntities.stream().map(PubPublishPlanEntity::getId).toList(), false);
            plans = batchPlanEntities.stream()
                    .map(pe -> toPublishPlanView(pe, tableNames, envMap, stmtMap.getOrDefault(pe.getId(), List.of())))
                    .toList();
        }
        return buildBatchView(
                batchId, br.getBatchNo(), br.getEnvironmentId(), env.envCode(), env.envName(), env.controlMode(),
                br.getExecMode(), br.getRemark(), br.getCreatedBy(), br.getCreatedAt(), plans);
    }

    public List<Long> listPlanIdsInBatch(long tenantId, long batchId) {
        return listPlanIdsInBatch(tenantId, RoleGuard.DEFAULT_WORKSPACE_ID, batchId);
    }

    public List<Long> listPlanIdsInBatch(long tenantId, long workspaceId, long batchId) {
        if (batchId < 0) {
            return List.of(-batchId);
        }
        return publishPlanMapper.selectList(Wrappers.<PubPublishPlanEntity>lambdaQuery()
                .select(PubPublishPlanEntity::getId)
                .eq(PubPublishPlanEntity::getTenantId, tenantId)
                .eq(PubPublishPlanEntity::getWorkspaceId, workspaceId)
                .eq(PubPublishPlanEntity::getBatchId, batchId)
                .orderByAsc(PubPublishPlanEntity::getId))
                .stream()
                .map(PubPublishPlanEntity::getId)
                .toList();
    }

    private PublishBatchView buildBatchView(
            long id, String batchNo, long envId, String envCode, String envName, String controlMode,
            String execMode, String remark, String createdBy, LocalDateTime createdAt, List<PublishPlanView> plans
    ) {
        int approval = 0, executing = 0, ok = 0, pendingVerify = 0, ready = 0, failed = 0, cancelled = 0;
        for (PublishPlanView p : plans) {
            PublishStatus ps = parsePublishStatus(p.status());
            if (ps == PublishStatus.SUCCEEDED || ps == PublishStatus.VERIFIED_SUCCEEDED || ps == PublishStatus.VERIFIED_STALE) {
                ok++;
            } else if (ps == PublishStatus.EXPORTED) {
                pendingVerify++;
            } else if (ps == PublishStatus.EXECUTING) {
                executing++;
            } else if (ps == PublishStatus.PENDING_APPROVAL || "NEEDS_APPROVAL".equals(p.status())) {
                approval++;
            } else if (ps == PublishStatus.READY) {
                ready++;
            } else if (ps == PublishStatus.CANCELLED) {
                cancelled++;
            } else {
                failed++;
            }
        }
        String overall;
        if (executing > 0) overall = PublishStatus.EXECUTING.name();
        else if (approval > 0) overall = PublishStatus.PENDING_APPROVAL.name();
        else if (pendingVerify > 0) overall = "PENDING_VERIFY";
        else if (ready > 0) overall = PublishStatus.READY.name();
        else if (failed > 0 && ok > 0) overall = PublishStatus.PARTIAL_FAILED.name();
        else if (failed > 0) overall = "FAILED";
        else if (cancelled == plans.size() && !plans.isEmpty()) overall = PublishStatus.CANCELLED.name();
        else overall = "COMPLETED";

        return new PublishBatchView(
                id, batchNo, envId, envCode, envName, controlMode, execMode, remark, overall,
                plans.size(), approval, executing, ok, pendingVerify, failed, cancelled, createdBy, createdAt, plans);
    }

    private static PublishStatus parsePublishStatus(String status) {
        if (status == null) return null;
        try {
            return PublishStatus.valueOf(status);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    public BatchCreatePlanResult createPublishPlansBatch(
            RequestContext ctx, long workspaceId, long environmentId,
            List<BatchPlanItemInput> items, boolean skipIfNoDiff
    ) {
        if (items == null || items.isEmpty()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "请至少选择一张已定版模型表");
        }
        ItemCreationSummary summary = createPlansForItems(
                ctx, workspaceId, environmentId, items, skipIfNoDiff, null, "EXPORT_MANUAL", false);
        return new BatchCreatePlanResult(
                items.size(), summary.created().size(), summary.skippedTables().size(), summary.errors().size(),
                summary.created(), summary.skippedTables(), summary.errors()
        );
    }

    @Transactional
    public List<PublishPlanView> exportPlansBatch(RequestContext ctx, List<Long> planIds) {
        if (planIds == null || planIds.isEmpty()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "请至少选择一张物化单");
        }
        Set<Long> uniqueIds = new LinkedHashSet<>(planIds);
        List<PublishPlanView> validated = new ArrayList<>();
        List<Long> readyToTransition = new ArrayList<>();

        // Phase 1: pre-validate ALL requested plans before mutating any state (all-or-nothing)
        long wsId = ctx.workspaceId();
        for (Long id : uniqueIds) {
            // Enforces tenant + workspace ownership (throws 404 if missing or cross-workspace)
            PublishPlanView p = getPublishPlan(ctx.tenantId(), wsId, id, true);
            String st = p.status();
            if (PublishStatus.READY.name().equals(st)) {
                requireApprovedIfRequired(ctx.tenantId(), wsId, id);
                readyToTransition.add(id);
                validated.add(p);
            } else if (PublishStatus.EXPORTED.name().equals(st) || PublishStatus.VERIFY_FAILED.name().equals(st)) {
                requireApprovedIfRequired(ctx.tenantId(), wsId, id);
                validated.add(p);
            } else if (PublishStatus.PENDING_APPROVAL.name().equals(st) || "NEEDS_APPROVAL".equals(st) || PublishStatus.REJECTED.name().equals(st)) {
                requireApprovedIfRequired(ctx.tenantId(), wsId, id);
            } else if (PublishStatus.SUCCEEDED.name().equals(st)
                    || PublishStatus.VERIFIED_SUCCEEDED.name().equals(st)
                    || PublishStatus.VERIFIED_STALE.name().equals(st)) {
                validated.add(p);
            }
            // CANCELLED / FAILED / EXECUTION_UNKNOWN / EXECUTING are intentionally excluded
        }
        if (validated.isEmpty()) {
            throw new DomainException(HttpStatus.CONFLICT, "所选物化单当前状态不支持导出");
        }

        // Phase 2: atomically transition all READY plans -> EXPORTED within this single transaction
        Map<Long, PublishPlanView> refreshed = new HashMap<>();
        for (Long id : readyToTransition) {
            int updated = publishPlanMapper.update(null, Wrappers.<PubPublishPlanEntity>lambdaUpdate()
                    .set(PubPublishPlanEntity::getStatus, PublishStatus.EXPORTED.name())
                    .set(PubPublishPlanEntity::getUpdatedBy, ctx.actorId())
                    .eq(PubPublishPlanEntity::getTenantId, ctx.tenantId())
                    .eq(PubPublishPlanEntity::getWorkspaceId, wsId)
                    .eq(PubPublishPlanEntity::getId, id)
                    .in(PubPublishPlanEntity::getStatus, List.of(PublishStatus.READY.name(), PublishStatus.EXPORTED.name())));
            if (updated == 0) {
                throw new DomainException(HttpStatus.CONFLICT, "Publish plan is not in READY/EXPORTED state: " + id);
            }
            refreshed.put(id, getPublishPlan(ctx.tenantId(), wsId, id, true));
        }

        List<PublishPlanView> out = new ArrayList<>(validated.size());
        for (PublishPlanView p : validated) {
            out.add(refreshed.getOrDefault(p.id(), p));
        }
        return out;
    }

    private Optional<PublishPlanView> createBatchItem(RequestContext ctx, long workspaceId, long tableId,
                                                      int version, long environmentId, boolean skipIfNoDiff,
                                                      Long batchId, String execMode, boolean exportImmediately) {
        return createItemTransaction.execute(status -> createPublishPlanInternal(
                ctx, workspaceId, tableId, version, environmentId, skipIfNoDiff, batchId, execMode)
                .map(plan -> exportImmediately && PublishStatus.READY.name().equals(plan.status())
                        ? exportPlan(ctx, plan.id())
                        : plan));
    }

    public BatchPlanActionResult verifyPlansBatch(RequestContext ctx, List<Long> planIds) {
        if (planIds == null || planIds.isEmpty()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "请至少选择一张物化单");
        }
        List<BatchActionItemResult> results = new ArrayList<>();
        int ok = 0, skip = 0, fail = 0;
        for (Long id : planIds) {
            try {
                PublishPlanView p = getPublishPlan(ctx.tenantId(), ctx.workspaceId(), id);
                if (!PublishStatus.EXPORTED.name().equals(p.status()) && !PublishStatus.VERIFY_FAILED.name().equals(p.status())) {
                    skip++;
                    results.add(new BatchActionItemResult(id, p.tableName(), "SKIPPED", "当前状态 [" + p.status() + "] 无需人工核验"));
                    continue;
                }
                VerificationOutcome outcome = verifyManualExecution(ctx, id);
                if (outcome == null) {
                    fail++;
                    results.add(new BatchActionItemResult(id, p.tableName(), "FAILED", "核验事务返回为空"));
                    continue;
                }
                if (outcome.newStatus() == PublishStatus.VERIFIED_SUCCEEDED) {
                    ok++;
                    results.add(new BatchActionItemResult(id, p.tableName(), "SUCCEEDED", outcome.reason()));
                } else if (outcome.newStatus() == PublishStatus.VERIFIED_STALE) {
                    skip++;
                    results.add(new BatchActionItemResult(id, p.tableName(), "STALE", outcome.reason()));
                } else {
                    fail++;
                    results.add(new BatchActionItemResult(id, p.tableName(), "FAILED", outcome.reason()));
                }
            } catch (Exception ex) {
                fail++;
                results.add(new BatchActionItemResult(id, "#" + id, "FAILED", ex.getMessage() != null ? ex.getMessage() : "核验异常"));
            }
        }
        return new BatchPlanActionResult(planIds.size(), ok, skip, fail, results);
    }

    @Transactional
    public PublishPlanView exportPlan(RequestContext ctx, long planId) {
        long wsId = ctx.workspaceId();
        requireApprovedIfRequired(ctx.tenantId(), wsId, planId);
        int updated = publishPlanMapper.update(null, Wrappers.<PubPublishPlanEntity>lambdaUpdate()
                .set(PubPublishPlanEntity::getStatus, "EXPORTED")
                .set(PubPublishPlanEntity::getUpdatedBy, ctx.actorId())
                .eq(PubPublishPlanEntity::getTenantId, ctx.tenantId())
                .eq(PubPublishPlanEntity::getWorkspaceId, wsId)
                .eq(PubPublishPlanEntity::getId, planId)
                .in(PubPublishPlanEntity::getStatus, List.of("READY", "EXPORTED")));
        if (updated == 0) {
            throw new DomainException(HttpStatus.CONFLICT, "Publish plan is not in READY/EXPORTED state");
        }
        return getPublishPlan(ctx.tenantId(), wsId, planId, true);
    }

    void requireApprovedIfRequired(long tenantId, long planId) {
        requireApprovedIfRequired(tenantId, RoleGuard.DEFAULT_WORKSPACE_ID, planId);
    }

    void requireApprovedIfRequired(long tenantId, long workspaceId, long planId) {
        PubPublishPlanEntity plan = publishPlanMapper.selectOne(Wrappers.<PubPublishPlanEntity>lambdaQuery()
                .select(PubPublishPlanEntity::getWorkspaceId, PubPublishPlanEntity::getStatus,
                        PubPublishPlanEntity::getApprovalId, PubPublishPlanEntity::getEnvironmentId)
                .eq(PubPublishPlanEntity::getTenantId, tenantId)
                .eq(PubPublishPlanEntity::getWorkspaceId, workspaceId)
                .eq(PubPublishPlanEntity::getId, planId)
                .last("LIMIT 1"));
        if (plan == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "物化单不存在或不属于当前工作空间: " + planId);
        }
        EnvironmentView env = envService.getEnvironment(tenantId, workspaceId, plan.getEnvironmentId());
        Long approvalId = plan.getApprovalId();
        String approvalStatus = approvalId == null ? null : governanceService.findApprovalStatus(tenantId, approvalId);

        boolean policyRequired = isApprovalRequiredByPolicy(tenantId, plan.getWorkspaceId(), env.envCode(), env.controlMode());
        boolean approved = approvalId != null && "APPROVED".equalsIgnoreCase(approvalStatus);
        if ("PENDING_APPROVAL".equals(plan.getStatus()) || "NEEDS_APPROVAL".equals(plan.getStatus())
                || "REJECTED".equals(plan.getStatus())
                || (approvalId != null && !approved)
                || (policyRequired && !approved)) {
            throw new DomainException(HttpStatus.FORBIDDEN,
                    "物化单 #" + planId + " 尚未通过审批（审批状态：" + (approvalStatus == null ? "未提交审批" : approvalStatus) + "），禁止导出或执行");
        }
    }

    boolean isApprovalRequiredByPolicy(long tenantId, long workspaceId, String envCode, String controlMode) {
        EnvironmentService.ApprovalConfigView cfg = envService.getApprovalConfig(tenantId, workspaceId);
        if (cfg.requirePublishApproval()) {
            return true;
        }
        boolean isControlled = !EnvironmentService.MODE_DIRECT.equalsIgnoreCase(controlMode);
        if (isControlled && cfg.requireApprovalForControlled()) {
            return true;
        }
        return "PROD".equalsIgnoreCase(envCode) && cfg.requireApprovalForProd();
    }

    long recordLiveSnapshot(long tenantId, long physicalInstanceId, long datasourceId,
                            String targetKey, IntrospectResult live) {
        return saveLiveSnapshot(tenantId, physicalInstanceId, datasourceId, targetKey, live);
    }

    public VerificationOutcome verifyManualExecution(RequestContext ctx, long planId) {
        // Phase 1: read plan metadata, enforce RBAC, and perform remote JDBC introspection OUTSIDE DB transaction
        long activeWsId = ctx.workspaceId();
        PubPublishPlanEntity initial = publishPlanMapper.selectOne(Wrappers.<PubPublishPlanEntity>lambdaQuery()
                .eq(PubPublishPlanEntity::getTenantId, ctx.tenantId())
                .eq(PubPublishPlanEntity::getWorkspaceId, activeWsId)
                .eq(PubPublishPlanEntity::getId, planId)
                .last("LIMIT 1"));
        if (initial == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "物化单不存在或不属于当前工作空间: " + planId);
        }

        EnvironmentView env = envService.getEnvironment(ctx.tenantId(), activeWsId, initial.getEnvironmentId());
        String envCode = env.envCode();
        String controlMode = env.controlMode();
        boolean isControlled = !EnvironmentService.MODE_DIRECT.equalsIgnoreCase(controlMode);
        if (isControlled || "PROD".equalsIgnoreCase(envCode)) {
            RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        } else {
            RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        }

        PublishStatus initialStatus = PublishStatus.valueOf(initial.getStatus());
        if (initialStatus != PublishStatus.EXPORTED && initialStatus != PublishStatus.VERIFY_FAILED) {
            throw new DomainException(HttpStatus.CONFLICT, "当前状态 [" + initialStatus + "] 不可人工核验");
        }

        long workspaceId = initial.getWorkspaceId();
        long modelTableId = initial.getModelTableId();
        long environmentId = initial.getEnvironmentId();
        long datasourceId = initial.getDatasourceId();
        String targetKey = initial.getCanonicalTargetKey();

        ModelVersionSnapshot ver = modelingService.getVersion(ctx.tenantId(), workspaceId, modelTableId, initial.getModelVersionNo());
        FrozenMysqlTarget target = FrozenMysqlTarget.parse(targetKey);
        DatasourceWithSecret ds = envService.loadDatasourceSecret(ctx.tenantId(), workspaceId, datasourceId);
        IntrospectResult live = target.introspect(introspector, ds, initial.getPhysicalInstanceId());

        // Phase 2: short local DB transaction acquires row lock, re-checks state, updates pointer & plan atomically
        return verifyTransaction.execute(status -> {
            PubPublishPlanEntity row = publishPlanMapper.selectPlanForUpdate(
                    ctx.tenantId(), activeWsId, planId);
            if (row == null) {
                throw new DomainException(HttpStatus.NOT_FOUND, "物化单不存在或不属于当前工作空间: " + planId);
            }
            PublishPlanSnapshot snap = new PublishPlanSnapshot(
                    planId,
                    row.getModelVersionNo(),
                    row.getTargetSchemaHash(),
                    row.getEnvMappingVersion(),
                    row.getBaseDeploymentRevision(),
                    PublishStatus.valueOf(row.getStatus())
            );

            DbMappingView currentMapping = envService.listDbMappings(ctx.tenantId(), workspaceId).stream()
                    .filter(m -> m.environmentId() == environmentId && m.engineType().equalsIgnoreCase(ver.engineType())
                            && m.logicalDbName().equals(ver.logicalDbName()))
                    .findFirst().orElse(null);
            int currentMappingVer = currentMapping == null ? -1 : currentMapping.mappingVersion();

            saveLiveSnapshot(ctx.tenantId(), row.getPhysicalInstanceId(), datasourceId, targetKey, live);

            EnvDeploymentState currentDeploy = deploymentPointerService.load(ctx.tenantId(), modelTableId, environmentId);
            VerificationOutcome outcome = stateMachine.verifyManualExecution(
                    snap, live.state(), live.schemaHash(), currentMappingVer, currentDeploy);

            PublishStatus finalStatus = outcome.newStatus();
            boolean advanced = false;
            String finalReason = outcome.reason();
            if (outcome.deploymentPointerAdvanced()) {
                advanced = deploymentPointerService.tryAdvancePointer(
                        ctx.tenantId(), workspaceId, modelTableId, environmentId, snap.baseDeploymentRevision(),
                        currentMappingVer, snap.modelVersionNo(), snap.targetSchemaHash(), planId);
                if (!advanced) {
                    finalStatus = PublishStatus.VERIFIED_STALE;
                    finalReason = "Concurrent deployment won the optimistic concurrency race; pointer not overwritten";
                }
            }

            publishPlanMapper.update(null, Wrappers.<PubPublishPlanEntity>lambdaUpdate()
                    .set(PubPublishPlanEntity::getStatus, finalStatus.name())
                    .set(PubPublishPlanEntity::getUpdatedBy, ctx.actorId())
                    .eq(PubPublishPlanEntity::getTenantId, ctx.tenantId())
                    .eq(PubPublishPlanEntity::getId, planId));

            auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "VERIFY_PUBLISH_PLAN",
                    "PUBLISH_PLAN", String.valueOf(planId), snap.status().name(), finalStatus.name(), finalReason);
            return new VerificationOutcome(finalStatus, advanced,
                    deploymentPointerService.load(ctx.tenantId(), modelTableId, environmentId), finalReason);
        });
    }

    @Transactional
    public EnvDeploymentView advanceMetadataOnlyDeployment(
            RequestContext ctx, long workspaceId, long modelTableId, int modelVersionNo, long environmentId
    ) {
        EnvironmentView env = envService.getEnvironment(ctx.tenantId(), environmentId);
        if (env.workspaceId() != workspaceId) {
            throw new DomainException(HttpStatus.NOT_FOUND, "逻辑环境不属于当前工作空间: " + environmentId);
        }
        boolean isControlled = !EnvironmentService.MODE_DIRECT.equalsIgnoreCase(env.controlMode());
        if (isControlled || "PROD".equalsIgnoreCase(env.envCode())) {
            RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        } else {
            RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        }

        modelingService.requireTableInWorkspace(ctx.tenantId(), workspaceId, modelTableId);
        ModelVersionSnapshot ver = modelingService.getVersion(ctx.tenantId(), workspaceId, modelTableId, modelVersionNo);
        if (!"METADATA_ONLY".equalsIgnoreCase(ver.changeType())) {
            throw new DomainException(HttpStatus.BAD_REQUEST,
                    "模型版本 v" + modelVersionNo + " 变更类型为 [" + ver.changeType() + "]，仅 METADATA_ONLY 版本支持免 DDL 元数据推进");
        }

        DbMappingView currentMapping = envService.listDbMappings(ctx.tenantId(), workspaceId).stream()
                .filter(m -> m.environmentId() == environmentId
                        && m.engineType().equalsIgnoreCase(ver.engineType())
                        && m.logicalDbName().equals(ver.logicalDbName()))
                .findFirst()
                .orElseThrow(() -> new DomainException(HttpStatus.CONFLICT,
                        "当前环境未配置逻辑库 [" + ver.logicalDbName() + "] 映射，无法执行元数据版本推进"));

        PubEnvDeploymentEntity rawDeploy = deploymentPointerService.loadRaw(ctx.tenantId(), modelTableId, environmentId);
        EnvDeploymentState currentDeploy = rawDeploy == null ? null : new EnvDeploymentState(
                rawDeploy.getEnvironmentId(),
                rawDeploy.getDeployedVersionNo(),
                rawDeploy.getDeployedSchemaHash(),
                rawDeploy.getEnvMappingVersion(),
                rawDeploy.getDeploymentRevision()
        );
        MetadataSyncEligibility eligibility = stateMachine.checkMetadataOnlyAdvance(
                currentDeploy, currentMapping.mappingVersion(), ver.canonicalSchemaHash(), modelVersionNo);
        if (!eligibility.eligible()) {
            throw new DomainException(HttpStatus.CONFLICT, eligibility.reason());
        }

        // Idempotent retry: already deployed at target version -> return existing record without bumping revision
        if (modelVersionNo == currentDeploy.deployedVersionNo()) {
            return new EnvDeploymentView(
                    rawDeploy.getModelTableId(),
                    rawDeploy.getEnvironmentId(),
                    env.envCode(),
                    rawDeploy.getDeployedVersionNo(),
                    rawDeploy.getDeploymentRevision(),
                    rawDeploy.getLastPublishPlanId(),
                    rawDeploy.getDeployedAt()
            );
        }

        boolean advanced = deploymentPointerService.tryAdvancePointer(
                ctx.tenantId(), workspaceId, modelTableId, environmentId,
                currentDeploy.deploymentRevision(),
                currentMapping.mappingVersion(),
                modelVersionNo,
                ver.canonicalSchemaHash(),
                rawDeploy.getLastPublishPlanId());
        if (!advanced) {
            throw new DomainException(HttpStatus.CONFLICT, "并发部署或环境映射已变化，元数据指针推进未生效，请重试");
        }

        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "ADVANCE_METADATA_DEPLOYMENT",
                "ENV_DEPLOYMENT", modelTableId + "@" + env.envCode(),
                "v" + currentDeploy.deployedVersionNo(), "v" + modelVersionNo, eligibility.reason());

        PubEnvDeploymentEntity updated = deploymentPointerService.loadRaw(ctx.tenantId(), modelTableId, environmentId);
        return new EnvDeploymentView(
                updated.getModelTableId(),
                updated.getEnvironmentId(),
                env.envCode(),
                updated.getDeployedVersionNo(),
                updated.getDeploymentRevision(),
                updated.getLastPublishPlanId(),
                updated.getDeployedAt()
        );
    }

    public List<PublishPlanView> listPublishPlans(long tenantId, long workspaceId) {
        List<PubPublishPlanEntity> entities = publishPlanMapper.selectList(Wrappers.<PubPublishPlanEntity>lambdaQuery()
                .eq(PubPublishPlanEntity::getTenantId, tenantId)
                .eq(PubPublishPlanEntity::getWorkspaceId, workspaceId)
                .orderByDesc(PubPublishPlanEntity::getId));
        if (entities.isEmpty()) {
            return List.of();
        }
        Map<Long, String> tableNames = modelingService.listTableNamesInWorkspace(tenantId, workspaceId);
        Map<Long, EnvironmentView> envMap = envService.listEnvironments(tenantId, workspaceId).stream()
                .collect(Collectors.toMap(EnvironmentView::id, e -> e));
        Map<Long, List<PublishStatementView>> statementsByPlan = loadStatementsByPlanIds(
                tenantId, entities.stream().map(PubPublishPlanEntity::getId).toList(), false);
        return entities.stream()
                .map(e -> toPublishPlanView(e, tableNames, envMap, statementsByPlan.getOrDefault(e.getId(), List.of())))
                .toList();
    }

    public PublishPlanView getPublishPlan(long tenantId, long planId) {
        return getPublishPlan(tenantId, RoleGuard.DEFAULT_WORKSPACE_ID, planId, false);
    }

    public PublishPlanView getPublishPlan(long tenantId, long workspaceId, long planId) {
        return getPublishPlan(tenantId, workspaceId, planId, false);
    }

    private PublishPlanView getPublishPlan(long tenantId, long workspaceId, long planId, boolean includeSql) {
        PubPublishPlanEntity e = publishPlanMapper.selectOne(Wrappers.<PubPublishPlanEntity>lambdaQuery()
                .eq(PubPublishPlanEntity::getTenantId, tenantId)
                .eq(PubPublishPlanEntity::getWorkspaceId, workspaceId)
                .eq(PubPublishPlanEntity::getId, planId)
                .last("LIMIT 1"));
        if (e == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "Publish plan not found: " + planId);
        }
        ModelTableIdentity tbl = modelingService.findTableIdentity(tenantId, workspaceId, e.getModelTableId());
        EnvironmentView env = envService.getEnvironment(tenantId, workspaceId, e.getEnvironmentId());
        return new PublishPlanView(
                e.getId(),
                e.getPlanType() != null ? e.getPlanType() : "NORMAL",
                e.getParentPlanId(),
                e.getModelTableId(),
                tbl != null ? tbl.tableName() : ("#" + e.getModelTableId()),
                e.getModelVersionNo(), e.getEnvironmentId(), env.envCode(),
                e.getCanonicalTargetKey(), e.getMaxDataRisk(), e.getMaxRuntimeImpact(),
                e.getExecMode(), e.getStatus(), e.getCreatedAt(), loadStatements(tenantId, planId, includeSql)
        );
    }

    public List<EnvDeploymentView> listDeployments(long tenantId, long workspaceId) {
        Map<Long, String> tableNames = modelingService.listTableNamesInWorkspace(tenantId, workspaceId);
        if (tableNames.isEmpty()) {
            return List.of();
        }
        Map<Long, EnvironmentView> envMap = envService.listEnvironments(tenantId, workspaceId).stream()
                .collect(Collectors.toMap(EnvironmentView::id, e -> e));
        List<PubEnvDeploymentEntity> rows = envDeploymentMapper.selectList(Wrappers.<PubEnvDeploymentEntity>lambdaQuery()
                .eq(PubEnvDeploymentEntity::getTenantId, tenantId)
                .in(PubEnvDeploymentEntity::getModelTableId, tableNames.keySet()));
        return rows.stream()
                .filter(d -> envMap.containsKey(d.getEnvironmentId()))
                .sorted(Comparator.comparing(PubEnvDeploymentEntity::getModelTableId)
                        .thenComparingInt(d -> envMap.get(d.getEnvironmentId()).sortOrder())
                        .thenComparing(PubEnvDeploymentEntity::getEnvironmentId))
                .map(d -> new EnvDeploymentView(
                        d.getModelTableId(),
                        d.getEnvironmentId(),
                        envMap.get(d.getEnvironmentId()).envCode(),
                        d.getDeployedVersionNo(),
                        d.getDeploymentRevision(),
                        d.getLastPublishPlanId(),
                        d.getDeployedAt()))
                .toList();
    }

    private PublishPlanView toPublishPlanView(
            PubPublishPlanEntity e, Map<Long, String> tableNames, Map<Long, EnvironmentView> envMap,
            List<PublishStatementView> statements
    ) {
        EnvironmentView env = envMap.get(e.getEnvironmentId());
        return new PublishPlanView(
                e.getId(),
                e.getPlanType() != null ? e.getPlanType() : "NORMAL",
                e.getParentPlanId(),
                e.getModelTableId(),
                tableNames.getOrDefault(e.getModelTableId(), "#" + e.getModelTableId()),
                e.getModelVersionNo(),
                e.getEnvironmentId(),
                env != null ? env.envCode() : ("#" + e.getEnvironmentId()),
                e.getCanonicalTargetKey(),
                e.getMaxDataRisk(),
                e.getMaxRuntimeImpact(),
                e.getExecMode(),
                e.getStatus(),
                e.getCreatedAt(),
                statements
        );
    }

    private long saveLiveSnapshot(long tenantId, long physicalInstanceId, long datasourceId, String targetKey, IntrospectResult res) {
        String schemaJson = null;
        if (res.schema() != null) {
            try {
                schemaJson = objectMapper.writeValueAsString(res.schema());
            } catch (Exception ex) {
                log.warn("Failed to serialize live schema snapshot for targetKey={}", targetKey, ex);
            }
        }
        PubLiveSnapshotEntity entity = new PubLiveSnapshotEntity();
        entity.setTenantId(tenantId);
        entity.setPhysicalInstanceId(physicalInstanceId);
        entity.setDatasourceId(datasourceId);
        entity.setCanonicalTargetKey(targetKey);
        entity.setIntrospectState(res.state().name());
        entity.setSchemaHash(res.schemaHash());
        entity.setCanonicalSchemaJson(schemaJson);
        entity.setErrorMsg(res.errorMessage());
        liveSnapshotMapper.insert(entity);
        return entity.getId();
    }

    private Map<Long, List<PublishStatementView>> loadStatementsByPlanIds(
            long tenantId, Collection<Long> planIds, boolean includeSql
    ) {
        if (planIds == null || planIds.isEmpty()) {
            return Map.of();
        }
        var query = Wrappers.<PubPublishStatementEntity>lambdaQuery()
                .eq(PubPublishStatementEntity::getTenantId, tenantId)
                .in(PubPublishStatementEntity::getPublishPlanId, planIds)
                .orderByAsc(PubPublishStatementEntity::getPublishPlanId)
                .orderByAsc(PubPublishStatementEntity::getSeqNo);
        if (!includeSql) {
            query.select(PubPublishStatementEntity::getPublishPlanId, PubPublishStatementEntity::getSeqNo,
                    PubPublishStatementEntity::getDataRisk, PubPublishStatementEntity::getRuntimeImpact,
                    PubPublishStatementEntity::getStatus);
        }
        Map<Long, List<PublishStatementView>> byPlan = new HashMap<>();
        for (PubPublishStatementEntity s : publishStatementMapper.selectList(query)) {
            byPlan.computeIfAbsent(s.getPublishPlanId(), k -> new ArrayList<>())
                    .add(new PublishStatementView(
                            s.getSeqNo(), includeSql ? s.getDdlSql() : "", s.getDataRisk(), s.getRuntimeImpact(), s.getStatus()));
        }
        return byPlan;
    }

    private List<PublishStatementView> loadStatements(long tenantId, long planId, boolean includeSql) {
        return loadStatementsByPlanIds(tenantId, List.of(planId), includeSql).getOrDefault(planId, List.of());
    }

}
