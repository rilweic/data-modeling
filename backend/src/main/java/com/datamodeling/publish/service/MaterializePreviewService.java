package com.datamodeling.publish.service;

import com.datamodeling.common.RequestContext;
import com.datamodeling.engine.mysql.Mysql8Dialect;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector.IntrospectResult;
import com.datamodeling.engine.spi.CanonicalTableSchema;
import com.datamodeling.engine.spi.EngineDialect.DiffPlan;
import com.datamodeling.engine.spi.EngineDialect.IntrospectState;
import com.datamodeling.iam.service.EnvironmentService;
import com.datamodeling.iam.service.EnvironmentService.DatasourceWithSecret;
import com.datamodeling.iam.service.EnvironmentService.DbMappingView;
import com.datamodeling.iam.service.EnvironmentService.EnvironmentView;
import com.datamodeling.modeling.service.ModelingService;
import com.datamodeling.modeling.service.ModelingService.ModelVersionSnapshot;
import com.datamodeling.publish.service.PublishAndAuditService.BatchPlanItemInput;
import com.datamodeling.publish.service.PublishAndAuditService.EnvDeploymentView;
import com.datamodeling.publish.service.PublishAndAuditService.MaterializePreviewItem;
import com.datamodeling.publish.service.PublishAndAuditService.MaterializePreviewResult;
import com.datamodeling.publish.service.PublishAndAuditService.PublishStatementView;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Pure read-only dry-run materialization preview service.
 * Introspects live MySQL schema and calculates DDL diff/risk without persisting any publish plans or snapshots.
 */
@Service
public class MaterializePreviewService {

    private final ModelingService modelingService;
    private final EnvironmentService envService;
    private final Mysql8Dialect mysql8Dialect;
    private final Mysql8JdbcIntrospector introspector;
    private final PublishQueryService publishQueryService;

    public MaterializePreviewService(
            ModelingService modelingService,
            EnvironmentService envService,
            Mysql8Dialect mysql8Dialect,
            Mysql8JdbcIntrospector introspector,
            PublishQueryService publishQueryService
    ) {
        this.modelingService = modelingService;
        this.envService = envService;
        this.mysql8Dialect = mysql8Dialect;
        this.introspector = introspector;
        this.publishQueryService = publishQueryService;
    }

    public MaterializePreviewResult previewMaterialize(
            RequestContext ctx, long workspaceId, long environmentId, List<BatchPlanItemInput> items
    ) {
        EnvironmentView env = envService.getEnvironment(ctx.tenantId(), workspaceId, environmentId);
        if (items == null || items.isEmpty()) {
            return new MaterializePreviewResult(
                    env.id(), env.envCode(), env.envName(), env.controlMode(),
                    0, 0, 0, 0, 0, 0, List.of());
        }
        var tableMap = modelingService.listModelTables(ctx.tenantId(), workspaceId).stream()
                .collect(Collectors.toMap(ModelingService.ModelTableSummary::id, t -> t));
        boolean approvalRequired = isApprovalRequiredByPolicy(ctx.tenantId(), workspaceId, env.envCode(), env.controlMode());
        var mappings = envService.listDbMappings(ctx.tenantId(), workspaceId);
        var deployMap = publishQueryService.listDeployments(ctx.tenantId(), workspaceId).stream()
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

                PublishAndAuditService.ensureNoUnmanagedIndexes(live);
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

    private boolean isApprovalRequiredByPolicy(long tenantId, long workspaceId, String envCode, String controlMode) {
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
}
