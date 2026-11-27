package com.datamodeling.publish.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.engine.mysql.Mysql8Dialect;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector.IntrospectResult;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector.StatementExecResult;
import com.datamodeling.engine.spi.EngineDialect.IntrospectState;
import com.datamodeling.iam.service.EnvironmentService;
import com.datamodeling.iam.service.EnvironmentService.DatasourceWithSecret;
import com.datamodeling.iam.service.EnvironmentService.DbMappingView;
import com.datamodeling.iam.service.EnvironmentService.EnvironmentView;
import com.datamodeling.iam.service.GovernanceAndUserService;
import com.datamodeling.modeling.service.ModelingService;
import com.datamodeling.modeling.service.ModelingService.ModelVersionSnapshot;
import com.datamodeling.publish.domain.PublishStateMachine.PublishStatus;
import com.datamodeling.publish.mapper.PubPublishPlanMapper;
import com.datamodeling.publish.mapper.PubPublishStatementMapper;
import com.datamodeling.publish.mapper.PubTargetLockMapper;
import com.datamodeling.publish.mapper.PubTargetLockMapper.QuarantinedLockDetailRow;
import com.datamodeling.publish.model.entity.PubPublishPlanEntity;
import com.datamodeling.publish.model.entity.PubPublishStatementEntity;
import com.datamodeling.publish.model.entity.PubTargetLockEntity;
import com.datamodeling.publish.service.PublishAndAuditService.BatchActionItemResult;
import com.datamodeling.publish.service.PublishAndAuditService.BatchCreationOutput;
import com.datamodeling.publish.service.PublishAndAuditService.BatchPlanActionResult;
import com.datamodeling.publish.service.PublishAndAuditService.BatchPlanItemInput;
import com.datamodeling.publish.service.PublishAndAuditService.CommitBatchResult;
import com.datamodeling.publish.service.PublishAndAuditService.PublishBatchView;
import com.datamodeling.publish.service.PublishAndAuditService.PublishPlanView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.LocalDateTime;
import java.util.*;

/**
 * Controlled auto-execution engine and batch execution orchestrator with:
 * - Frozen target & mapping identity verification (prevents check-B-mutate-A bugs)
 * - Fail-closed QUARANTINED target lock (lock is ONLY released on confirmed safe outcomes)
 * - Atomic DeploymentPointerService updates
 */
@Service
public class AutoExecuteService {

    private static final Logger log = LoggerFactory.getLogger(AutoExecuteService.class);

    private static final Set<String> CANCELLABLE_STATUSES = Set.of(
            PublishStatus.DRAFT.name(),
            PublishStatus.PENDING_APPROVAL.name(),
            PublishStatus.READY.name(),
            PublishStatus.VERIFY_FAILED.name()
    );

    private final PubPublishPlanMapper publishPlanMapper;
    private final PubPublishStatementMapper publishStatementMapper;
    private final PubTargetLockMapper targetLockMapper;
    private final EnvironmentService envService;
    private final GovernanceAndUserService governanceService;
    private final ModelingService modelingService;
    private final Mysql8Dialect mysql8Dialect;
    private final Mysql8JdbcIntrospector introspector;
    private final PublishAndAuditService publishAndAuditService;
    private final DeploymentPointerService deploymentPointerService;
    private final AuditAndOutboxWriter auditWriter;
    private final TransactionTemplate transaction;

    public AutoExecuteService(
            PubPublishPlanMapper publishPlanMapper,
            PubPublishStatementMapper publishStatementMapper,
            PubTargetLockMapper targetLockMapper,
            EnvironmentService envService,
            GovernanceAndUserService governanceService,
            ModelingService modelingService,
            Mysql8Dialect mysql8Dialect,
            Mysql8JdbcIntrospector introspector,
            PublishAndAuditService publishAndAuditService,
            DeploymentPointerService deploymentPointerService,
            AuditAndOutboxWriter auditWriter,
            PlatformTransactionManager transactionManager
    ) {
        this.publishPlanMapper = publishPlanMapper;
        this.publishStatementMapper = publishStatementMapper;
        this.targetLockMapper = targetLockMapper;
        this.envService = envService;
        this.governanceService = governanceService;
        this.modelingService = modelingService;
        this.mysql8Dialect = mysql8Dialect;
        this.introspector = introspector;
        this.publishAndAuditService = publishAndAuditService;
        this.deploymentPointerService = deploymentPointerService;
        this.auditWriter = auditWriter;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setPropagationBehavior(TransactionTemplate.PROPAGATION_NESTED);
    }

    public record TargetLockView(
            long id,
            long physicalInstanceId,
            String canonicalTargetKey,
            long publishPlanId,
            String lockOwnerId,
            String lockState,
            LocalDateTime lockedAt,
            LocalDateTime leaseExpireAt,
            String quarantineReason
    ) {}

    public CommitBatchResult commitBatch(
            RequestContext ctx, long workspaceId, long environmentId,
            List<BatchPlanItemInput> items, String rawAction, String remark, boolean confirmHighRisk
    ) {
        EnvironmentView env = publishAndAuditService.getEnvironment(ctx.tenantId(), environmentId);
        String action = rawAction.trim().toUpperCase(Locale.ROOT);
        if (!"DIRECT_EXEC".equals(action) && !"EXPORT_SQL".equals(action)) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "不支持的物化动作: " + rawAction);
        }
        boolean isDirect = "DIRECT_EXEC".equals(action);
        if (isDirect) {
            if (EnvironmentService.MODE_CONTROLLED_EXPORT_ONLY.equalsIgnoreCase(env.controlMode())) {
                throw new DomainException(HttpStatus.FORBIDDEN,
                        "环境 [" + env.envCode() + "] 为「受控环境（仅导出 SQL）」，禁止直连执行，请打包导出 SQL 交外部执行");
            }
            if (EnvironmentService.MODE_CONTROLLED_ALLOW_SAFE_DIRECT.equalsIgnoreCase(env.controlMode())) {
                RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
            }
        }

        BatchCreationOutput created = publishAndAuditService.createBatchAndPlans(
                ctx, workspaceId, environmentId, items,
                isDirect ? "DIRECT_EXEC" : "EXPORT_MANUAL", remark, !isDirect);

        List<BatchActionItemResult> execItems = new ArrayList<>();
        if (isDirect && !created.createdPlans().isEmpty()) {
            boolean isControlled = !EnvironmentService.MODE_DIRECT.equalsIgnoreCase(env.controlMode());
            for (PublishPlanView p : created.createdPlans()) {
                if (PublishStatus.PENDING_APPROVAL.name().equals(p.status()) || "NEEDS_APPROVAL".equals(p.status())) {
                    execItems.add(new BatchActionItemResult(p.id(), p.tableName(), "SKIPPED",
                            "已命中审批门禁，处于待审批状态，请审批通过后再执行"));
                    continue;
                }
                boolean highRisk = "BREAKING".equalsIgnoreCase(p.maxDataRisk())
                        || "HIGH_LOCK_OR_REBUILD".equalsIgnoreCase(p.maxRuntimeImpact());
                if (isControlled && highRisk) {
                    try {
                        cancelPlanInTx(ctx, p.id());
                        execItems.add(new BatchActionItemResult(p.id(), p.tableName(), "SKIPPED",
                                "受控环境禁止直连高危变更，已自动撤销，请使用「打包导出 SQL」交外部执行"));
                    } catch (Exception cancelEx) {
                        log.warn("Failed to cancel controlled high-risk plan #{} during direct commitBatch", p.id(), cancelEx);
                        execItems.add(new BatchActionItemResult(p.id(), p.tableName(), "FAILED",
                                "受控高危变更禁止直连，且自动撤销失败：" + (cancelEx.getMessage() != null ? cancelEx.getMessage() : "未知错误")));
                    }
                    continue;
                }
                try {
                    PublishPlanView after = executePlan(ctx, p.id(), confirmHighRisk);
                    if (PublishStatus.SUCCEEDED.name().equals(after.status())) {
                        execItems.add(new BatchActionItemResult(p.id(), p.tableName(), "SUCCEEDED", "执行并核验通过"));
                    } else {
                        execItems.add(new BatchActionItemResult(p.id(), p.tableName(), "FAILED", "执行后状态：" + after.status()));
                    }
                } catch (Exception ex) {
                    execItems.add(new BatchActionItemResult(p.id(), p.tableName(), "FAILED",
                            ex.getMessage() != null ? ex.getMessage() : "执行异常"));
                }
            }
        }

        PublishBatchView batchView = created.batchId() == null ? null : publishAndAuditService.getBatch(ctx.tenantId(), created.batchId(),
                isDirect ? null : created.createdPlans());
        return new CommitBatchResult(
                batchView,
                items.size(),
                created.createdPlans().size(),
                created.skippedTables().size(),
                created.errors().size(),
                created.skippedTables(),
                created.errors(),
                execItems
        );
    }

    public BatchPlanActionResult cancelBatch(RequestContext ctx, long batchId) {
        List<Long> planIds = publishAndAuditService.listPlanIdsInBatch(ctx.tenantId(), batchId);
        if (planIds.isEmpty()) {
            return new BatchPlanActionResult(0, 0, 0, 0, List.of());
        }
        // Group PENDING_APPROVAL plans sharing an approval_id so batch approvals are withdrawn atomically via withdrawApproval
        List<PubPublishPlanEntity> entities = publishPlanMapper.selectList(Wrappers.<PubPublishPlanEntity>lambdaQuery()
                .eq(PubPublishPlanEntity::getTenantId, ctx.tenantId())
                .eq(PubPublishPlanEntity::getWorkspaceId, RoleGuard.DEFAULT_WORKSPACE_ID)
                .in(PubPublishPlanEntity::getId, planIds));
        Map<Long, List<PubPublishPlanEntity>> pendingByApproval = new LinkedHashMap<>();
        for (PubPublishPlanEntity e : entities) {
            if (PublishStatus.PENDING_APPROVAL.name().equals(e.getStatus()) && e.getApprovalId() != null) {
                pendingByApproval.computeIfAbsent(e.getApprovalId(), k -> new ArrayList<>()).add(e);
            }
        }

        Set<Long> handledPlanIds = new HashSet<>();
        List<BatchActionItemResult> items = new ArrayList<>();
        int ok = 0, skip = 0, fail = 0;

        for (Map.Entry<Long, List<PubPublishPlanEntity>> entry : pendingByApproval.entrySet()) {
            long approvalId = entry.getKey();
            List<PubPublishPlanEntity> group = entry.getValue();
            if (group.size() <= 1) {
                continue;
            }
            try {
                governanceService.withdrawApproval(ctx, approvalId, "撤销物化批次 #" + batchId);
                for (PubPublishPlanEntity pe : group) {
                    handledPlanIds.add(pe.getId());
                    PublishPlanView pv = publishAndAuditService.getPublishPlan(ctx.tenantId(), pe.getId());
                    ok++;
                    items.add(new BatchActionItemResult(pe.getId(), pv.tableName(), "SUCCEEDED", "已撤回共享批次审批并撤销"));
                }
            } catch (Exception ex) {
                for (PubPublishPlanEntity pe : group) {
                    handledPlanIds.add(pe.getId());
                    fail++;
                    items.add(new BatchActionItemResult(pe.getId(), "#" + pe.getId(), "FAILED",
                            ex.getMessage() != null ? ex.getMessage() : "撤回共享批次审批失败"));
                }
            }
        }

        List<Long> remaining = planIds.stream().filter(id -> !handledPlanIds.contains(id)).toList();
        if (!remaining.isEmpty()) {
            BatchPlanActionResult rest = cancelPlansInternal(ctx, remaining);
            ok += rest.succeededCount();
            skip += rest.skippedCount();
            fail += rest.failedCount();
            items.addAll(rest.items());
        }
        return new BatchPlanActionResult(planIds.size(), ok, skip, fail, items);
    }

    public BatchPlanActionResult executePlansBatch(RequestContext ctx, List<Long> planIds) {
        List<BatchActionItemResult> items = new ArrayList<>();
        int ok = 0, skip = 0, fail = 0;
        for (Long id : planIds) {
            try {
                PublishPlanView p = publishAndAuditService.getPublishPlan(ctx.tenantId(), id);
                if (!PublishStatus.READY.name().equals(p.status())) {
                    skip++;
                    items.add(new BatchActionItemResult(id, p.tableName(), "SKIPPED", "当前状态 [" + p.status() + "] 不可执行"));
                    continue;
                }
                if ("PROD".equalsIgnoreCase(p.envCode())) {
                    skip++;
                    items.add(new BatchActionItemResult(id, p.tableName(), "SKIPPED", "生产环境 (PROD) 禁止批量自动执行，请逐单确认或导出 SQL"));
                    continue;
                }
                boolean highRisk = "BREAKING".equalsIgnoreCase(p.maxDataRisk())
                        || "HIGH_LOCK_OR_REBUILD".equalsIgnoreCase(p.maxRuntimeImpact());
                if (highRisk) {
                    skip++;
                    items.add(new BatchActionItemResult(id, p.tableName(), "SKIPPED", "包含高危风险，批量模式已自动跳过，请单表二次确认"));
                    continue;
                }
                PublishPlanView after = executePlan(ctx, id, false);
                if (PublishStatus.SUCCEEDED.name().equals(after.status())) {
                    ok++;
                    items.add(new BatchActionItemResult(id, p.tableName(), "SUCCEEDED", "执行并核验通过"));
                } else {
                    fail++;
                    items.add(new BatchActionItemResult(id, p.tableName(), "FAILED", "执行后状态：" + after.status()));
                }
            } catch (Exception ex) {
                fail++;
                items.add(new BatchActionItemResult(id, "#" + id, "FAILED", ex.getMessage() != null ? ex.getMessage() : "执行异常"));
            }
        }
        return new BatchPlanActionResult(planIds.size(), ok, skip, fail, items);
    }

    public BatchPlanActionResult cancelPlansBatch(RequestContext ctx, List<Long> planIds) {
        return cancelPlansInternal(ctx, planIds);
    }

    private BatchPlanActionResult cancelPlansInternal(RequestContext ctx, List<Long> planIds) {
        List<BatchActionItemResult> items = new ArrayList<>();
        int ok = 0, skip = 0, fail = 0;
        for (Long id : planIds) {
            try {
                PublishPlanView p = publishAndAuditService.getPublishPlan(ctx.tenantId(), id);
                if (!CANCELLABLE_STATUSES.contains(p.status())) {
                    skip++;
                    items.add(new BatchActionItemResult(id, p.tableName(), "SKIPPED", "当前状态 [" + p.status() + "] 不可撤销"));
                    continue;
                }
                cancelPlanInTx(ctx, id);
                ok++;
                items.add(new BatchActionItemResult(id, p.tableName(), "SUCCEEDED", "已撤销"));
            } catch (Exception ex) {
                fail++;
                items.add(new BatchActionItemResult(id, "#" + id, "FAILED", ex.getMessage() != null ? ex.getMessage() : "撤销异常"));
            }
        }
        return new BatchPlanActionResult(planIds.size(), ok, skip, fail, items);
    }

    public PublishPlanView executePlan(RequestContext ctx, long planId, boolean confirmHighRisk) {
        PubPublishPlanEntity plan = publishPlanMapper.selectOne(Wrappers.<PubPublishPlanEntity>lambdaQuery()
                .eq(PubPublishPlanEntity::getTenantId, ctx.tenantId())
                .eq(PubPublishPlanEntity::getWorkspaceId, RoleGuard.DEFAULT_WORKSPACE_ID)
                .eq(PubPublishPlanEntity::getId, planId)
                .last("LIMIT 1"));
        if (plan == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "物化单不存在或不属于当前工作空间: " + planId);
        }

        EnvironmentView env = envService.getEnvironment(ctx.tenantId(), plan.getEnvironmentId());
        String envCode = env.envCode();
        String controlMode = env.controlMode();
        boolean isControlled = !EnvironmentService.MODE_DIRECT.equalsIgnoreCase(controlMode);
        if (isControlled || "PROD".equalsIgnoreCase(envCode)) {
            RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        } else {
            RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        }

        publishAndAuditService.rejectLegacyIndexDrops(ctx.tenantId(), planId);
        publishAndAuditService.requireApprovedIfRequired(ctx.tenantId(), planId);

        if (EnvironmentService.MODE_CONTROLLED_EXPORT_ONLY.equalsIgnoreCase(controlMode)) {
            throw new DomainException(HttpStatus.FORBIDDEN,
                    "当前环境 [" + envCode + "] 已配置为「受控环境（仅导出 SQL）」，禁止平台直连执行 DDL，请导出脚本交外部执行后回来核验");
        }

        String status = plan.getStatus();
        if (!"READY".equals(status)) {
            throw new DomainException(HttpStatus.CONFLICT, "仅 READY 状态的发布单支持受控自动执行，当前状态：" + status);
        }

        String maxDataRisk = plan.getMaxDataRisk();
        String maxRuntimeImpact = plan.getMaxRuntimeImpact();
        String highRiskPolicy = env.highRiskPolicy();
        boolean highRisk = "BREAKING".equals(maxDataRisk) || "HIGH_LOCK_OR_REBUILD".equals(maxRuntimeImpact);

        if (highRisk && ("BLOCK_EXPORT_ONLY".equals(highRiskPolicy) || isControlled)) {
            throw new DomainException(HttpStatus.FORBIDDEN,
                    "当前受控环境策略禁止直连执行高危/高锁表风险 DDL（" + maxDataRisk + " / " + maxRuntimeImpact + "），请走导出脚本人工执行与核验");
        }
        if (highRisk && !confirmHighRisk) {
            throw new DomainException(HttpStatus.PRECONDITION_REQUIRED,
                    "检测到高危变更（" + maxDataRisk + " / " + maxRuntimeImpact + "），需要二次确认后方可自动执行");
        }

        long workspaceId = plan.getWorkspaceId();
        long modelTableId = plan.getModelTableId();
        int modelVersionNo = plan.getModelVersionNo();
        long environmentId = plan.getEnvironmentId();
        long frozenInstanceId = plan.getPhysicalInstanceId();
        long frozenDatasourceId = plan.getDatasourceId();
        String frozenTargetKey = plan.getCanonicalTargetKey();
        String baselineHash = plan.getBaselineSchemaHash();
        String targetHash = plan.getTargetSchemaHash();
        int frozenMappingVer = plan.getEnvMappingVersion();
        int baseDeployRev = plan.getBaseDeploymentRevision();

        String lockOwner = ctx.actorId() + "@" + UUID.randomUUID().toString().substring(0, 8);
        acquireTargetLock(ctx.tenantId(), frozenInstanceId, frozenTargetKey, planId, lockOwner);

        // Fail-closed: ONLY set true when we have 100% certainty no in-flight/unrecorded DDL remains
        boolean safeToReleaseLock = false;
        boolean ddlStarted = false;
        boolean claimedForExecution = false;
        String quarantineReason = "Unexpected error during DDL execution for plan #" + planId;

        try {
            ModelVersionSnapshot ver = modelingService.getVersion(ctx.tenantId(), modelTableId, modelVersionNo);
            DbMappingView currentMapping = envService.listDbMappings(ctx.tenantId(), workspaceId).stream()
                    .filter(m -> m.environmentId() == environmentId && m.engineType().equalsIgnoreCase(ver.engineType())
                            && m.logicalDbName().equals(ver.logicalDbName()))
                    .findFirst().orElse(null);

            DatasourceWithSecret frozenDs = envService.loadDatasourceSecret(ctx.tenantId(), frozenDatasourceId);

            // P0-2: Verify mapping version, datasource, physical instance, AND canonical target key match frozen plan!
            String currentTargetKey = currentMapping == null ? null :
                    mysql8Dialect.normalizeTargetKey(currentMapping.physicalSchema(), null, ver.tableName(), frozenDs.caseSensitivityMode());

            if (currentMapping == null
                    || currentMapping.mappingVersion() != frozenMappingVer
                    || currentMapping.datasourceId() != frozenDatasourceId
                    || frozenDs.physicalInstanceId() != frozenInstanceId
                    || !Objects.equals(currentTargetKey, frozenTargetKey)) {
                int marked = transitionReadyPlan(ctx, planId, "PREFLIGHT_FAILED");
                safeToReleaseLock = true;
                if (marked == 0) {
                    throw new DomainException(HttpStatus.CONFLICT, "发布单 #" + planId + " 状态已变更，无法覆盖终态");
                }
                auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "AUTO_EXECUTE_MAPPING_DRIFT",
                        "PUBLISH_PLAN", String.valueOf(planId), frozenTargetKey + "@v" + frozenMappingVer,
                        String.valueOf(currentTargetKey), "Frozen target or mapping changed; aborted before execution");
                return publishAndAuditService.getPublishPlan(ctx.tenantId(), planId);
            }

            // Pre-Flight live introspection on the verified frozen target
            IntrospectResult preflight = introspector.introspectTable(
                    frozenDs.host(), frozenDs.port(), frozenDs.username(), frozenDs.password(),
                    currentMapping.physicalSchema(), ver.tableName(), frozenDs.caseSensitivityMode());
            boolean hasUnmanaged = (preflight.unmanagedIndexes() != null && !preflight.unmanagedIndexes().isEmpty())
                    || (preflight.schema() != null && preflight.schema().secondaryIndexes() != null
                        && !preflight.schema().secondaryIndexes().isEmpty());
            if (preflight.state() == IntrospectState.INTROSPECTION_UNKNOWN
                    || hasUnmanaged
                    || !Objects.equals(preflight.schemaHash(), baselineHash)) {
                String preflightReason = hasUnmanaged
                        ? "Pre-flight detected unmanaged/secondary indexes on target table"
                        : "Pre-flight fingerprint mismatch";
                int marked = transitionReadyPlan(ctx, planId, "PREFLIGHT_FAILED");
                safeToReleaseLock = true;
                if (marked == 0) {
                    throw new DomainException(HttpStatus.CONFLICT, "发布单 #" + planId + " 状态已变更，无法覆盖终态");
                }
                auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "AUTO_EXECUTE_PREFLIGHT_FAILED",
                        "PUBLISH_PLAN", String.valueOf(planId), baselineHash, preflight.schemaHash(), preflightReason);
                return publishAndAuditService.getPublishPlan(ctx.tenantId(), planId);
            }

            List<PubPublishStatementEntity> stmts = publishStatementMapper.selectList(Wrappers.<PubPublishStatementEntity>lambdaQuery()
                    .eq(PubPublishStatementEntity::getTenantId, ctx.tenantId())
                    .eq(PubPublishStatementEntity::getPublishPlanId, planId)
                    .orderByAsc(PubPublishStatementEntity::getSeqNo));

            // Atomically claim READY -> EXECUTING while holding the target lock
            int claimed = transaction.execute(statusTx -> {
                requireOwnedLock(planId, lockOwner);
                return transitionReadyPlan(ctx, planId, "EXECUTING");
            });
            if (claimed == 0) {
                safeToReleaseLock = true;
                throw new DomainException(HttpStatus.CONFLICT, "发布单 #" + planId + " 状态已变更，无法重复执行");
            }

            claimedForExecution = true;
            for (PubPublishStatementEntity st : stmts) {
                long stmtId = st.getId();
                String ddlSql = st.getDdlSql();
                transaction.executeWithoutResult(tx -> {
                    requireOwnedLock(planId, lockOwner);
                    publishStatementMapper.markStatementRunning(stmtId);
                });

                ddlStarted = true;
                // The recovery job skips this lease row while this statement is being sent.
                // A worker which resumes after quarantine must fail the ownership check before any further DDL.
                StatementExecResult res = transaction.execute(tx -> {
                    requireOwnedLock(planId, lockOwner);
                    return introspector.executeDdlStatement(frozenDs.host(), frozenDs.port(), frozenDs.username(),
                            frozenDs.password(), currentMapping.physicalSchema(), ddlSql);
                });

                if (res.succeeded()) {
                    publishStatementMapper.update(null, Wrappers.<PubPublishStatementEntity>lambdaUpdate()
                            .set(PubPublishStatementEntity::getStatus, "SUCCEEDED")
                            .set(PubPublishStatementEntity::getDurationMs, res.durationMs())
                            .eq(PubPublishStatementEntity::getId, stmtId));
                } else if (res.outcomeUnknown()) {
                    quarantineReason = "Plan #" + planId + " statement outcome unknown: " + res.errorMessage();
                    publishStatementMapper.update(null, Wrappers.<PubPublishStatementEntity>lambdaUpdate()
                            .set(PubPublishStatementEntity::getStatus, "UNKNOWN")
                            .set(PubPublishStatementEntity::getDurationMs, res.durationMs())
                            .set(PubPublishStatementEntity::getErrorMsg, res.errorMessage())
                            .eq(PubPublishStatementEntity::getId, stmtId));
                    updatePlanStatus(planId, "EXECUTION_UNKNOWN", ctx.actorId());
                    return publishAndAuditService.getPublishPlan(ctx.tenantId(), planId);
                } else {
                    publishStatementMapper.update(null, Wrappers.<PubPublishStatementEntity>lambdaUpdate()
                            .set(PubPublishStatementEntity::getStatus, "FAILED")
                            .set(PubPublishStatementEntity::getDurationMs, res.durationMs())
                            .set(PubPublishStatementEntity::getErrorMsg, res.errorMessage())
                            .eq(PubPublishStatementEntity::getId, stmtId));
                    publishStatementMapper.update(null, Wrappers.<PubPublishStatementEntity>lambdaUpdate()
                            .set(PubPublishStatementEntity::getStatus, "SKIPPED")
                            .eq(PubPublishStatementEntity::getPublishPlanId, planId)
                            .eq(PubPublishStatementEntity::getStatus, "PENDING"));
                    updatePlanStatus(planId, "PARTIAL_FAILED", ctx.actorId());
                    safeToReleaseLock = true;
                    return publishAndAuditService.getPublishPlan(ctx.tenantId(), planId);
                }
            }

            // Post-execution verification + atomic pointer update
            IntrospectResult post = introspector.introspectTable(
                    frozenDs.host(), frozenDs.port(), frozenDs.username(), frozenDs.password(),
                    currentMapping.physicalSchema(), ver.tableName(), frozenDs.caseSensitivityMode());
            if (post.state() == IntrospectState.EXISTS && Objects.equals(post.schemaHash(), targetHash)) {
                transaction.executeWithoutResult(tx -> {
                    requireOwnedLock(planId, lockOwner);
                    boolean advanced = deploymentPointerService.tryAdvancePointer(
                            ctx.tenantId(), modelTableId, environmentId, baseDeployRev, frozenMappingVer,
                            modelVersionNo, targetHash, planId);
                    String finalStatus = advanced ? "SUCCEEDED" : "VERIFIED_STALE";
                    updatePlanStatus(planId, finalStatus, ctx.actorId());
                    auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "AUTO_EXECUTE_PLAN",
                            "PUBLISH_PLAN", String.valueOf(planId), "READY", finalStatus, null);
                });
                safeToReleaseLock = true;
            } else {
                quarantineReason = "Post-execution schema hash mismatch on plan #" + planId;
                updatePlanStatus(planId, "EXECUTION_UNKNOWN", ctx.actorId());
            }
            return publishAndAuditService.getPublishPlan(ctx.tenantId(), planId);
        } catch (RuntimeException ex) {
            quarantineReason = "Exception during plan #" + planId + ": " + ex.getMessage();
            if (claimedForExecution && !safeToReleaseLock) {
                finishInterruptedPlan(planId, ctx.actorId(), ddlStarted);
            }
            if (!ddlStarted) {
                safeToReleaseLock = true;
            }
            throw ex;
        } finally {
            if (safeToReleaseLock) {
                releaseTargetLock(ctx.tenantId(), frozenInstanceId, frozenTargetKey, planId);
            } else {
                markTargetQuarantined(ctx.tenantId(), planId, lockOwner, quarantineReason);
            }
        }
    }

    public PublishPlanView cancelPlan(RequestContext ctx, long planId) {
        return cancelPlanInTx(ctx, planId);
    }

    private PublishPlanView cancelPlanInTx(RequestContext ctx, long planId) {
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        return transaction.execute(status -> {
            PubPublishPlanEntity plan = publishPlanMapper.selectPlanForUpdate(
                    ctx.tenantId(), RoleGuard.DEFAULT_WORKSPACE_ID, planId);
            if (plan == null) {
                throw new DomainException(HttpStatus.NOT_FOUND, "物化单不存在或不属于当前工作空间: " + planId);
            }
            if (!CANCELLABLE_STATUSES.contains(plan.getStatus())) {
                throw new DomainException(HttpStatus.CONFLICT, "当前状态 [" + plan.getStatus() + "] 的发布单不允许撤销");
            }
            if (plan.getApprovalId() != null && PublishStatus.PENDING_APPROVAL.name().equals(plan.getStatus())) {
                Long sharedSiblings = publishPlanMapper.selectCount(Wrappers.<PubPublishPlanEntity>lambdaQuery()
                        .eq(PubPublishPlanEntity::getTenantId, ctx.tenantId())
                        .eq(PubPublishPlanEntity::getWorkspaceId, RoleGuard.DEFAULT_WORKSPACE_ID)
                        .eq(PubPublishPlanEntity::getApprovalId, plan.getApprovalId())
                        .eq(PubPublishPlanEntity::getStatus, PublishStatus.PENDING_APPROVAL.name())
                        .ne(PubPublishPlanEntity::getId, planId));
                if (sharedSiblings != null && sharedSiblings > 0L) {
                    throw new DomainException(HttpStatus.CONFLICT,
                            "发布单 #" + planId + " 已绑定共享批次审批 #" + plan.getApprovalId()
                                    + "，禁止单独撤销；请前往审批中心撤回该审批单或执行整批撤销");
                }
            }
            int updated = publishPlanMapper.update(null, Wrappers.<PubPublishPlanEntity>lambdaUpdate()
                    .set(PubPublishPlanEntity::getStatus, PublishStatus.CANCELLED.name())
                    .set(PubPublishPlanEntity::getUpdatedBy, ctx.actorId())
                    .eq(PubPublishPlanEntity::getTenantId, ctx.tenantId())
                    .eq(PubPublishPlanEntity::getWorkspaceId, RoleGuard.DEFAULT_WORKSPACE_ID)
                    .eq(PubPublishPlanEntity::getId, planId)
                    .in(PubPublishPlanEntity::getStatus, CANCELLABLE_STATUSES));
            if (updated == 0) {
                throw new DomainException(HttpStatus.CONFLICT, "当前状态的发布单不允许撤销");
            }
            if (plan.getApprovalId() != null && PublishStatus.PENDING_APPROVAL.name().equals(plan.getStatus())) {
                governanceService.cancelPendingApprovalIfBound(ctx, plan.getApprovalId(), "发布单 #" + planId + " 已撤销");
            }
            auditWriter.recordAudit(ctx.tenantId(), plan.getWorkspaceId(), ctx.actorId(), "CANCEL_PUBLISH_PLAN",
                    "PUBLISH_PLAN", String.valueOf(planId), plan.getStatus(), PublishStatus.CANCELLED.name(), null);
            return publishAndAuditService.getPublishPlan(ctx.tenantId(), planId);
        });
    }

    public List<TargetLockView> listTargetLocks(long tenantId) {
        return listTargetLocks(tenantId, RoleGuard.DEFAULT_WORKSPACE_ID);
    }

    public List<TargetLockView> listTargetLocks(long tenantId, long workspaceId) {
        return targetLockMapper.listWorkspaceTargetLocks(tenantId, workspaceId)
                .stream()
                .map(l -> new TargetLockView(
                        l.getId(), l.getPhysicalInstanceId(), l.getCanonicalTargetKey(),
                        l.getPublishPlanId(), l.getLockOwnerId(), l.getLockState(),
                        l.getLockedAt(), l.getLeaseExpireAt(), l.getQuarantineReason()))
                .toList();
    }

    public void clearQuarantine(RequestContext ctx, long lockId, String reason) {
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        if (reason == null || reason.isBlank()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "解除隔离必须填写人工核查说明");
        }
        QuarantinedLockDetailRow row = targetLockMapper.selectQuarantinedLockDetail(
                ctx.tenantId(), RoleGuard.DEFAULT_WORKSPACE_ID, lockId);
        if (row == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "未找到待核查隔离锁");
        }
        long physicalInstanceId = row.getPhysicalInstanceId();
        long datasourceId = row.getDatasourceId();
        long workspaceId = row.getWorkspaceId();
        String targetKey = row.getCanonicalTargetKey();
        // Always derive physicalDb & physicalTable from the FROZEN canonical_target_key (never mutable mdl_table.table_name!)
        FrozenMysqlTarget target = FrozenMysqlTarget.parse(targetKey);
        String physicalDb = target.database();
        String tableName = target.table();

        DatasourceWithSecret ds = envService.loadDatasourceSecret(ctx.tenantId(), datasourceId);
        if (ds.physicalInstanceId() != physicalInstanceId) {
            throw new DomainException(HttpStatus.CONFLICT, "数据源物理实例已变化，无法核查原发布目标");
        }
        // Perform remote JDBC checks OUTSIDE any local DB transaction to avoid holding connections/locks across network I/O
        boolean activeDdl;
        try {
            activeDdl = introspector.hasActiveDdlOnTable(ds.host(), ds.port(), ds.username(), ds.password(), physicalDb, tableName);
        } catch (Exception e) {
            throw new DomainException(HttpStatus.BAD_GATEWAY, "解除隔离失败：" + e.getMessage());
        }
        if (activeDdl) {
            throw new DomainException(HttpStatus.CONFLICT,
                    "检测到目标库仍有针对表 `" + physicalDb + "." + tableName + "` 的未结束 DDL 会话，请待其结束后再解除隔离");
        }

        IntrospectResult fresh = introspector.introspectTable(
                ds.host(), ds.port(), ds.username(), ds.password(), physicalDb, tableName, ds.caseSensitivityMode());
        if (fresh.state() == IntrospectState.INTROSPECTION_UNKNOWN) {
            throw new DomainException(HttpStatus.BAD_GATEWAY,
                    "解除隔离前重新采集目标表结构失败（INTROSPECTION_UNKNOWN）：" + fresh.errorMessage());
        }

        transaction.executeWithoutResult(status -> {
            publishAndAuditService.recordLiveSnapshot(ctx.tenantId(), physicalInstanceId, datasourceId, targetKey, fresh);
            int deleted = targetLockMapper.delete(Wrappers.<PubTargetLockEntity>lambdaQuery()
                    .eq(PubTargetLockEntity::getTenantId, ctx.tenantId())
                    .eq(PubTargetLockEntity::getId, lockId)
                    .eq(PubTargetLockEntity::getLockState, "QUARANTINED"));
            if (deleted == 0) {
                throw new DomainException(HttpStatus.CONFLICT, "隔离锁状态已变更，请刷新后重试");
            }
            auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "CLEAR_QUARANTINE_LOCK",
                    "TARGET_LOCK", String.valueOf(lockId), "QUARANTINED (" + targetKey + ")",
                    "RELEASED (" + fresh.state() + " / " + fresh.schemaHash() + ")", reason.trim());
        });
    }

    private int transitionReadyPlan(RequestContext ctx, long planId, String nextStatus) {
        return publishPlanMapper.update(null, Wrappers.<PubPublishPlanEntity>lambdaUpdate()
                .set(PubPublishPlanEntity::getStatus, nextStatus)
                .set(PubPublishPlanEntity::getExecMode, "DIRECT_EXEC")
                .set(PubPublishPlanEntity::getUpdatedBy, ctx.actorId())
                .eq(PubPublishPlanEntity::getTenantId, ctx.tenantId())
                .eq(PubPublishPlanEntity::getId, planId)
                .eq(PubPublishPlanEntity::getStatus, PublishStatus.READY.name()));
    }

    private void requireOwnedLock(long planId, String owner) {
        if (targetLockMapper.renewOwnedLock(planId, owner) != 1) {
            throw new DomainException(HttpStatus.CONFLICT, "目标锁已进入核查流程，请重新生成发布单");
        }
    }

    private void finishInterruptedPlan(long planId, String actor, boolean mayHaveExecuted) {
        publishPlanMapper.update(null, Wrappers.<PubPublishPlanEntity>lambdaUpdate()
                .set(PubPublishPlanEntity::getStatus, mayHaveExecuted ? "EXECUTION_UNKNOWN" : "PREFLIGHT_FAILED")
                .set(PubPublishPlanEntity::getUpdatedBy, actor)
                .eq(PubPublishPlanEntity::getId, planId)
                .eq(PubPublishPlanEntity::getStatus, "EXECUTING"));
        publishStatementMapper.update(null, Wrappers.<PubPublishStatementEntity>lambdaUpdate()
                .set(PubPublishStatementEntity::getStatus, mayHaveExecuted ? "UNKNOWN" : "SKIPPED")
                .eq(PubPublishStatementEntity::getPublishPlanId, planId)
                .eq(PubPublishStatementEntity::getStatus, "RUNNING"));
    }

    @Scheduled(fixedDelay = 30000)
    @Transactional
    public void quarantineExpiredTargets() {
        for (PubTargetLockEntity lock : targetLockMapper.lockExpiredTargets()) {
            targetLockMapper.update(null, Wrappers.<PubTargetLockEntity>lambdaUpdate()
                    .set(PubTargetLockEntity::getLockState, "QUARANTINED")
                    .set(PubTargetLockEntity::getQuarantineReason, "执行租约到期，请核查目标端并重新采集结构")
                    .eq(PubTargetLockEntity::getId, lock.getId()));
            finishInterruptedPlan(lock.getPublishPlanId(), "system", true);
            publishPlanMapper.update(null, Wrappers.<PubPublishPlanEntity>lambdaUpdate()
                    .set(PubPublishPlanEntity::getStatus, "PREFLIGHT_FAILED")
                    .eq(PubPublishPlanEntity::getId, lock.getPublishPlanId())
                    .eq(PubPublishPlanEntity::getStatus, "READY"));
        }
    }

    private void updatePlanStatus(long planId, String nextStatus, String actorId) {
        int updated = publishPlanMapper.update(null, Wrappers.<PubPublishPlanEntity>lambdaUpdate()
                .set(PubPublishPlanEntity::getStatus, nextStatus)
                .set(PubPublishPlanEntity::getUpdatedBy, actorId)
                .eq(PubPublishPlanEntity::getId, planId)
                .eq(PubPublishPlanEntity::getStatus, "EXECUTING"));
        if (updated != 1) throw new DomainException(HttpStatus.CONFLICT, "执行状态已变化，请核查发布单");
    }

    private void acquireTargetLock(long tenantId, long physicalInstanceId, String targetKey, long planId, String owner) {
        try {
            targetLockMapper.insertActiveLock(tenantId, physicalInstanceId, targetKey, planId, owner);
        } catch (DuplicateKeyException e) {
            throw new DomainException(HttpStatus.CONFLICT,
                    "目标表 [" + targetKey + "] 正在执行其他发布单或处于 QUARANTINED 待核查隔离态，请先核查后再试");
        }
    }

    private void markTargetQuarantined(long tenantId, long planId, String owner, String reason) {
        try {
            targetLockMapper.update(null, Wrappers.<PubTargetLockEntity>lambdaUpdate()
                    .set(PubTargetLockEntity::getLockState, "QUARANTINED")
                    .set(PubTargetLockEntity::getQuarantineReason, reason)
                    .eq(PubTargetLockEntity::getTenantId, tenantId)
                    .eq(PubTargetLockEntity::getPublishPlanId, planId)
                    .eq(PubTargetLockEntity::getLockOwnerId, owner));
        } catch (Exception ignored) {
            // Even if meta DB is unreachable, leave the lock row intact (do NOT release it!)
        }
    }

    private void releaseTargetLock(long tenantId, long physicalInstanceId, String targetKey, long planId) {
        targetLockMapper.delete(Wrappers.<PubTargetLockEntity>lambdaQuery()
                .eq(PubTargetLockEntity::getTenantId, tenantId)
                .eq(PubTargetLockEntity::getPhysicalInstanceId, physicalInstanceId)
                .eq(PubTargetLockEntity::getCanonicalTargetKey, targetKey)
                .eq(PubTargetLockEntity::getPublishPlanId, planId)
                .eq(PubTargetLockEntity::getLockState, "ACTIVE"));
    }
}
