package com.datamodeling.publish.service;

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
import com.datamodeling.modeling.service.ModelingService;
import com.datamodeling.modeling.service.ModelingService.ModelVersionSnapshot;
import com.datamodeling.publish.service.PublishAndAuditService.PublishPlanView;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Controlled auto-execution engine with:
 * - Frozen target & mapping identity verification (prevents check-B-mutate-A bugs)
 * - Fail-closed QUARANTINED target lock (lock is ONLY released on confirmed safe outcomes)
 * - Atomic DeploymentPointerService updates
 */
@Service
public class AutoExecuteService {

    private final JdbcTemplate jdbcTemplate;
    private final EnvironmentService envService;
    private final ModelingService modelingService;
    private final Mysql8Dialect mysql8Dialect;
    private final Mysql8JdbcIntrospector introspector;
    private final PublishAndAuditService publishAndAuditService;
    private final DeploymentPointerService deploymentPointerService;
    private final AuditAndOutboxWriter auditWriter;

    public AutoExecuteService(
            JdbcTemplate jdbcTemplate,
            EnvironmentService envService,
            ModelingService modelingService,
            Mysql8Dialect mysql8Dialect,
            Mysql8JdbcIntrospector introspector,
            PublishAndAuditService publishAndAuditService,
            DeploymentPointerService deploymentPointerService,
            AuditAndOutboxWriter auditWriter
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.envService = envService;
        this.modelingService = modelingService;
        this.mysql8Dialect = mysql8Dialect;
        this.introspector = introspector;
        this.publishAndAuditService = publishAndAuditService;
        this.deploymentPointerService = deploymentPointerService;
        this.auditWriter = auditWriter;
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

    public PublishPlanView executePlan(RequestContext ctx, long planId, boolean confirmHighRisk) {
        Map<String, Object> plan = jdbcTemplate.queryForMap("""
                SELECT p.id, p.workspace_id, p.model_table_id, p.model_version_no, p.environment_id,
                       p.env_mapping_version, p.base_deployment_revision, p.physical_instance_id,
                       p.datasource_id, p.canonical_target_key, p.baseline_schema_hash, p.target_schema_hash,
                       p.max_data_risk, p.max_runtime_impact, p.status, e.env_code, e.control_mode, e.high_risk_policy
                FROM pub_publish_plan p
                JOIN env_environment e ON e.id = p.environment_id
                WHERE p.tenant_id = ? AND p.id = ?
                """, ctx.tenantId(), planId);

        String envCode = (String) plan.get("env_code");
        String controlMode = (String) plan.get("control_mode");
        boolean isControlled = !EnvironmentService.MODE_DIRECT.equalsIgnoreCase(controlMode);
        if (isControlled || "PROD".equalsIgnoreCase(envCode)) {
            RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        } else {
            RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        }

        if (EnvironmentService.MODE_CONTROLLED_EXPORT_ONLY.equalsIgnoreCase(controlMode)) {
            throw new DomainException(HttpStatus.FORBIDDEN,
                    "当前环境 [" + envCode + "] 已配置为「受控环境（仅导出 SQL）」，禁止平台直连执行 DDL，请导出脚本交外部执行后回来核验");
        }

        String status = (String) plan.get("status");
        if (!"READY".equals(status)) {
            throw new DomainException(HttpStatus.CONFLICT, "仅 READY 状态的发布单支持受控自动执行，当前状态：" + status);
        }

        String maxDataRisk = (String) plan.get("max_data_risk");
        String maxRuntimeImpact = (String) plan.get("max_runtime_impact");
        String highRiskPolicy = (String) plan.get("high_risk_policy");
        boolean highRisk = "BREAKING".equals(maxDataRisk) || "HIGH_LOCK_OR_REBUILD".equals(maxRuntimeImpact);

        if (highRisk && ("BLOCK_EXPORT_ONLY".equals(highRiskPolicy) || isControlled)) {
            throw new DomainException(HttpStatus.FORBIDDEN,
                    "当前受控环境策略禁止直连执行高危/高锁表风险 DDL（" + maxDataRisk + " / " + maxRuntimeImpact + "），请走导出脚本人工执行与核验");
        }
        if (highRisk && !confirmHighRisk) {
            throw new DomainException(HttpStatus.PRECONDITION_REQUIRED,
                    "检测到高危变更（" + maxDataRisk + " / " + maxRuntimeImpact + "），需要二次确认后方可自动执行");
        }

        long workspaceId = ((Number) plan.get("workspace_id")).longValue();
        long modelTableId = ((Number) plan.get("model_table_id")).longValue();
        int modelVersionNo = ((Number) plan.get("model_version_no")).intValue();
        long environmentId = ((Number) plan.get("environment_id")).longValue();
        long frozenInstanceId = ((Number) plan.get("physical_instance_id")).longValue();
        long frozenDatasourceId = ((Number) plan.get("datasource_id")).longValue();
        String frozenTargetKey = (String) plan.get("canonical_target_key");
        String baselineHash = (String) plan.get("baseline_schema_hash");
        String targetHash = (String) plan.get("target_schema_hash");
        int frozenMappingVer = ((Number) plan.get("env_mapping_version")).intValue();
        int baseDeployRev = ((Number) plan.get("base_deployment_revision")).intValue();

        String lockOwner = ctx.actorId() + "@" + UUID.randomUUID().toString().substring(0, 8);
        acquireTargetLock(ctx.tenantId(), frozenInstanceId, frozenTargetKey, planId, lockOwner);

        // Fail-closed: ONLY set true when we have 100% certainty no in-flight/unrecorded DDL remains
        boolean safeToReleaseLock = false;
        boolean ddlStarted = false;
        String quarantineReason = "Unexpected error during DDL execution for plan #" + planId;

        try {
            ModelVersionSnapshot ver = modelingService.getVersion(ctx.tenantId(), modelTableId, modelVersionNo);
            DbMappingView currentMapping = envService.listDbMappings(ctx.tenantId(), workspaceId).stream()
                    .filter(m -> m.environmentId() == environmentId && m.logicalDbName().equals(ver.logicalDbName()))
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
                jdbcTemplate.update("UPDATE pub_publish_plan SET status = 'PREFLIGHT_FAILED', exec_mode = 'AUTO', updated_by = ? WHERE id = ?",
                        ctx.actorId(), planId);
                auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "AUTO_EXECUTE_MAPPING_DRIFT",
                        "PUBLISH_PLAN", String.valueOf(planId), frozenTargetKey + "@v" + frozenMappingVer,
                        String.valueOf(currentTargetKey), "Frozen target or mapping changed; aborted before execution");
                safeToReleaseLock = true;
                return publishAndAuditService.getPublishPlan(ctx.tenantId(), planId);
            }

            // Pre-Flight live introspection on the verified frozen target
            IntrospectResult preflight = introspector.introspectTable(
                    frozenDs.host(), frozenDs.port(), frozenDs.username(), frozenDs.password(),
                    currentMapping.physicalSchema(), ver.tableName(), frozenDs.caseSensitivityMode());
            if (preflight.state() == IntrospectState.INTROSPECTION_UNKNOWN
                    || !Objects.equals(preflight.schemaHash(), baselineHash)) {
                jdbcTemplate.update("UPDATE pub_publish_plan SET status = 'PREFLIGHT_FAILED', exec_mode = 'AUTO', updated_by = ? WHERE id = ?",
                        ctx.actorId(), planId);
                auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "AUTO_EXECUTE_PREFLIGHT_FAILED",
                        "PUBLISH_PLAN", String.valueOf(planId), baselineHash, preflight.schemaHash(), "Pre-flight fingerprint mismatch");
                safeToReleaseLock = true;
                return publishAndAuditService.getPublishPlan(ctx.tenantId(), planId);
            }

            jdbcTemplate.update("UPDATE pub_publish_plan SET status = 'EXECUTING', exec_mode = 'AUTO', updated_by = ? WHERE id = ?",
                    ctx.actorId(), planId);

            List<Map<String, Object>> stmts = jdbcTemplate.queryForList("""
                    SELECT id, seq_no, ddl_sql FROM pub_publish_statement
                    WHERE tenant_id = ? AND publish_plan_id = ? ORDER BY seq_no ASC
                    """, ctx.tenantId(), planId);

            ddlStarted = true;
            for (Map<String, Object> st : stmts) {
                long stmtId = ((Number) st.get("id")).longValue();
                String ddlSql = (String) st.get("ddl_sql");
                jdbcTemplate.update("UPDATE pub_publish_statement SET status = 'RUNNING', executed_at = CURRENT_TIMESTAMP(3) WHERE id = ?", stmtId);

                StatementExecResult res = introspector.executeDdlStatement(
                        frozenDs.host(), frozenDs.port(), frozenDs.username(), frozenDs.password(),
                        currentMapping.physicalSchema(), ddlSql);

                if (res.succeeded()) {
                    jdbcTemplate.update("UPDATE pub_publish_statement SET status = 'SUCCEEDED', duration_ms = ? WHERE id = ?",
                            res.durationMs(), stmtId);
                } else if (res.outcomeUnknown()) {
                    quarantineReason = "Plan #" + planId + " statement outcome unknown: " + res.errorMessage();
                    jdbcTemplate.update("UPDATE pub_publish_statement SET status = 'UNKNOWN', duration_ms = ?, error_msg = ? WHERE id = ?",
                            res.durationMs(), res.errorMessage(), stmtId);
                    jdbcTemplate.update("UPDATE pub_publish_plan SET status = 'EXECUTION_UNKNOWN', updated_by = ? WHERE id = ?",
                            ctx.actorId(), planId);
                    return publishAndAuditService.getPublishPlan(ctx.tenantId(), planId);
                } else {
                    jdbcTemplate.update("UPDATE pub_publish_statement SET status = 'FAILED', duration_ms = ?, error_msg = ? WHERE id = ?",
                            res.durationMs(), res.errorMessage(), stmtId);
                    jdbcTemplate.update("UPDATE pub_publish_statement SET status = 'SKIPPED' WHERE publish_plan_id = ? AND status = 'PENDING'", planId);
                    jdbcTemplate.update("UPDATE pub_publish_plan SET status = 'PARTIAL_FAILED', updated_by = ? WHERE id = ?",
                            ctx.actorId(), planId);
                    safeToReleaseLock = true;
                    return publishAndAuditService.getPublishPlan(ctx.tenantId(), planId);
                }
            }

            // Post-execution verification + atomic pointer update
            IntrospectResult post = introspector.introspectTable(
                    frozenDs.host(), frozenDs.port(), frozenDs.username(), frozenDs.password(),
                    currentMapping.physicalSchema(), ver.tableName(), frozenDs.caseSensitivityMode());
            if (post.state() == IntrospectState.EXISTS && Objects.equals(post.schemaHash(), targetHash)) {
                boolean advanced = deploymentPointerService.tryAdvancePointer(
                        ctx.tenantId(), modelTableId, environmentId, baseDeployRev, frozenMappingVer,
                        modelVersionNo, targetHash, planId);
                String finalStatus = advanced ? "SUCCEEDED" : "VERIFIED_STALE";
                jdbcTemplate.update("UPDATE pub_publish_plan SET status = ?, updated_by = ? WHERE id = ?",
                        finalStatus, ctx.actorId(), planId);
                auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "AUTO_EXECUTE_PLAN",
                        "PUBLISH_PLAN", String.valueOf(planId), "READY", finalStatus, null);
                safeToReleaseLock = true;
            } else {
                quarantineReason = "Post-execution schema hash mismatch on plan #" + planId;
                jdbcTemplate.update("UPDATE pub_publish_plan SET status = 'EXECUTION_UNKNOWN', updated_by = ? WHERE id = ?",
                        ctx.actorId(), planId);
            }
            return publishAndAuditService.getPublishPlan(ctx.tenantId(), planId);
        } catch (RuntimeException ex) {
            quarantineReason = "Exception during plan #" + planId + ": " + ex.getMessage();
            if (!ddlStarted) {
                safeToReleaseLock = true;
            }
            throw ex;
        } finally {
            if (safeToReleaseLock) {
                releaseTargetLock(ctx.tenantId(), frozenInstanceId, frozenTargetKey, planId);
            } else {
                markTargetQuarantined(ctx.tenantId(), frozenInstanceId, frozenTargetKey, quarantineReason);
            }
        }
    }

    @Transactional
    public PublishPlanView cancelPlan(RequestContext ctx, long planId) {
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        int updated = jdbcTemplate.update("""
                UPDATE pub_publish_plan SET status = 'CANCELLED', updated_by = ?
                WHERE tenant_id = ? AND id = ? AND status IN ('DRAFT', 'READY', 'EXPORTED', 'VERIFY_FAILED')
                """, ctx.actorId(), ctx.tenantId(), planId);
        if (updated == 0) {
            throw new DomainException(HttpStatus.CONFLICT, "当前状态的发布单不允许撤销");
        }
        return publishAndAuditService.getPublishPlan(ctx.tenantId(), planId);
    }

    public List<TargetLockView> listTargetLocks(long tenantId) {
        return jdbcTemplate.query("""
                SELECT id, physical_instance_id, canonical_target_key, publish_plan_id, lock_owner_id,
                       lock_state, locked_at, lease_expire_at, quarantine_reason
                FROM pub_target_lock WHERE tenant_id = ? ORDER BY locked_at DESC
                """, (rs, r) -> {
            Timestamp lt = rs.getTimestamp("locked_at");
            Timestamp et = rs.getTimestamp("lease_expire_at");
            return new TargetLockView(
                    rs.getLong("id"), rs.getLong("physical_instance_id"), rs.getString("canonical_target_key"),
                    rs.getLong("publish_plan_id"), rs.getString("lock_owner_id"), rs.getString("lock_state"),
                    lt == null ? null : lt.toLocalDateTime(), et == null ? null : et.toLocalDateTime(),
                    rs.getString("quarantine_reason")
            );
        }, tenantId);
    }

    @Transactional
    public void clearQuarantine(RequestContext ctx, long lockId, String reason) {
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        int deleted = jdbcTemplate.update(
                "DELETE FROM pub_target_lock WHERE tenant_id = ? AND id = ? AND lock_state = 'QUARANTINED'",
                ctx.tenantId(), lockId);
        if (deleted == 0) {
            throw new DomainException(HttpStatus.NOT_FOUND, "未找到待核查隔离锁");
        }
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "CLEAR_QUARANTINE_LOCK",
                "TARGET_LOCK", String.valueOf(lockId), "QUARANTINED", "RELEASED", reason);
    }

    private void acquireTargetLock(long tenantId, long physicalInstanceId, String targetKey, long planId, String owner) {
        try {
            jdbcTemplate.update("""
                    INSERT INTO pub_target_lock
                      (tenant_id, physical_instance_id, canonical_target_key, publish_plan_id, lock_owner_id, lock_state, lease_expire_at)
                    VALUES (?, ?, ?, ?, ?, 'ACTIVE', DATE_ADD(CURRENT_TIMESTAMP(3), INTERVAL 5 MINUTE))
                    """, tenantId, physicalInstanceId, targetKey, planId, owner);
        } catch (DuplicateKeyException e) {
            throw new DomainException(HttpStatus.CONFLICT,
                    "目标表 [" + targetKey + "] 正在执行其他发布单或处于 QUARANTINED 待核查隔离态，请先核查后再试");
        }
    }

    private void markTargetQuarantined(long tenantId, long physicalInstanceId, String targetKey, String reason) {
        try {
            jdbcTemplate.update("""
                    UPDATE pub_target_lock SET lock_state = 'QUARANTINED', quarantine_reason = ?
                    WHERE tenant_id = ? AND physical_instance_id = ? AND canonical_target_key = ?
                    """, reason, tenantId, physicalInstanceId, targetKey);
        } catch (Exception ignored) {
            // Even if meta DB is unreachable, leave the lock row intact (do NOT release it!)
        }
    }

    private void releaseTargetLock(long tenantId, long physicalInstanceId, String targetKey, long planId) {
        jdbcTemplate.update("""
                DELETE FROM pub_target_lock
                WHERE tenant_id = ? AND physical_instance_id = ? AND canonical_target_key = ?
                  AND publish_plan_id = ? AND lock_state = 'ACTIVE'
                """, tenantId, physicalInstanceId, targetKey, planId);
    }
}
