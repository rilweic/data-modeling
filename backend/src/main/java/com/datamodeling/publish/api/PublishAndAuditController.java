package com.datamodeling.publish.api;

import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.publish.domain.PublishStateMachine.VerificationOutcome;
import com.datamodeling.publish.service.AutoExecuteService;
import com.datamodeling.publish.service.AutoExecuteService.TargetLockView;
import com.datamodeling.publish.service.ComplianceAuditService;
import com.datamodeling.publish.service.PublishAndAuditService;
import com.datamodeling.publish.service.PublishAndAuditService.BatchAuditResult;
import com.datamodeling.publish.service.PublishAndAuditService.BatchCreatePlanResult;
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
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1")
public class PublishAndAuditController {

    private final PublishAndAuditService service;
    private final AutoExecuteService autoExecuteService;
    private final ComplianceAuditService complianceAuditService;
    private final ReconciliationService reconciliationService;

    public PublishAndAuditController(
            PublishAndAuditService service,
            AutoExecuteService autoExecuteService,
            ComplianceAuditService complianceAuditService,
            ReconciliationService reconciliationService
    ) {
        this.service = service;
        this.autoExecuteService = autoExecuteService;
        this.complianceAuditService = complianceAuditService;
        this.reconciliationService = reconciliationService;
    }

    public record CreatePlanReq(@NotNull Long modelTableId, @NotNull Integer modelVersionNo, @NotNull Long environmentId) {}
    public record CreateRollbackPlanReq(@NotNull Long modelTableId, @NotNull Integer targetModelVersionNo,
                                        @NotNull Long environmentId, String reason) {}
    public record BatchCreatePlansReq(@NotNull Long environmentId, @NotNull List<BatchPlanItemInput> items, boolean skipIfNoDiff) {}
    public record PreviewMaterializeReq(@NotNull Long environmentId, @NotNull List<BatchPlanItemInput> items) {}
    public record CommitBatchReq(@NotNull Long environmentId, @NotNull List<BatchPlanItemInput> items,
                                 @NotBlank String action, String remark, boolean confirmHighRisk) {}
    public record BatchPlanIdsReq(@NotNull List<Long> planIds) {}
    public record RunAuditReq(@NotNull Long modelTableId, @NotNull Long environmentId) {}
    public record BatchAuditReq(@NotNull Long environmentId, Long subjectAreaId) {}
    public record MetadataAdvanceReq(@NotNull Long modelTableId, @NotNull Integer modelVersionNo, @NotNull Long environmentId) {}
    public record ExecuteReq(boolean confirmHighRisk) {}
    public record ClearQuarantineReq(String reason) {}

    @PostMapping("/publish/preview")
    public MaterializePreviewResult previewMaterialize(HttpServletRequest req,
                                                       @RequestParam(required = false) Long workspaceId,
                                                       @Valid @RequestBody PreviewMaterializeReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return service.previewMaterialize(ctx, ctx.workspaceId(), body.environmentId(), body.items());
    }

    @GetMapping("/publish/batches")
    public List<PublishBatchView> listBatches(HttpServletRequest req,
                                              @RequestParam(required = false) Long workspaceId,
                                              @RequestParam(required = false) Integer page,
                                              @RequestParam(required = false) Integer size) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return service.listBatches(ctx.tenantId(), ctx.workspaceId(), page, size);
    }

    @PostMapping("/publish/batches/commit")
    public CommitBatchResult commitBatch(HttpServletRequest req,
                                         @RequestParam(required = false) Long workspaceId,
                                         @Valid @RequestBody CommitBatchReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return autoExecuteService.commitBatch(
                ctx, ctx.workspaceId(), body.environmentId(), body.items(), body.action(), body.remark(), body.confirmHighRisk());
    }

    @PostMapping("/publish/batches/{batchId}/verify")
    public BatchPlanActionResult verifyBatch(HttpServletRequest req, @PathVariable long batchId) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        List<Long> planIds = service.listPlanIdsInBatch(ctx.tenantId(), ctx.workspaceId(), batchId);
        return service.verifyPlansBatch(ctx, planIds);
    }

    @PostMapping("/publish/batches/{batchId}/cancel")
    public BatchPlanActionResult cancelBatch(HttpServletRequest req, @PathVariable long batchId) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        return autoExecuteService.cancelBatch(ctx, batchId);
    }

    @GetMapping("/publish/deployments")
    public List<EnvDeploymentView> listDeployments(HttpServletRequest req, @RequestParam(required = false) Long workspaceId) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return service.listDeployments(ctx.tenantId(), ctx.workspaceId());
    }

    @PostMapping("/publish/deployments/metadata-advance")
    public EnvDeploymentView advanceMetadataOnlyDeployment(HttpServletRequest req,
                                                           @RequestParam(required = false) Long workspaceId,
                                                           @Valid @RequestBody MetadataAdvanceReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return service.advanceMetadataOnlyDeployment(ctx, ctx.workspaceId(), body.modelTableId(), body.modelVersionNo(), body.environmentId());
    }

    @GetMapping("/publish/plans")
    public List<PublishPlanView> listPlans(HttpServletRequest req,
                                           @RequestParam(required = false) Long workspaceId,
                                           @RequestParam(required = false) Integer page,
                                           @RequestParam(required = false) Integer size) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return service.listPublishPlans(ctx.tenantId(), ctx.workspaceId(), page, size);
    }

    @PostMapping("/publish/plans")
    public PublishPlanView createPlan(HttpServletRequest req,
                                      @RequestParam(required = false) Long workspaceId,
                                      @Valid @RequestBody CreatePlanReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return service.createPublishPlan(ctx, ctx.workspaceId(),
                body.modelTableId(), body.modelVersionNo(), body.environmentId());
    }

    @PostMapping("/publish/plans/rollback")
    public PublishPlanView createRollbackPlan(HttpServletRequest req,
                                              @RequestParam(required = false) Long workspaceId,
                                              @Valid @RequestBody CreateRollbackPlanReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return service.createRollbackPlan(ctx, ctx.workspaceId(),
                body.modelTableId(), body.targetModelVersionNo(), body.environmentId(), body.reason());
    }

    @PostMapping("/publish/plans/{id}/continue")
    public PublishPlanView createContinuationPlan(HttpServletRequest req, @PathVariable long id) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        return service.createContinuationPlan(ctx, id);
    }

    @PostMapping("/publish/plans/batch")
    public BatchCreatePlanResult createPlansBatch(HttpServletRequest req,
                                                  @RequestParam(required = false) Long workspaceId,
                                                  @Valid @RequestBody BatchCreatePlansReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return service.createPublishPlansBatch(ctx, ctx.workspaceId(), body.environmentId(), body.items(), body.skipIfNoDiff());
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
        return autoExecuteService.executePlansBatch(ctx, body.planIds());
    }

    @PostMapping("/publish/plans/batch-cancel")
    public BatchPlanActionResult cancelPlansBatch(HttpServletRequest req, @Valid @RequestBody BatchPlanIdsReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        return autoExecuteService.cancelPlansBatch(ctx, body.planIds());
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
    public List<TargetLockView> listTargetLocks(HttpServletRequest req,
                                                @RequestParam(required = false) Long workspaceId) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return autoExecuteService.listTargetLocks(ctx.tenantId(), ctx.workspaceId());
    }

    @PostMapping("/publish/locks/{id}/clear-quarantine")
    public void clearQuarantine(HttpServletRequest req, @PathVariable long id, @RequestBody(required = false) ClearQuarantineReq body) {
        autoExecuteService.clearQuarantine(RequestContext.from(req), id, body == null ? null : body.reason());
    }

    @GetMapping("/audit/reports")
    public List<ComplianceReportView> listReports(HttpServletRequest req,
                                                  @RequestParam(required = false) Long workspaceId,
                                                  @RequestParam(required = false) Integer page,
                                                  @RequestParam(required = false) Integer size) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return complianceAuditService.listComplianceReports(ctx.tenantId(), ctx.workspaceId(), page, size);
    }

    @PostMapping("/audit/reports/run")
    public ComplianceReportView runAudit(HttpServletRequest req,
                                         @RequestParam(required = false) Long workspaceId,
                                         @Valid @RequestBody RunAuditReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER, RoleGuard.STANDARD_ADMIN);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return complianceAuditService.runComplianceAudit(ctx, ctx.workspaceId(), body.modelTableId(), body.environmentId());
    }

    @PostMapping("/audit/reports/run-batch")
    public BatchAuditResult runBatchAudit(HttpServletRequest req,
                                          @RequestParam(required = false) Long workspaceId,
                                          @Valid @RequestBody BatchAuditReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER, RoleGuard.STANDARD_ADMIN);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return complianceAuditService.runBatchComplianceAudit(ctx, ctx.workspaceId(), body.environmentId(), body.subjectAreaId());
    }

    @PostMapping("/audit/reconcile/from-live")
    public ReconcileSummary reconcileFromLive(HttpServletRequest req,
                                              @RequestParam(required = false) Long workspaceId,
                                              @Valid @RequestBody RunAuditReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return reconciliationService.reconcileFromLive(ctx, ctx.workspaceId(), body.modelTableId(), body.environmentId());
    }
}
