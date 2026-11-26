package com.datamodeling.iam.api;

import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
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

    public GovernanceAndUserController(GovernanceAndUserService service) {
        this.service = service;
    }

    public record CreateApprovalReq(Long workspaceId, @NotBlank String resourceType, @NotBlank String resourceId, @NotBlank String title) {}
    public record DecideReq(boolean approve, String comment) {}
    public record CreateUserReq(@NotBlank String username, @NotBlank String displayName, @NotBlank String password, @NotBlank String roleCode) {}

    @GetMapping("/approvals")
    public List<ApprovalView> listApprovals(HttpServletRequest req, @RequestParam(required = false) String status) {
        return service.listApprovals(RequestContext.from(req).tenantId(), status);
    }

    @PostMapping("/approvals")
    public ApprovalView createApproval(HttpServletRequest req, @Valid @RequestBody CreateApprovalReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        return service.createApproval(ctx, body.workspaceId(), body.resourceType(), body.resourceId(), body.title());
    }

    @PostMapping("/approvals/{id}/decide")
    public ApprovalView decideApproval(HttpServletRequest req, @PathVariable long id, @RequestBody DecideReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        return service.decideApproval(ctx, id, body.approve(), body.comment());
    }

    @GetMapping("/audit/logs")
    public List<AuditLogView> listAuditLogs(HttpServletRequest req) {
        return service.listAuditLogs(RequestContext.from(req).tenantId());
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
