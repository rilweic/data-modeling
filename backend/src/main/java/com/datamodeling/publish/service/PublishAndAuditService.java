package com.datamodeling.publish.service;

import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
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
import com.datamodeling.modeling.service.ModelingService;
import com.datamodeling.modeling.service.ModelingService.LayerView;
import com.datamodeling.modeling.service.ModelingService.ModelColumnInput;
import com.datamodeling.modeling.service.ModelingService.ModelVersionSnapshot;
import com.datamodeling.publish.domain.PublishStateMachine;
import com.datamodeling.publish.domain.PublishStateMachine.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class PublishAndAuditService {

    private final JdbcTemplate jdbcTemplate;
    private final ModelingService modelingService;
    private final EnvironmentService envService;
    private final Mysql8Dialect mysql8Dialect;
    private final Mysql8JdbcIntrospector introspector;
    private final DeploymentPointerService deploymentPointerService;
    private final AuditAndOutboxWriter auditWriter;
    private final ObjectMapper objectMapper;
    private final PublishStateMachine stateMachine = new PublishStateMachine();

    public PublishAndAuditService(
            JdbcTemplate jdbcTemplate,
            ModelingService modelingService,
            EnvironmentService envService,
            Mysql8Dialect mysql8Dialect,
            Mysql8JdbcIntrospector introspector,
            DeploymentPointerService deploymentPointerService,
            AuditAndOutboxWriter auditWriter,
            ObjectMapper objectMapper
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.modelingService = modelingService;
        this.envService = envService;
        this.mysql8Dialect = mysql8Dialect;
        this.introspector = introspector;
        this.deploymentPointerService = deploymentPointerService;
        this.auditWriter = auditWriter;
        this.objectMapper = objectMapper;
    }

    public record PublishStatementView(int seqNo, String ddlSql, String dataRisk, String runtimeImpact, String status) {}

    public record PublishPlanView(
            long id,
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
                ModelVersionSnapshot ver = modelingService.getVersion(ctx.tenantId(), tbl.id(), verNo);
                if (!"MYSQL".equalsIgnoreCase(ver.engineType())) {
                    errCnt++;
                    out.add(new MaterializePreviewItem(
                            tbl.id(), tbl.tableName(), tbl.cnName(), verNo, depVer, null,
                            "ERROR", "SAFE", "INSTANT", false,
                            "当前仅支持 MySQL 8.0 真实采集与物化，引擎 [" + ver.engineType() + "] 暂未接入", List.of()));
                    continue;
                }
                DbMappingView mapping = mappings.stream()
                        .filter(m -> m.environmentId() == environmentId && m.logicalDbName().equals(ver.logicalDbName()))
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
                DatasourceWithSecret ds = envService.loadDatasourceSecret(ctx.tenantId(), mapping.datasourceId());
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

                CanonicalTableSchema targetSchema = modelingService.toCanonicalSchema(ver.tableName(), ver.dbComment(), ver.columns());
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
                        .map(s -> new PublishStatementView(s.seqNo(), s.ddlSql(), s.dataRisk().name(), s.runtimeImpact().name(), "PREVIEW"))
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

    private Optional<PublishPlanView> createPublishPlanInternal(
            RequestContext ctx, long workspaceId, long modelTableId,
            int modelVersionNo, long environmentId, boolean skipIfNoDiff,
            Long batchId, String execMode
    ) {
        ModelVersionSnapshot ver = modelingService.getVersion(ctx.tenantId(), modelTableId, modelVersionNo);
        if (!"MYSQL".equalsIgnoreCase(ver.engineType())) {
            throw new DomainException(HttpStatus.NOT_IMPLEMENTED,
                    "当前版本仅开放 MySQL 8.0 的真实采集与物化闭环，引擎 [" + ver.engineType() + "] 尚未接入端到端物化");
        }
        DbMappingView mapping = envService.listDbMappings(ctx.tenantId(), workspaceId).stream()
                .filter(m -> m.environmentId() == environmentId && m.logicalDbName().equals(ver.logicalDbName()))
                .findFirst()
                .orElseThrow(() -> new DomainException(HttpStatus.BAD_REQUEST,
                        "当前环境未配置逻辑库 [" + ver.logicalDbName() + "] 的物理数据源映射，请先到「数据源与环境」配置"));

        DatasourceWithSecret ds = envService.loadDatasourceSecret(ctx.tenantId(), mapping.datasourceId());
        String targetKey = mysql8Dialect.normalizeTargetKey(mapping.physicalSchema(), null, ver.tableName(), ds.caseSensitivityMode());

        // Single-owner check on physical target
        enforceSingleOwner(ctx, ds.physicalInstanceId(), targetKey, modelTableId, environmentId);

        // Live MySQL 8.0 introspection
        IntrospectResult live = introspector.introspectTable(
                ds.host(), ds.port(), ds.username(), ds.password(),
                mapping.physicalSchema(), ver.tableName(), ds.caseSensitivityMode());
        long snapshotId = saveLiveSnapshot(ctx.tenantId(), ds.physicalInstanceId(), ds.id(), targetKey, live);

        if (live.state() == IntrospectState.INTROSPECTION_UNKNOWN) {
            throw new DomainException(HttpStatus.BAD_GATEWAY,
                    "无法采集目标表结构 (INTROSPECTION_UNKNOWN)，已阻断生成物化单：" + live.errorMessage());
        }

        CanonicalTableSchema targetSchema = modelingService.toCanonicalSchema(ver.tableName(), ver.dbComment(), ver.columns());
        DiffPlan diff = mysql8Dialect.planDiff(mapping.physicalSchema(), live.schema(), targetSchema);

        if (skipIfNoDiff && diff.statements().isEmpty()) {
            return Optional.empty();
        }

        EnvDeploymentState currentDeploy = deploymentPointerService.load(ctx.tenantId(), modelTableId, environmentId);
        int baseRevision = currentDeploy == null ? 0 : currentDeploy.deploymentRevision();

        KeyHolder kh = new GeneratedKeyHolder();
        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO pub_publish_plan
                      (tenant_id, workspace_id, batch_id, plan_type, model_table_id, model_version_no, environment_id,
                       env_mapping_version, base_deployment_revision, physical_instance_id, datasource_id,
                       canonical_target_key, baseline_snapshot_id, baseline_schema_hash, target_schema_hash,
                       max_data_risk, max_runtime_impact, exec_mode, status, created_by, updated_by)
                    VALUES (?, ?, ?, 'NORMAL', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'READY', ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, ctx.tenantId());
            ps.setLong(2, workspaceId);
            if (batchId == null) ps.setNull(3, java.sql.Types.BIGINT);
            else ps.setLong(3, batchId);
            ps.setLong(4, modelTableId);
            ps.setInt(5, modelVersionNo);
            ps.setLong(6, environmentId);
            ps.setInt(7, mapping.mappingVersion());
            ps.setInt(8, baseRevision);
            ps.setLong(9, ds.physicalInstanceId());
            ps.setLong(10, ds.id());
            ps.setString(11, targetKey);
            ps.setLong(12, snapshotId);
            ps.setString(13, live.schemaHash());
            ps.setString(14, ver.canonicalSchemaHash());
            ps.setString(15, diff.maxDataRisk().name());
            ps.setString(16, diff.maxRuntimeImpact().name());
            ps.setString(17, execMode != null ? execMode : "EXPORT_MANUAL");
            ps.setString(18, ctx.actorId());
            ps.setString(19, ctx.actorId());
            return ps;
        }, kh);

        long planId = kh.getKey().longValue();
        for (DdlStatement stmt : diff.statements()) {
            jdbcTemplate.update("""
                    INSERT INTO pub_publish_statement
                      (tenant_id, publish_plan_id, seq_no, ddl_sql, data_risk, runtime_impact, status)
                    VALUES (?, ?, ?, ?, ?, ?, 'PENDING')
                    """, ctx.tenantId(), planId, stmt.seqNo(), stmt.ddlSql(),
                    stmt.dataRisk().name(), stmt.runtimeImpact().name());
        }

        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "CREATE_PUBLISH_PLAN",
                "PUBLISH_PLAN", String.valueOf(planId), null, targetKey + " v" + modelVersionNo, null);
        return Optional.of(getPublishPlan(ctx.tenantId(), planId));
    }

    public BatchCreationOutput createBatchAndPlans(
            RequestContext ctx, long workspaceId, long environmentId,
            List<BatchPlanItemInput> items, String execMode, String remark, boolean exportImmediately
    ) {
        if (items == null || items.isEmpty()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "请至少选择一张已定版模型表");
        }
        var tableMap = modelingService.listModelTables(ctx.tenantId(), workspaceId).stream()
                .collect(Collectors.toMap(ModelingService.ModelTableSummary::id, t -> t));

        // Create batch row first so plans attach to it; delete if 0 plans created
        String tempBatchNo = "MAT-TMP-" + UUID.randomUUID().toString().substring(0, 8);
        KeyHolder kh = new GeneratedKeyHolder();
        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO pub_batch
                      (tenant_id, workspace_id, batch_no, environment_id, exec_mode, remark, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, ctx.tenantId());
            ps.setLong(2, workspaceId);
            ps.setString(3, tempBatchNo);
            ps.setLong(4, environmentId);
            ps.setString(5, execMode);
            ps.setString(6, remark == null || remark.isBlank() ? null : remark.trim());
            ps.setString(7, ctx.actorId());
            ps.setString(8, ctx.actorId());
            return ps;
        }, kh);
        long batchId = kh.getKey().longValue();
        String finalBatchNo = "MAT-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"))
                + "-" + String.format("%04d", batchId);
        jdbcTemplate.update("UPDATE pub_batch SET batch_no = ? WHERE id = ?", finalBatchNo, batchId);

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
                Optional<PublishPlanView> plan = createPublishPlanInternal(
                        ctx, workspaceId, item.modelTableId(), verNo, environmentId, true, batchId, execMode);
                if (plan.isPresent()) {
                    PublishPlanView p = exportImmediately ? exportPlan(ctx, plan.get().id()) : plan.get();
                    created.add(p);
                } else {
                    skippedTables.add(tName + " (v" + verNo + " 线上已一致)");
                }
            } catch (Exception ex) {
                errors.add(tName + ": " + (ex.getMessage() != null ? ex.getMessage() : "生成物化单失败"));
            }
        }

        if (created.isEmpty()) {
            jdbcTemplate.update("DELETE FROM pub_batch WHERE id = ?", batchId);
            return new BatchCreationOutput(null, List.of(), skippedTables, errors);
        }

        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "CREATE_PUBLISH_BATCH",
                "PUBLISH_BATCH", String.valueOf(batchId), null, finalBatchNo + " (" + created.size() + " tables)", remark);
        return new BatchCreationOutput(batchId, created, skippedTables, errors);
    }

    public List<PublishBatchView> listBatches(long tenantId, long workspaceId) {
        var envMap = envService.listEnvironments(tenantId, workspaceId).stream()
                .collect(Collectors.toMap(EnvironmentView::id, e -> e));

        List<Map<String, Object>> batchRows = jdbcTemplate.queryForList("""
                SELECT id, batch_no, environment_id, exec_mode, remark, created_by, created_at
                FROM pub_batch
                WHERE tenant_id = ? AND workspace_id = ?
                ORDER BY id DESC
                """, tenantId, workspaceId);

        List<Map<String, Object>> planMetaRows = jdbcTemplate.queryForList("""
                SELECT id, batch_id, created_by
                FROM pub_publish_plan
                WHERE tenant_id = ? AND workspace_id = ?
                ORDER BY id DESC
                """, tenantId, workspaceId);

        Map<Long, List<PublishPlanView>> byBatch = new LinkedHashMap<>();
        List<PublishBatchView> out = new ArrayList<>();

        for (Map<String, Object> pm : planMetaRows) {
            long planId = ((Number) pm.get("id")).longValue();
            Number bIdNum = (Number) pm.get("batch_id");
            PublishPlanView pv = getPublishPlan(tenantId, planId);
            if (bIdNum != null) {
                byBatch.computeIfAbsent(bIdNum.longValue(), k -> new ArrayList<>()).add(pv);
            } else {
                // Legacy plan created before V5 pub_batch -> present cleanly as single-plan batch
                EnvironmentView env = envMap.get(pv.environmentId());
                String createdBy = (String) pm.get("created_by");
                out.add(buildBatchView(
                        -pv.id(), "#" + pv.id(), pv.environmentId(),
                        env != null ? env.envCode() : pv.envCode(),
                        env != null ? env.envName() : pv.envCode(),
                        env != null ? env.controlMode() : EnvironmentService.MODE_DIRECT,
                        pv.execMode(), null, createdBy, pv.createdAt(), List.of(pv)));
            }
        }

        for (Map<String, Object> br : batchRows) {
            long bid = ((Number) br.get("id")).longValue();
            List<PublishPlanView> plans = byBatch.getOrDefault(bid, List.of());
            if (plans.isEmpty()) continue;
            long envId = ((Number) br.get("environment_id")).longValue();
            EnvironmentView env = envMap.get(envId);
            out.add(buildBatchView(
                    bid, (String) br.get("batch_no"), envId,
                    env != null ? env.envCode() : plans.get(0).envCode(),
                    env != null ? env.envName() : plans.get(0).envCode(),
                    env != null ? env.controlMode() : EnvironmentService.MODE_DIRECT,
                    (String) br.get("exec_mode"),
                    (String) br.get("remark"),
                    (String) br.get("created_by"),
                    toLocalDateTime(br.get("created_at")),
                    plans));
        }

        out.sort(Comparator.comparing(PublishBatchView::createdAt, Comparator.nullsLast(Comparator.reverseOrder())));
        return out;
    }

    public PublishBatchView getBatch(long tenantId, long batchId) {
        if (batchId < 0) {
            PublishPlanView pv = getPublishPlan(tenantId, -batchId);
            EnvironmentView env = envService.getEnvironment(tenantId, pv.environmentId());
            String createdBy = jdbcTemplate.queryForObject(
                    "SELECT created_by FROM pub_publish_plan WHERE tenant_id = ? AND id = ?",
                    String.class, tenantId, pv.id());
            return buildBatchView(
                    -pv.id(), "#" + pv.id(), pv.environmentId(), env.envCode(), env.envName(), env.controlMode(),
                    pv.execMode(), null, createdBy, pv.createdAt(), List.of(pv));
        }
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT id, batch_no, environment_id, exec_mode, remark, created_by, created_at
                FROM pub_batch WHERE tenant_id = ? AND id = ?
                """, tenantId, batchId);
        if (rows.isEmpty()) {
            throw new DomainException(HttpStatus.NOT_FOUND, "物化批次不存在: " + batchId);
        }
        Map<String, Object> br = rows.get(0);
        long envId = ((Number) br.get("environment_id")).longValue();
        EnvironmentView env = envService.getEnvironment(tenantId, envId);
        List<Long> planIds = jdbcTemplate.queryForList(
                "SELECT id FROM pub_publish_plan WHERE tenant_id = ? AND batch_id = ? ORDER BY id ASC",
                Long.class, tenantId, batchId);
        List<PublishPlanView> plans = planIds.stream().map(id -> getPublishPlan(tenantId, id)).toList();
        return buildBatchView(
                batchId, (String) br.get("batch_no"), envId, env.envCode(), env.envName(), env.controlMode(),
                (String) br.get("exec_mode"), (String) br.get("remark"), (String) br.get("created_by"),
                toLocalDateTime(br.get("created_at")), plans);
    }

    private LocalDateTime toLocalDateTime(Object v) {
        if (v == null) return null;
        if (v instanceof LocalDateTime ldt) return ldt;
        if (v instanceof Timestamp ts) return ts.toLocalDateTime();
        return null;
    }

    public List<Long> listPlanIdsInBatch(long tenantId, long batchId) {
        if (batchId < 0) {
            return List.of(-batchId);
        }
        return jdbcTemplate.queryForList(
                "SELECT id FROM pub_publish_plan WHERE tenant_id = ? AND batch_id = ? ORDER BY id ASC",
                Long.class, tenantId, batchId);
    }

    private PublishBatchView buildBatchView(
            long id, String batchNo, long envId, String envCode, String envName, String controlMode,
            String execMode, String remark, String createdBy, LocalDateTime createdAt, List<PublishPlanView> plans
    ) {
        int ok = 0, pendingVerify = 0, ready = 0, failed = 0, cancelled = 0;
        for (PublishPlanView p : plans) {
            switch (p.status()) {
                case "SUCCEEDED", "VERIFIED_SUCCEEDED", "VERIFIED_STALE" -> ok++;
                case "EXPORTED", "EXECUTING", "NEEDS_APPROVAL" -> pendingVerify++;
                case "READY" -> ready++;
                case "CANCELLED" -> cancelled++;
                default -> failed++;
            }
        }
        String overall;
        if (pendingVerify > 0) overall = "PENDING_VERIFY";
        else if (ready > 0) overall = "READY";
        else if (failed > 0 && ok > 0) overall = "PARTIAL_FAILED";
        else if (failed > 0) overall = "FAILED";
        else if (cancelled == plans.size() && !plans.isEmpty()) overall = "CANCELLED";
        else overall = "COMPLETED";

        return new PublishBatchView(
                id, batchNo, envId, envCode, envName, controlMode, execMode, remark, overall,
                plans.size(), ok, pendingVerify, failed, cancelled, createdBy, createdAt, plans);
    }

    public BatchCreatePlanResult createPublishPlansBatch(
            RequestContext ctx, long workspaceId, long environmentId,
            List<BatchPlanItemInput> items, boolean skipIfNoDiff
    ) {
        if (items == null || items.isEmpty()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "请至少选择一张已定版模型表");
        }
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
                Optional<PublishPlanView> plan = createPublishPlanInternal(
                        ctx, workspaceId, item.modelTableId(), verNo, environmentId, skipIfNoDiff, null, "EXPORT_MANUAL");
                if (plan.isPresent()) {
                    created.add(plan.get());
                } else {
                    skippedTables.add(tName + " (v" + verNo + " 线上已一致)");
                }
            } catch (Exception ex) {
                errors.add(tName + ": " + (ex.getMessage() != null ? ex.getMessage() : "生成物化单失败"));
            }
        }
        return new BatchCreatePlanResult(
                items.size(), created.size(), skippedTables.size(), errors.size(),
                created, skippedTables, errors
        );
    }

    public List<PublishPlanView> exportPlansBatch(RequestContext ctx, List<Long> planIds) {
        if (planIds == null || planIds.isEmpty()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "请至少选择一张物化单");
        }
        List<PublishPlanView> out = new ArrayList<>();
        for (Long id : planIds) {
            PublishPlanView p = getPublishPlan(ctx.tenantId(), id);
            if ("READY".equals(p.status())) {
                out.add(exportPlan(ctx, id));
            } else if ("EXPORTED".equals(p.status()) || "VERIFY_FAILED".equals(p.status())) {
                out.add(p);
            }
        }
        return out;
    }

    public BatchPlanActionResult verifyPlansBatch(RequestContext ctx, List<Long> planIds) {
        if (planIds == null || planIds.isEmpty()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "请至少选择一张物化单");
        }
        List<BatchActionItemResult> results = new ArrayList<>();
        int ok = 0, skip = 0, fail = 0;
        for (Long id : planIds) {
            try {
                PublishPlanView p = getPublishPlan(ctx.tenantId(), id);
                if (!"EXPORTED".equals(p.status()) && !"VERIFY_FAILED".equals(p.status())) {
                    skip++;
                    results.add(new BatchActionItemResult(id, p.tableName(), "SKIPPED", "当前状态 [" + p.status() + "] 无需人工核验"));
                    continue;
                }
                VerificationOutcome outcome = verifyManualExecution(ctx, id);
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
        int updated = jdbcTemplate.update("""
                UPDATE pub_publish_plan SET status = 'EXPORTED', updated_by = ?
                WHERE tenant_id = ? AND id = ? AND status IN ('READY', 'EXPORTED')
                """, ctx.actorId(), ctx.tenantId(), planId);
        if (updated == 0) {
            throw new DomainException(HttpStatus.CONFLICT, "Publish plan is not in READY/EXPORTED state");
        }
        return getPublishPlan(ctx.tenantId(), planId);
    }

    @Transactional
    public VerificationOutcome verifyManualExecution(RequestContext ctx, long planId) {
        Map<String, Object> row = jdbcTemplate.queryForMap("""
                SELECT id, workspace_id, model_table_id, model_version_no, environment_id, env_mapping_version,
                       base_deployment_revision, physical_instance_id, datasource_id, canonical_target_key,
                       target_schema_hash, status
                FROM pub_publish_plan WHERE tenant_id = ? AND id = ? FOR UPDATE
                """, ctx.tenantId(), planId);

        PublishPlanSnapshot snap = new PublishPlanSnapshot(
                planId,
                ((Number) row.get("model_version_no")).intValue(),
                (String) row.get("target_schema_hash"),
                ((Number) row.get("env_mapping_version")).intValue(),
                ((Number) row.get("base_deployment_revision")).intValue(),
                PublishStatus.valueOf((String) row.get("status"))
        );

        long workspaceId = ((Number) row.get("workspace_id")).longValue();
        long modelTableId = ((Number) row.get("model_table_id")).longValue();
        long environmentId = ((Number) row.get("environment_id")).longValue();
        long datasourceId = ((Number) row.get("datasource_id")).longValue();
        String targetKey = (String) row.get("canonical_target_key");

        ModelVersionSnapshot ver = modelingService.getVersion(ctx.tenantId(), modelTableId, snap.modelVersionNo());
        DbMappingView currentMapping = envService.listDbMappings(ctx.tenantId(), workspaceId).stream()
                .filter(m -> m.environmentId() == environmentId && m.logicalDbName().equals(ver.logicalDbName()))
                .findFirst().orElse(null);
        int currentMappingVer = currentMapping == null ? -1 : currentMapping.mappingVersion();
        String physicalDb = currentMapping != null ? currentMapping.physicalSchema() : extractDbFromTargetKey(targetKey);

        DatasourceWithSecret ds = envService.loadDatasourceSecret(ctx.tenantId(), datasourceId);
        IntrospectResult live = introspector.introspectTable(
                ds.host(), ds.port(), ds.username(), ds.password(),
                physicalDb, ver.tableName(), ds.caseSensitivityMode());
        saveLiveSnapshot(ctx.tenantId(), ds.physicalInstanceId(), ds.id(), targetKey, live);

        EnvDeploymentState currentDeploy = deploymentPointerService.load(ctx.tenantId(), modelTableId, environmentId);
        VerificationOutcome outcome = stateMachine.verifyManualExecution(
                snap, live.state(), live.schemaHash(), currentMappingVer, currentDeploy);

        PublishStatus finalStatus = outcome.newStatus();
        boolean advanced = false;
        String finalReason = outcome.reason();
        if (outcome.deploymentPointerAdvanced()) {
            advanced = deploymentPointerService.tryAdvancePointer(
                    ctx.tenantId(), modelTableId, environmentId, snap.baseDeploymentRevision(),
                    currentMappingVer, snap.modelVersionNo(), snap.targetSchemaHash(), planId);
            if (!advanced) {
                finalStatus = PublishStatus.VERIFIED_STALE;
                finalReason = "Concurrent deployment won the optimistic concurrency race; pointer not overwritten";
            }
        }

        jdbcTemplate.update("UPDATE pub_publish_plan SET status = ?, updated_by = ? WHERE tenant_id = ? AND id = ?",
                finalStatus.name(), ctx.actorId(), ctx.tenantId(), planId);

        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "VERIFY_PUBLISH_PLAN",
                "PUBLISH_PLAN", String.valueOf(planId), snap.status().name(), finalStatus.name(), finalReason);
        return new VerificationOutcome(finalStatus, advanced,
                deploymentPointerService.load(ctx.tenantId(), modelTableId, environmentId), finalReason);
    }

    public List<PublishPlanView> listPublishPlans(long tenantId, long workspaceId) {
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT id FROM pub_publish_plan WHERE tenant_id = ? AND workspace_id = ? ORDER BY id DESC",
                Long.class, tenantId, workspaceId);
        return ids.stream().map(id -> getPublishPlan(tenantId, id)).toList();
    }

    public PublishPlanView getPublishPlan(long tenantId, long planId) {
        List<PublishPlanView> list = jdbcTemplate.query("""
                SELECT p.id, p.model_table_id, t.table_name, p.model_version_no, p.environment_id,
                       e.env_code, p.canonical_target_key, p.max_data_risk, p.max_runtime_impact,
                       p.exec_mode, p.status, p.created_at
                FROM pub_publish_plan p
                JOIN mdl_table t ON t.id = p.model_table_id
                JOIN env_environment e ON e.id = p.environment_id
                WHERE p.tenant_id = ? AND p.id = ?
                """, (rs, r) -> {
            Timestamp ts = rs.getTimestamp("created_at");
            return new PublishPlanView(
                    rs.getLong("id"), rs.getLong("model_table_id"), rs.getString("table_name"),
                    rs.getInt("model_version_no"), rs.getLong("environment_id"), rs.getString("env_code"),
                    rs.getString("canonical_target_key"), rs.getString("max_data_risk"),
                    rs.getString("max_runtime_impact"), rs.getString("exec_mode"), rs.getString("status"),
                    ts == null ? null : ts.toLocalDateTime(),
                    loadStatements(tenantId, planId)
            );
        }, tenantId, planId);
        if (list.isEmpty()) throw new DomainException(HttpStatus.NOT_FOUND, "Publish plan not found: " + planId);
        return list.get(0);
    }

    @Transactional
    public ComplianceReportView runComplianceAudit(RequestContext ctx, long workspaceId, long modelTableId, long environmentId) {
        List<ModelVersionSnapshot> versions = modelingService.listVersions(ctx.tenantId(), modelTableId);
        if (versions.isEmpty()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "请先发布至少一个模型版本再执行落标稽核");
        }
        ModelVersionSnapshot latest = versions.get(0);
        LayerView layer = modelingService.getLayer(ctx.tenantId(), latest.layerId());

        // 1. Naming check (layer prefix)
        boolean namingOk = latest.tableName().toLowerCase(Locale.ROOT).startsWith(layer.code().toLowerCase(Locale.ROOT) + "_");

        // 2. Field standard binding & version drift check
        int totalCols = latest.columns().size();
        int boundCols = 0;
        int versionDriftCount = 0;
        List<String> unboundColumns = new ArrayList<>();
        List<String> findings = new ArrayList<>();
        if (!namingOk) {
            findings.add("表名未以分层前缀 " + layer.code().toLowerCase(Locale.ROOT) + "_ 开头（-15 分）");
        }
        for (ModelColumnInput col : latest.columns()) {
            if (col.dataElementId() != null && col.dataElementVersion() != null) {
                boundCols++;
                Integer deLatest = jdbcTemplate.queryForObject(
                        "SELECT latest_version FROM std_data_element WHERE tenant_id = ? AND id = ?",
                        Integer.class, ctx.tenantId(), col.dataElementId());
                if (deLatest != null && deLatest > col.dataElementVersion()) {
                    versionDriftCount++;
                    findings.add("字段 " + col.colName() + " 数据元版本漂移（绑定 v" + col.dataElementVersion() + " < 最新 v" + deLatest + "，-5 分）");
                }
            } else {
                unboundColumns.add(col.colName());
            }
        }
        if (!unboundColumns.isEmpty()) {
            findings.add("未绑定数据元字段（" + unboundColumns.size() + "/" + totalCols + "）：" + String.join("、", unboundColumns));
        }

        // 3. Live MySQL schema drift check against THIS environment's deployed version (not always latest design!)
        EnvDeploymentState envDeploy = deploymentPointerService.load(ctx.tenantId(), modelTableId, environmentId);
        String schemaDriftStatus;
        List<String> driftDiffs = new ArrayList<>();
        Integer deployedVersionNo = envDeploy == null ? null : envDeploy.deployedVersionNo();

        if (envDeploy == null) {
            schemaDriftStatus = "NOT_DEPLOYED";
            findings.add("当前环境尚未部署该模型表（最新设计版本 v" + latest.versionNo() + "）");
        } else {
            if (envDeploy.deployedVersionNo() < latest.versionNo()) {
                findings.add("当前环境已部署 v" + envDeploy.deployedVersionNo() + "，存在待发布新设计版本 v" + latest.versionNo());
            }
            Optional<DbMappingView> mappingOpt = envService.listDbMappings(ctx.tenantId(), workspaceId).stream()
                    .filter(m -> m.environmentId() == environmentId && m.logicalDbName().equals(latest.logicalDbName()))
                    .findFirst();
            if (mappingOpt.isPresent()) {
                DbMappingView mapping = mappingOpt.get();
                DatasourceWithSecret ds = envService.loadDatasourceSecret(ctx.tenantId(), mapping.datasourceId());
                IntrospectResult live = introspector.introspectTable(
                        ds.host(), ds.port(), ds.username(), ds.password(),
                        mapping.physicalSchema(), latest.tableName(), ds.caseSensitivityMode());
                if (live.state() == IntrospectState.TARGET_NOT_EXISTS) {
                    schemaDriftStatus = "TARGET_DROPPED";
                    findings.add("目标环境已部署表被删除或不存在（-20 分）");
                } else if (live.state() == IntrospectState.EXISTS) {
                    if (Objects.equals(live.schemaHash(), envDeploy.deployedSchemaHash())) {
                        schemaDriftStatus = "NONE";
                    } else {
                        schemaDriftStatus = "DRIFTED";
                        findings.add("线上物理表结构与已部署版本 v" + envDeploy.deployedVersionNo() + " 不一致（-20 分）");
                        ModelVersionSnapshot deployedSnap = modelingService.getVersion(ctx.tenantId(), modelTableId, envDeploy.deployedVersionNo());
                        CanonicalTableSchema deployedCanonical = modelingService.toCanonicalSchema(
                                deployedSnap.tableName(), deployedSnap.dbComment(), deployedSnap.columns());
                        driftDiffs.addAll(summarizeSchemaDrift(deployedCanonical, live.schema()));
                    }
                } else {
                    schemaDriftStatus = "UNKNOWN";
                    findings.add("采集失败：" + live.errorMessage());
                }
            } else {
                schemaDriftStatus = "UNKNOWN";
                findings.add("当前环境未配置逻辑库映射，无法采集线上表结构");
            }
        }

        double boundBase = totalCols == 0 ? 0.0 : (boundCols * 100.0 / totalCols);
        double namingPenalty = namingOk ? 0.0 : 15.0;
        double versionDriftPenalty = versionDriftCount * 5.0;
        double schemaDriftPenalty = ("DRIFTED".equals(schemaDriftStatus) || "TARGET_DROPPED".equals(schemaDriftStatus)) ? 20.0 : 0.0;
        double finalVal = Math.max(0.0, boundBase - namingPenalty - versionDriftPenalty - schemaDriftPenalty);
        BigDecimal score = BigDecimal.valueOf(finalVal).setScale(2, RoundingMode.HALF_UP);

        String detailJson;
        try {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("totalColumns", totalCols);
            detail.put("boundColumns", boundCols);
            detail.put("unboundColumns", unboundColumns);
            detail.put("deployedVersionNo", deployedVersionNo);
            detail.put("latestVersionNo", latest.versionNo());
            detail.put("scoreBreakdown", Map.of(
                    "boundBaseScore", BigDecimal.valueOf(boundBase).setScale(2, RoundingMode.HALF_UP),
                    "namingPenalty", namingPenalty,
                    "versionDriftPenalty", versionDriftPenalty,
                    "schemaDriftPenalty", schemaDriftPenalty
            ));
            detail.put("driftDiffs", driftDiffs);
            detail.put("findings", findings);
            detailJson = objectMapper.writeValueAsString(detail);
        } catch (Exception e) {
            detailJson = "{}";
        }

        KeyHolder kh = new GeneratedKeyHolder();
        String finalDrift = schemaDriftStatus;
        String finalDetail = detailJson;
        int finalDriftCnt = versionDriftCount;
        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO aud_compliance_report
                      (tenant_id, workspace_id, model_table_id, environment_id, compliance_score,
                       naming_ok, version_drift_count, schema_drift_status, detail_json)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, ctx.tenantId());
            ps.setLong(2, workspaceId);
            ps.setLong(3, modelTableId);
            ps.setLong(4, environmentId);
            ps.setBigDecimal(5, score);
            ps.setBoolean(6, namingOk);
            ps.setInt(7, finalDriftCnt);
            ps.setString(8, finalDrift);
            ps.setString(9, finalDetail);
            return ps;
        }, kh);

        return listComplianceReports(ctx.tenantId(), workspaceId).stream()
                .filter(r -> r.id() == kh.getKey().longValue()).findFirst().orElseThrow();
    }

    public List<ComplianceReportView> listComplianceReports(long tenantId, long workspaceId) {
        return jdbcTemplate.query("""
                SELECT r.id, r.model_table_id, t.table_name, r.environment_id, e.env_code,
                       r.compliance_score, r.naming_ok, r.version_drift_count, r.schema_drift_status,
                       r.detail_json, r.audited_at
                FROM aud_compliance_report r
                JOIN mdl_table t ON t.id = r.model_table_id
                JOIN env_environment e ON e.id = r.environment_id
                WHERE r.tenant_id = ? AND r.workspace_id = ?
                ORDER BY r.id DESC LIMIT 50
                """, (rs, idx) -> {
            Timestamp ts = rs.getTimestamp("audited_at");
            return new ComplianceReportView(
                    rs.getLong("id"), rs.getLong("model_table_id"), rs.getString("table_name"),
                    rs.getLong("environment_id"), rs.getString("env_code"),
                    rs.getBigDecimal("compliance_score"), rs.getBoolean("naming_ok"),
                    rs.getInt("version_drift_count"), rs.getString("schema_drift_status"),
                    rs.getString("detail_json"), ts == null ? null : ts.toLocalDateTime()
            );
        }, tenantId, workspaceId);
    }

    public List<EnvDeploymentView> listDeployments(long tenantId, long workspaceId) {
        return jdbcTemplate.query("""
                SELECT d.model_table_id, d.environment_id, e.env_code, d.deployed_version_no,
                       d.deployment_revision, d.last_publish_plan_id, d.deployed_at
                FROM pub_env_deployment d
                JOIN env_environment e ON e.id = d.environment_id
                JOIN mdl_table t ON t.id = d.model_table_id
                WHERE d.tenant_id = ? AND t.workspace_id = ?
                ORDER BY d.model_table_id ASC, e.sort_order ASC, e.id ASC
                """, (rs, idx) -> {
            Timestamp ts = rs.getTimestamp("deployed_at");
            return new EnvDeploymentView(
                    rs.getLong("model_table_id"),
                    rs.getLong("environment_id"),
                    rs.getString("env_code"),
                    rs.getInt("deployed_version_no"),
                    rs.getInt("deployment_revision"),
                    rs.getObject("last_publish_plan_id", Long.class),
                    ts == null ? null : ts.toLocalDateTime()
            );
        }, tenantId, workspaceId);
    }

    public BatchAuditResult runBatchComplianceAudit(RequestContext ctx, long workspaceId, long environmentId, Long subjectAreaId) {
        var tables = modelingService.listModelTables(ctx.tenantId(), workspaceId).stream()
                .filter(t -> t.latestPublishedVersion() > 0)
                .toList();

        if (subjectAreaId != null) {
            var allAreas = modelingService.listSubjectAreas(ctx.tenantId(), workspaceId);
            Set<Long> allowed = new HashSet<>();
            allowed.add(subjectAreaId);
            boolean added = true;
            while (added) {
                added = false;
                for (var sa : allAreas) {
                    if (sa.parentId() != null && allowed.contains(sa.parentId()) && allowed.add(sa.id())) {
                        added = true;
                    }
                }
            }
            tables = tables.stream()
                    .filter(t -> t.subjectAreaId() != null && allowed.contains(t.subjectAreaId()))
                    .toList();
        }

        List<ComplianceReportView> reports = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        for (var t : tables) {
            try {
                reports.add(runComplianceAudit(ctx, workspaceId, t.id(), environmentId));
            } catch (Exception ex) {
                errors.add(t.tableName() + ": " + (ex.getMessage() != null ? ex.getMessage() : "稽核失败"));
            }
        }
        return new BatchAuditResult(tables.size(), reports.size(), errors.size(), reports, errors);
    }

    private void enforceSingleOwner(RequestContext ctx, long physicalInstanceId, String targetKey, long modelTableId, long environmentId) {
        List<Long> owner = jdbcTemplate.queryForList("""
                SELECT model_table_id FROM mdl_table_target_lock
                WHERE tenant_id = ? AND physical_instance_id = ? AND canonical_target_key = ?
                """, Long.class, ctx.tenantId(), physicalInstanceId, targetKey);
        if (owner.isEmpty()) {
            jdbcTemplate.update("""
                    INSERT INTO mdl_table_target_lock
                      (tenant_id, physical_instance_id, canonical_target_key, model_table_id, environment_id, created_by)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, ctx.tenantId(), physicalInstanceId, targetKey, modelTableId, environmentId, ctx.actorId());
        } else if (owner.get(0) != modelTableId) {
            throw new DomainException(HttpStatus.CONFLICT,
                    "物理目标 [" + targetKey + "] 已被模型表 #" + owner.get(0) + " 独占纳管，禁止重复纳管");
        }
    }

    private long saveLiveSnapshot(long tenantId, long physicalInstanceId, long datasourceId, String targetKey, IntrospectResult res) {
        String schemaJson = null;
        if (res.schema() != null) {
            try {
                schemaJson = objectMapper.writeValueAsString(res.schema());
            } catch (Exception ignored) {}
        }
        String finalJson = schemaJson;
        KeyHolder kh = new GeneratedKeyHolder();
        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO pub_live_snapshot
                      (tenant_id, physical_instance_id, datasource_id, canonical_target_key,
                       introspect_state, schema_hash, canonical_schema_json, error_msg)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, tenantId);
            ps.setLong(2, physicalInstanceId);
            ps.setLong(3, datasourceId);
            ps.setString(4, targetKey);
            ps.setString(5, res.state().name());
            ps.setString(6, res.schemaHash());
            ps.setString(7, finalJson);
            ps.setString(8, res.errorMessage());
            return ps;
        }, kh);
        return kh.getKey().longValue();
    }

    private List<PublishStatementView> loadStatements(long tenantId, long planId) {
        return jdbcTemplate.query("""
                SELECT seq_no, ddl_sql, data_risk, runtime_impact, status
                FROM pub_publish_statement WHERE tenant_id = ? AND publish_plan_id = ? ORDER BY seq_no ASC
                """, (rs, r) -> new PublishStatementView(
                rs.getInt("seq_no"), rs.getString("ddl_sql"), rs.getString("data_risk"),
                rs.getString("runtime_impact"), rs.getString("status")
        ), tenantId, planId);
    }

    private List<String> summarizeSchemaDrift(CanonicalTableSchema expected, CanonicalTableSchema live) {
        List<String> diffs = new ArrayList<>();
        if (expected == null || live == null) return diffs;
        var expMap = expected.columns().stream().collect(Collectors.toMap(CanonicalTableSchema.CanonicalColumn::normalizedName, c -> c));
        var liveMap = live.columns().stream().collect(Collectors.toMap(CanonicalTableSchema.CanonicalColumn::normalizedName, c -> c));
        for (var lc : live.columns()) {
            var ec = expMap.get(lc.normalizedName());
            if (ec == null) {
                diffs.add("线上新增列：" + lc.normalizedName() + " (" + lc.canonicalType() + ")");
            } else if (!ec.canonicalType().equals(lc.canonicalType()) || ec.nullable() != lc.nullable()) {
                diffs.add("列结构变化：" + lc.normalizedName() + " 模型(" + ec.canonicalType() + "," + (ec.nullable() ? "NULL" : "NOT NULL")
                        + ") vs 线上(" + lc.canonicalType() + "," + (lc.nullable() ? "NULL" : "NOT NULL") + ")");
            }
        }
        for (var ec : expected.columns()) {
            if (!liveMap.containsKey(ec.normalizedName())) {
                diffs.add("线上缺失列：" + ec.normalizedName() + " (" + ec.canonicalType() + ")");
            }
        }
        return diffs;
    }

    private String extractDbFromTargetKey(String targetKey) {
        String stripped = targetKey.replace("mysql://", "");
        int idx = stripped.indexOf('/');
        return idx > 0 ? stripped.substring(0, idx) : stripped;
    }
}
