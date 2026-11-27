package com.datamodeling.iam.api;

import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.iam.service.EnvironmentService;
import com.datamodeling.iam.service.EnvironmentService.ApprovalConfigView;
import com.datamodeling.iam.service.GovernanceAndUserService;
import com.datamodeling.iam.service.GovernanceAndUserService.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1")
public class GovernanceAndUserController {

    private final GovernanceAndUserService service;
    private final EnvironmentService environmentService;

    public GovernanceAndUserController(GovernanceAndUserService service, EnvironmentService environmentService) {
        this.service = service;
        this.environmentService = environmentService;
    }

    public record CreateApprovalReq(Long workspaceId, @NotBlank String resourceType, @NotBlank String resourceId, @NotBlank String title) {}
    public record DecideReq(boolean approve, String comment) {}
    public record WithdrawReq(String reason) {}
    public record UpdateApprovalConfigReq(boolean requirePublishApproval, boolean requireApprovalForControlled,
                                          boolean requireApprovalForProd, boolean requireStandardApproval) {}
    public record CreateUserReq(@NotBlank String username, @NotBlank String displayName, @NotBlank String password, @NotBlank String roleCode) {}

    @GetMapping("/approvals")
    public List<ApprovalView> listApprovals(HttpServletRequest req,
                                            @RequestParam(defaultValue = "1") long workspaceId,
                                            @RequestParam(required = false) String status) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireSingleWorkspaceBoundary(workspaceId);
        return service.listApprovals(ctx, workspaceId, status);
    }

    @GetMapping("/approvals/config")
    public ApprovalConfigView getApprovalConfig(HttpServletRequest req,
                                                @RequestParam(defaultValue = "1") long workspaceId) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.STANDARD_ADMIN);
        RoleGuard.requireSingleWorkspaceBoundary(workspaceId);
        return environmentService.getApprovalConfig(ctx.tenantId(), workspaceId);
    }

    @PutMapping("/approvals/config")
    public ApprovalConfigView updateApprovalConfig(HttpServletRequest req,
                                                   @RequestParam(defaultValue = "1") long workspaceId,
                                                   @RequestBody UpdateApprovalConfigReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        RoleGuard.requireSingleWorkspaceBoundary(workspaceId);
        return environmentService.updateApprovalConfig(ctx, workspaceId, new ApprovalConfigView(
                body.requirePublishApproval(),
                body.requireApprovalForControlled(),
                body.requireApprovalForProd(),
                body.requireStandardApproval()
        ));
    }

    @PostMapping("/approvals")
    public ApprovalView createApproval(HttpServletRequest req, @Valid @RequestBody CreateApprovalReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        RoleGuard.requireSingleWorkspaceBoundary(body.workspaceId());
        return service.createApproval(ctx, body.workspaceId(), body.resourceType(), body.resourceId(), body.title());
    }

    @PostMapping("/approvals/{id}/decide")
    public ApprovalView decideApproval(HttpServletRequest req, @PathVariable long id, @RequestBody DecideReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        return service.decideApproval(ctx, id, body.approve(), body.comment());
    }

    @PostMapping("/approvals/{id}/withdraw")
    public ApprovalView withdrawApproval(HttpServletRequest req, @PathVariable long id,
                                         @RequestBody(required = false) WithdrawReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        return service.withdrawApproval(ctx, id, body == null ? null : body.reason());
    }

    @GetMapping("/audit/logs")
    public List<AuditLogView> listAuditLogs(HttpServletRequest req, @RequestParam(defaultValue = "1") long workspaceId) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireSingleWorkspaceBoundary(workspaceId);
        return service.listAuditLogs(ctx, workspaceId);
    }

    @GetMapping("/iam/users")
    public List<UserSummaryView> listUsers(HttpServletRequest req) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        return service.listUsers(ctx.tenantId());
    }

    @PostMapping("/iam/users")
    public UserSummaryView createUser(HttpServletRequest req, @Valid @RequestBody CreateUserReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN);
        RoleGuard.requireValidRoleCode(body.roleCode());
        return service.createUser(ctx, body.username(), body.displayName(), body.password(), body.roleCode().trim().toUpperCase());
    }
}
