package com.datamodeling.publish.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.QueryBounds;
import com.datamodeling.common.RequestContext;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector.IntrospectResult;
import com.datamodeling.engine.spi.CanonicalTableSchema;
import com.datamodeling.engine.spi.EngineDialect.IntrospectState;
import com.datamodeling.iam.service.EnvironmentService;
import com.datamodeling.iam.service.EnvironmentService.DatasourceWithSecret;
import com.datamodeling.publish.mapper.PubPublishPlanMapper;
import com.datamodeling.publish.model.entity.PubPublishPlanEntity;
import com.datamodeling.iam.service.EnvironmentService.EnvironmentView;
import com.datamodeling.modeling.service.ModelingService;
import com.datamodeling.modeling.service.ModelingService.LayerView;
import com.datamodeling.modeling.service.ModelingService.ModelColumnInput;
import com.datamodeling.modeling.service.ModelingService.ModelVersionSnapshot;
import com.datamodeling.publish.domain.PublishStateMachine.EnvDeploymentState;
import com.datamodeling.publish.mapper.AudComplianceReportMapper;
import com.datamodeling.publish.model.entity.AudComplianceReportEntity;
import com.datamodeling.publish.service.PublishAndAuditService.BatchAuditResult;
import com.datamodeling.publish.service.PublishAndAuditService.ComplianceReportView;
import com.datamodeling.standards.service.DataElementService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Dedicated compliance & drift audit service separated from materialization/publish planning.
 * Uses pure single-table AudComplianceReportMapper and resolves cross-module display names via owning Services.
 */
@Service
public class ComplianceAuditService {

    private static final Logger log = LoggerFactory.getLogger(ComplianceAuditService.class);

    private final AudComplianceReportMapper complianceReportMapper;
    private final ModelingService modelingService;
    private final EnvironmentService envService;
    private final DataElementService dataElementService;
    private final Mysql8JdbcIntrospector introspector;
    private final DeploymentPointerService deploymentPointerService;
    private final ObjectMapper objectMapper;
    private final PubPublishPlanMapper planMapper;

    public ComplianceAuditService(
            AudComplianceReportMapper complianceReportMapper,
            ModelingService modelingService,
            EnvironmentService envService,
            DataElementService dataElementService,
            Mysql8JdbcIntrospector introspector,
            DeploymentPointerService deploymentPointerService,
            ObjectMapper objectMapper, PubPublishPlanMapper planMapper
    ) {
        this.complianceReportMapper = complianceReportMapper;
        this.modelingService = modelingService;
        this.envService = envService;
        this.dataElementService = dataElementService;
        this.introspector = introspector;
        this.deploymentPointerService = deploymentPointerService;
        this.objectMapper = objectMapper;
        this.planMapper = planMapper;
    }

    public ComplianceReportView runComplianceAudit(RequestContext ctx, long workspaceId, long modelTableId, long environmentId) {
        List<ModelVersionSnapshot> versions = modelingService.listVersions(ctx.tenantId(), workspaceId, modelTableId);
        if (versions.isEmpty()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "请先发布至少一个模型版本再执行落标稽核");
        }
        ModelVersionSnapshot latest = versions.get(0);
        LayerView layer = modelingService.getLayer(ctx.tenantId(), latest.layerId());

        // 1. Naming check (layer prefix)
        boolean namingOk = latest.tableName().toLowerCase(Locale.ROOT).startsWith(layer.code().toLowerCase(Locale.ROOT) + "_");

        // 2. Field standard binding & version drift check (batch-loaded to avoid N+1)
        int totalCols = latest.columns().size();
        int boundCols = 0;
        int versionDriftCount = 0;
        List<String> unboundColumns = new ArrayList<>();
        List<String> findings = new ArrayList<>();
        if (!namingOk) {
            findings.add("表名未以分层前缀 " + layer.code().toLowerCase(Locale.ROOT) + "_ 开头（-15 分）");
        }
        Set<Long> boundElementIds = new HashSet<>();
        for (ModelColumnInput col : latest.columns()) {
            if (col.dataElementId() != null && col.dataElementVersion() != null) {
                boundElementIds.add(col.dataElementId());
            }
        }
        Map<Long, Integer> latestElementVersions = dataElementService.findLatestVersions(ctx.tenantId(), boundElementIds);
        for (ModelColumnInput col : latest.columns()) {
            if (col.dataElementId() != null && col.dataElementVersion() != null) {
                boundCols++;
                Integer deLatest = latestElementVersions.get(col.dataElementId());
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

        // 3. Live MySQL schema drift check against THIS environment's deployed version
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
            ModelVersionSnapshot deployedSnap = envDeploy.deployedVersionNo() == latest.versionNo()
                    ? latest
                    : modelingService.getVersion(ctx.tenantId(), workspaceId, modelTableId, envDeploy.deployedVersionNo());
            PubPublishPlanEntity plan = planMapper.findDeployedPlan(ctx.tenantId(), workspaceId, modelTableId,
                    environmentId, envDeploy.deploymentRevision());
            if (plan != null) {
                IntrospectResult live = inspectDeployedTarget(ctx.tenantId(), workspaceId, plan);
                if (live.state() == IntrospectState.TARGET_NOT_EXISTS) {
                    schemaDriftStatus = "TARGET_DROPPED";
                    findings.add("目标环境已部署表被删除或不存在（-20 分）");
                } else if (live.state() == IntrospectState.EXISTS) {
                    if (Objects.equals(live.schemaHash(), envDeploy.deployedSchemaHash())) {
                        schemaDriftStatus = "NONE";
                    } else {
                        schemaDriftStatus = "DRIFTED";
                        findings.add("线上物理表结构与已部署版本 v" + envDeploy.deployedVersionNo() + " 不一致（-20 分）");
                        CanonicalTableSchema deployedCanonical = modelingService.toCanonicalSchema(
                                deployedSnap.tableName(), deployedSnap.dbComment(), deployedSnap.columns(), deployedSnap.indexes());
                        driftDiffs.addAll(summarizeSchemaDrift(deployedCanonical, live.schema()));
                    }
                } else {
                    schemaDriftStatus = "UNKNOWN";
                    findings.add("采集失败：" + live.errorMessage());
                }
            } else {
                schemaDriftStatus = "UNKNOWN";
                findings.add("未找到该部署版本的冻结发布目标，无法确认线上表结构");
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
            log.warn("Failed to serialize compliance audit detail JSON for table={} env={}", modelTableId, environmentId, e);
            detailJson = "{}";
        }

        AudComplianceReportEntity report = new AudComplianceReportEntity();
        report.setTenantId(ctx.tenantId());
        report.setWorkspaceId(workspaceId);
        report.setModelTableId(modelTableId);
        report.setEnvironmentId(environmentId);
        report.setComplianceScore(score);
        report.setNamingOk(namingOk);
        report.setVersionDriftCount(versionDriftCount);
        report.setSchemaDriftStatus(schemaDriftStatus);
        report.setDetailJson(detailJson);
        complianceReportMapper.insert(report);

        long reportId = report.getId();
        return listComplianceReports(ctx.tenantId(), workspaceId).stream()
                .filter(r -> r.id() == reportId).findFirst().orElseThrow();
    }

    public List<ComplianceReportView> listComplianceReports(long tenantId, long workspaceId) {
        return listComplianceReports(tenantId, workspaceId, 1, QueryBounds.DEFAULT_PAGE_SIZE);
    }

    public List<ComplianceReportView> listComplianceReports(long tenantId, long workspaceId, Integer page, Integer size) {
        int safePage = QueryBounds.clampPage(page);
        int safeSize = QueryBounds.clampSize(size, QueryBounds.DEFAULT_PAGE_SIZE, QueryBounds.MAX_PAGE_SIZE);
        List<AudComplianceReportEntity> records = complianceReportMapper.selectPage(
                Page.of(safePage, safeSize, false),
                Wrappers.<AudComplianceReportEntity>lambdaQuery()
                        .eq(AudComplianceReportEntity::getTenantId, tenantId)
                        .eq(AudComplianceReportEntity::getWorkspaceId, workspaceId)
                        .orderByDesc(AudComplianceReportEntity::getId))
                .getRecords();
        if (records.isEmpty()) {
            return List.of();
        }
        Map<Long, String> tableNames = modelingService.listTableNamesInWorkspace(tenantId, workspaceId);
        Map<Long, String> envCodes = envService.listEnvironments(tenantId, workspaceId).stream()
                .collect(Collectors.toMap(EnvironmentView::id, EnvironmentView::envCode));

        return records.stream()
                .map(r -> new ComplianceReportView(
                        r.getId(),
                        r.getModelTableId(),
                        tableNames.getOrDefault(r.getModelTableId(), "#" + r.getModelTableId()),
                        r.getEnvironmentId(),
                        envCodes.getOrDefault(r.getEnvironmentId(), "#" + r.getEnvironmentId()),
                        r.getComplianceScore(),
                        Boolean.TRUE.equals(r.getNamingOk()),
                        r.getVersionDriftCount() == null ? 0 : r.getVersionDriftCount(),
                        r.getSchemaDriftStatus(),
                        r.getDetailJson(),
                        r.getAuditedAt()))
                .toList();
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

    private IntrospectResult inspectDeployedTarget(long tenantId, long workspaceId, PubPublishPlanEntity plan) {
        try {
            FrozenMysqlTarget target = FrozenMysqlTarget.parse(plan.getCanonicalTargetKey());
            DatasourceWithSecret ds = envService.loadDatasourceSecret(tenantId, workspaceId, plan.getDatasourceId());
            return target.introspect(introspector, ds, plan.getPhysicalInstanceId());
        } catch (DomainException ex) {
            return new IntrospectResult(IntrospectState.INTROSPECTION_UNKNOWN, null, null, ex.getMessage(), List.of());
        }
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
        var expIdxMap = (expected.secondaryIndexes() == null ? List.<CanonicalTableSchema.CanonicalIndex>of() : expected.secondaryIndexes())
                .stream().collect(Collectors.toMap(CanonicalTableSchema.CanonicalIndex::normalizedName, i -> i));
        var liveIdxMap = (live.secondaryIndexes() == null ? List.<CanonicalTableSchema.CanonicalIndex>of() : live.secondaryIndexes())
                .stream().collect(Collectors.toMap(CanonicalTableSchema.CanonicalIndex::normalizedName, i -> i));
        for (var li : liveIdxMap.values()) {
            var ei = expIdxMap.get(li.normalizedName());
            if (ei == null) {
                diffs.add("线上新增二级索引：" + li.normalizedName());
            } else if (!ei.equals(li)) {
                diffs.add("线上二级索引定义变化：" + li.normalizedName());
            }
        }
        for (var ei : expIdxMap.values()) {
            if (!liveIdxMap.containsKey(ei.normalizedName())) {
                diffs.add("线上缺失二级索引：" + ei.normalizedName());
            }
        }
        return diffs;
    }
}
