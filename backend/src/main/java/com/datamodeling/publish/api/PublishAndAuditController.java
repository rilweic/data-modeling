package com.datamodeling.publish.api;

import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.iam.service.EnvironmentService;
import com.datamodeling.iam.service.EnvironmentService.EnvironmentView;
import com.datamodeling.publish.domain.PublishStateMachine.VerificationOutcome;
import com.datamodeling.publish.service.AutoExecuteService;
import com.datamodeling.publish.service.AutoExecuteService.TargetLockView;
import com.datamodeling.publish.service.PublishAndAuditService;
import com.datamodeling.publish.service.PublishAndAuditService.BatchActionItemResult;
import com.datamodeling.publish.service.PublishAndAuditService.BatchAuditResult;
import com.datamodeling.publish.service.PublishAndAuditService.BatchCreatePlanResult;
import com.datamodeling.publish.service.PublishAndAuditService.BatchCreationOutput;
import com.datamodeling.publish.service.PublishAndAuditService.BatchPlanActionResult;
import com.datamodeling.publish.service.PublishAndAuditService.BatchPlanItemInput;
import com.datamodeling.publish.service.PublishAndAuditService.CommitBatchResult;
import com.datamodeling.publish.service.PublishAndAuditService.ComplianceReportView;
import com.datamodeling.publish.service.PublishAndAuditService.EnvDeploymentView;
import com.datamodeling.publish.service.PublishAndAuditService.MaterializePreviewResult;
import com.datamodeling.publish.service.PublishAndAuditService.PublishBatchView;
import com.datamodeling.publish.service.PublishAndAuditService.PublishPlanView;
import com.datamodeling.publish.service.ReconciliationService;
import com.datamodeling.publish.service.ReconciliationService.ReconcileSummary;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1")
public class PublishAndAuditController {

    private final PublishAndAuditService service;
    private final AutoExecuteService autoExecuteService;
    private final ReconciliationService reconciliationService;

    public PublishAndAuditController(
            PublishAndAuditService service,
            AutoExecuteService autoExecuteService,
            ReconciliationService reconciliationService
    ) {
        this.service = service;
        this.autoExecuteService = autoExecuteService;
        this.reconciliationService = reconciliationService;
    }

    public record CreatePlanReq(@NotNull Long modelTableId, @NotNull Integer modelVersionNo, @NotNull Long environmentId) {}
    public record BatchCreatePlansReq(@NotNull Long environmentId, @NotNull List<BatchPlanItemInput> items, boolean skipIfNoDiff) {}
    public record PreviewMaterializeReq(@NotNull Long environmentId, @NotNull List<BatchPlanItemInput> items) {}
    public record CommitBatchReq(@NotNull Long environmentId, @NotNull List<BatchPlanItemInput> items,
                                 @NotBlank String action, String remark, boolean confirmHighRisk) {}
    public record BatchPlanIdsReq(@NotNull List<Long> planIds) {}
    public record RunAuditReq(@NotNull Long modelTableId, @NotNull Long environmentId) {}
    public record BatchAuditReq(@NotNull Long environmentId, Long subjectAreaId) {}
    public record ExecuteReq(boolean confirmHighRisk) {}
    public record ClearQuarantineReq(String reason) {}

    @PostMapping("/publish/preview")
    public MaterializePreviewResult previewMaterialize(HttpServletRequest req,
                                                       @RequestParam(defaultValue = "1") long workspaceId,
                                                       @Valid @RequestBody PreviewMaterializeReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        return service.previewMaterialize(ctx, workspaceId, body.environmentId(), body.items());
    }

    @GetMapping("/publish/batches")
    public List<PublishBatchView> listBatches(HttpServletRequest req, @RequestParam(defaultValue = "1") long workspaceId) {
        return service.listBatches(RequestContext.from(req).tenantId(), workspaceId);
    }

    @PostMapping("/publish/batches/commit")
    public CommitBatchResult commitBatch(HttpServletRequest req,
                                         @RequestParam(defaultValue = "1") long workspaceId,
                                         @Valid @RequestBody CommitBatchReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);

        EnvironmentView env = service.getEnvironment(ctx.tenantId(), body.environmentId());
        String action = body.action().trim().toUpperCase();
        if (!"DIRECT_EXEC".equals(action) && !"EXPORT_SQL".equals(action)) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "不支持的物化动作: " + body.action());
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

        BatchCreationOutput created = service.createBatchAndPlans(
                ctx, workspaceId, body.environmentId(), body.items(),
                isDirect ? "DIRECT_EXEC" : "EXPORT_MANUAL", body.remark(), !isDirect);

        List<BatchActionItemResult> execItems = new java.util.ArrayList<>();
        if (isDirect && !created.createdPlans().isEmpty()) {
            boolean isControlled = !EnvironmentService.MODE_DIRECT.equalsIgnoreCase(env.controlMode());
            for (PublishPlanView p : created.createdPlans()) {
                boolean highRisk = "BREAKING".equalsIgnoreCase(p.maxDataRisk())
                        || "HIGH_LOCK_OR_REBUILD".equalsIgnoreCase(p.maxRuntimeImpact());
                if (isControlled && highRisk) {
                    try {
                        autoExecuteService.cancelPlan(ctx, p.id());
                    } catch (Exception ignored) {
                    }
                    execItems.add(new BatchActionItemResult(p.id(), p.tableName(), "SKIPPED",
                            "受控环境禁止直连高危变更，已跳过，请使用「打包导出 SQL」交外部执行"));
                    continue;
                }
                try {
                    PublishPlanView after = autoExecuteService.executePlan(ctx, p.id(), body.confirmHighRisk());
                    if ("SUCCEEDED".equals(after.status())) {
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

        PublishBatchView batchView = created.batchId() == null ? null : service.getBatch(ctx.tenantId(), created.batchId());
        return new CommitBatchResult(
                batchView,
                body.items().size(),
                created.createdPlans().size(),
                created.skippedTables().size(),
                created.errors().size(),
                created.skippedTables(),
                created.errors(),
                execItems
        );
    }

    @PostMapping("/publish/batches/{batchId}/verify")
    public BatchPlanActionResult verifyBatch(HttpServletRequest req, @PathVariable long batchId) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        List<Long> planIds = service.listPlanIdsInBatch(ctx.tenantId(), batchId);
        return service.verifyPlansBatch(ctx, planIds);
    }

    @PostMapping("/publish/batches/{batchId}/cancel")
    public BatchPlanActionResult cancelBatch(HttpServletRequest req, @PathVariable long batchId) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        List<Long> planIds = service.listPlanIdsInBatch(ctx.tenantId(), batchId);
        List<BatchActionItemResult> items = new java.util.ArrayList<>();
        int ok = 0, skip = 0, fail = 0;
        for (Long id : planIds) {
            try {
                PublishPlanView p = service.getPublishPlan(ctx.tenantId(), id);
                if (!"READY".equals(p.status()) && !"EXPORTED".equals(p.status()) && !"VERIFY_FAILED".equals(p.status())) {
                    skip++;
                    items.add(new BatchActionItemResult(id, p.tableName(), "SKIPPED", "当前状态 [" + p.status() + "] 不可撤销"));
                    continue;
                }
                autoExecuteService.cancelPlan(ctx, id);
                ok++;
                items.add(new BatchActionItemResult(id, p.tableName(), "SUCCEEDED", "已撤销"));
            } catch (Exception ex) {
                fail++;
                items.add(new BatchActionItemResult(id, "#" + id, "FAILED", ex.getMessage() != null ? ex.getMessage() : "撤销异常"));
            }
        }
        return new BatchPlanActionResult(planIds.size(), ok, skip, fail, items);
    }

    @GetMapping("/publish/deployments")
    public List<EnvDeploymentView> listDeployments(HttpServletRequest req, @RequestParam(defaultValue = "1") long workspaceId) {
        return service.listDeployments(RequestContext.from(req).tenantId(), workspaceId);
    }

    @GetMapping("/publish/plans")
    public List<PublishPlanView> listPlans(HttpServletRequest req, @RequestParam(defaultValue = "1") long workspaceId) {
        return service.listPublishPlans(RequestContext.from(req).tenantId(), workspaceId);
    }

    @PostMapping("/publish/plans")
    public PublishPlanView createPlan(HttpServletRequest req,
                                      @RequestParam(defaultValue = "1") long workspaceId,
                                      @Valid @RequestBody CreatePlanReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        return service.createPublishPlan(ctx, workspaceId,
                body.modelTableId(), body.modelVersionNo(), body.environmentId());
    }

    @PostMapping("/publish/plans/batch")
    public BatchCreatePlanResult createPlansBatch(HttpServletRequest req,
                                                  @RequestParam(defaultValue = "1") long workspaceId,
                                                  @Valid @RequestBody BatchCreatePlansReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        return service.createPublishPlansBatch(ctx, workspaceId, body.environmentId(), body.items(), body.skipIfNoDiff());
    }

    @PostMapping("/publish/plans/batch-export")
    public List<PublishPlanView> exportPlansBatch(HttpServletRequest req, @Valid @RequestBody BatchPlanIdsReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        return service.exportPlansBatch(ctx, body.planIds());
    }

    @PostMapping("/publish/plans/batch-verify")
    public BatchPlanActionResult verifyPlansBatch(HttpServletRequest req, @Valid @RequestBody BatchPlanIdsReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        return service.verifyPlansBatch(ctx, body.planIds());
    }

    @PostMapping("/publish/plans/batch-execute")
    public BatchPlanActionResult executePlansBatch(HttpServletRequest req, @Valid @RequestBody BatchPlanIdsReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        List<BatchActionItemResult> items = new java.util.ArrayList<>();
        int ok = 0, skip = 0, fail = 0;
        for (Long id : body.planIds()) {
            try {
                PublishPlanView p = service.getPublishPlan(ctx.tenantId(), id);
                if (!"READY".equals(p.status())) {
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
                PublishPlanView after = autoExecuteService.executePlan(ctx, id, false);
                if ("SUCCEEDED".equals(after.status())) {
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
        return new BatchPlanActionResult(body.planIds().size(), ok, skip, fail, items);
    }

    @PostMapping("/publish/plans/batch-cancel")
    public BatchPlanActionResult cancelPlansBatch(HttpServletRequest req, @Valid @RequestBody BatchPlanIdsReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        List<BatchActionItemResult> items = new java.util.ArrayList<>();
        int ok = 0, skip = 0, fail = 0;
        for (Long id : body.planIds()) {
            try {
                PublishPlanView p = service.getPublishPlan(ctx.tenantId(), id);
                if (!"READY".equals(p.status()) && !"VERIFY_FAILED".equals(p.status())) {
                    skip++;
                    items.add(new BatchActionItemResult(id, p.tableName(), "SKIPPED", "当前状态 [" + p.status() + "] 不可撤销"));
                    continue;
                }
                autoExecuteService.cancelPlan(ctx, id);
                ok++;
                items.add(new BatchActionItemResult(id, p.tableName(), "SUCCEEDED", "已撤销"));
            } catch (Exception ex) {
                fail++;
                items.add(new BatchActionItemResult(id, "#" + id, "FAILED", ex.getMessage() != null ? ex.getMessage() : "撤销异常"));
            }
        }
        return new BatchPlanActionResult(body.planIds().size(), ok, skip, fail, items);
    }

    @PostMapping("/publish/plans/{id}/export")
    public PublishPlanView exportPlan(HttpServletRequest req, @PathVariable long id) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        return service.exportPlan(ctx, id);
    }

    @PostMapping("/publish/plans/{id}/verify")
    public VerificationOutcome verifyPlan(HttpServletRequest req, @PathVariable long id) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        return service.verifyManualExecution(ctx, id);
    }

    @PostMapping("/publish/plans/{id}/execute")
    public PublishPlanView executePlan(HttpServletRequest req, @PathVariable long id, @RequestBody(required = false) ExecuteReq body) {
        return autoExecuteService.executePlan(RequestContext.from(req), id, body != null && body.confirmHighRisk());
    }

    @PostMapping("/publish/plans/{id}/cancel")
    public PublishPlanView cancelPlan(HttpServletRequest req, @PathVariable long id) {
        return autoExecuteService.cancelPlan(RequestContext.from(req), id);
    }

    @GetMapping("/publish/locks")
    public List<TargetLockView> listTargetLocks(HttpServletRequest req) {
        return autoExecuteService.listTargetLocks(RequestContext.from(req).tenantId());
    }

    @PostMapping("/publish/locks/{id}/clear-quarantine")
    public void clearQuarantine(HttpServletRequest req, @PathVariable long id, @RequestBody(required = false) ClearQuarantineReq body) {
        autoExecuteService.clearQuarantine(RequestContext.from(req), id, body == null ? null : body.reason());
    }

    @GetMapping("/audit/reports")
    public List<ComplianceReportView> listReports(HttpServletRequest req, @RequestParam(defaultValue = "1") long workspaceId) {
        return service.listComplianceReports(RequestContext.from(req).tenantId(), workspaceId);
    }

    @PostMapping("/audit/reports/run")
    public ComplianceReportView runAudit(HttpServletRequest req,
                                         @RequestParam(defaultValue = "1") long workspaceId,
                                         @Valid @RequestBody RunAuditReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER, RoleGuard.STANDARD_ADMIN);
        return service.runComplianceAudit(ctx, workspaceId, body.modelTableId(), body.environmentId());
    }

    @PostMapping("/audit/reports/run-batch")
    public BatchAuditResult runBatchAudit(HttpServletRequest req,
                                          @RequestParam(defaultValue = "1") long workspaceId,
                                          @Valid @RequestBody BatchAuditReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER, RoleGuard.STANDARD_ADMIN);
        return service.runBatchComplianceAudit(ctx, workspaceId, body.environmentId(), body.subjectAreaId());
    }

    @PostMapping("/audit/reconcile/from-live")
    public ReconcileSummary reconcileFromLive(HttpServletRequest req,
                                              @RequestParam(defaultValue = "1") long workspaceId,
                                              @Valid @RequestBody RunAuditReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        return reconciliationService.reconcileFromLive(ctx, workspaceId, body.modelTableId(), body.environmentId());
    }
}
