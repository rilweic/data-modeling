package com.datamodeling.iam.api;

import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.iam.service.AuthService;
import com.datamodeling.iam.service.EnvironmentService;
import com.datamodeling.iam.service.EnvironmentService.ApprovalConfigView;
import com.datamodeling.iam.service.GovernanceAndUserService;
import com.datamodeling.iam.service.GovernanceAndUserService.*;
import com.datamodeling.iam.service.WorkspaceService;
import com.datamodeling.iam.service.WorkspaceService.WorkspaceMemberView;
import com.datamodeling.iam.service.WorkspaceService.WorkspaceView;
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
    private final WorkspaceService workspaceService;
    private final AuthService authService;

    public GovernanceAndUserController(
            GovernanceAndUserService service,
            EnvironmentService environmentService,
            WorkspaceService workspaceService,
            AuthService authService
    ) {
        this.service = service;
        this.environmentService = environmentService;
        this.workspaceService = workspaceService;
        this.authService = authService;
    }

    public record CreateApprovalReq(Long workspaceId, @NotBlank String resourceType, @NotBlank String resourceId, @NotBlank String title) {}
    public record DecideReq(boolean approve, String comment) {}
    public record WithdrawReq(String reason) {}
    public record UpdateApprovalConfigReq(boolean requirePublishApproval, boolean requireApprovalForControlled,
                                          boolean requireApprovalForProd, boolean requireStandardApproval) {}
    public record CreateUserReq(@NotBlank String username, @NotBlank String displayName, @NotBlank String password, @NotBlank String roleCode) {}
    public record CreateWorkspaceReq(@NotBlank String code, @NotBlank String name) {}
    public record AssignWorkspaceMemberReq(@NotBlank String username, @NotBlank String roleCode) {}

    @GetMapping("/approvals")
    public List<ApprovalView> listApprovals(HttpServletRequest req,
                                            @RequestParam(required = false) Long workspaceId,
                                            @RequestParam(required = false) String status,
                                            @RequestParam(required = false) Integer page,
                                            @RequestParam(required = false) Integer size) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return service.listApprovals(ctx, ctx.workspaceId(), status, page, size);
    }

    @GetMapping("/approvals/config")
    public ApprovalConfigView getApprovalConfig(HttpServletRequest req,
                                                @RequestParam(required = false) Long workspaceId) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.STANDARD_ADMIN);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return environmentService.getApprovalConfig(ctx.tenantId(), ctx.workspaceId());
    }

    @PutMapping("/approvals/config")
    public ApprovalConfigView updateApprovalConfig(HttpServletRequest req,
                                                   @RequestParam(required = false) Long workspaceId,
                                                   @RequestBody UpdateApprovalConfigReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return environmentService.updateApprovalConfig(ctx, ctx.workspaceId(), new ApprovalConfigView(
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
        RoleGuard.requireMatchingWorkspace(ctx, body.workspaceId());
        return service.createApproval(ctx, ctx.workspaceId(), body.resourceType(), body.resourceId(), body.title());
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
    public List<AuditLogView> listAuditLogs(HttpServletRequest req,
                                            @RequestParam(required = false) Long workspaceId,
                                            @RequestParam(required = false) Integer page,
                                            @RequestParam(required = false) Integer size) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return service.listAuditLogs(ctx, ctx.workspaceId(), page, size);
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

    @GetMapping("/iam/workspaces")
    public List<WorkspaceView> listWorkspaces(HttpServletRequest req) {
        RequestContext ctx = RequestContext.from(req);
        String token = AuthController.extractBearerToken(req);
        String tenantRole = authService.resolveToken(token)
                .map(AuthService.UserInfo::roleCode)
                .orElse(ctx.roleCode());
        return workspaceService.listAccessibleWorkspaces(ctx.tenantId(), ctx.actorId(), tenantRole);
    }

    @PostMapping("/iam/workspaces")
    public WorkspaceView createWorkspace(HttpServletRequest req, @Valid @RequestBody CreateWorkspaceReq body) {
        RequestContext ctx = RequestContext.from(req);
        return workspaceService.createWorkspace(ctx, body.code(), body.name());
    }

    @GetMapping("/iam/workspaces/{id}/members")
    public List<WorkspaceMemberView> listWorkspaceMembers(HttpServletRequest req, @PathVariable long id) {
        return workspaceService.listWorkspaceMembers(RequestContext.from(req), id);
    }

    @PutMapping("/iam/workspaces/{id}/members")
    public WorkspaceMemberView assignWorkspaceMember(HttpServletRequest req,
                                                     @PathVariable long id,
                                                     @Valid @RequestBody AssignWorkspaceMemberReq body) {
        return workspaceService.assignWorkspaceMemberRole(RequestContext.from(req), id, body.username(), body.roleCode());
    }

    @DeleteMapping("/iam/workspaces/{id}/members/{username}")
    public void removeWorkspaceMember(HttpServletRequest req, @PathVariable long id, @PathVariable String username) {
        workspaceService.removeWorkspaceMember(RequestContext.from(req), id, username);
    }
}
