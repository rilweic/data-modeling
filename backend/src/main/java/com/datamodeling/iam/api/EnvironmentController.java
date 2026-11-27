package com.datamodeling.iam.api;

import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector.ProbeResult;
import com.datamodeling.iam.service.EnvironmentService;
import com.datamodeling.iam.service.EnvironmentService.DatasourceView;
import com.datamodeling.iam.service.EnvironmentService.DbMappingView;
import com.datamodeling.iam.service.EnvironmentService.EnvironmentView;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/env")
public class EnvironmentController {

    private final EnvironmentService envService;

    public EnvironmentController(EnvironmentService envService) {
        this.envService = envService;
    }

    public record TestConnReq(@NotBlank String host, @NotNull Integer port, @NotBlank String username, String password) {}
    public record CreateDatasourceReq(@NotBlank String name, @NotBlank String host, @NotNull Integer port, @NotBlank String username, String password) {}
    public record UpsertMappingReq(@NotNull Long environmentId, @NotBlank String logicalDbName, @NotNull Long datasourceId, @NotBlank String physicalSchema) {}
    public record CreateEnvironmentReq(@NotBlank String envCode, String envName, Integer sortOrder, @NotBlank String controlMode, String description) {}
    public record UpdateEnvironmentReq(String envName, Integer sortOrder, @NotBlank String controlMode, String description) {}

    @GetMapping("/environments")
    public List<EnvironmentView> listEnvironments(HttpServletRequest req, @RequestParam(required = false) Long workspaceId) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return envService.listEnvironments(ctx.tenantId(), ctx.workspaceId());
    }

    @PostMapping("/environments")
    public EnvironmentView createEnvironment(HttpServletRequest req,
                                             @RequestParam(required = false) Long workspaceId,
                                             @Valid @RequestBody CreateEnvironmentReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return envService.createEnvironment(ctx, ctx.workspaceId(), body.envCode(), body.envName(),
                body.sortOrder() != null ? body.sortOrder() : 10, body.controlMode(), body.description());
    }

    @PutMapping("/environments/{id}")
    public EnvironmentView updateEnvironment(HttpServletRequest req,
                                             @RequestParam(required = false) Long workspaceId,
                                             @PathVariable long id,
                                             @Valid @RequestBody UpdateEnvironmentReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return envService.updateEnvironment(ctx, ctx.workspaceId(), id, body.envName(),
                body.sortOrder() != null ? body.sortOrder() : 10, body.controlMode(), body.description());
    }

    @GetMapping("/datasources")
    public List<DatasourceView> listDatasources(HttpServletRequest req, @RequestParam(required = false) Long workspaceId) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return envService.listDatasources(ctx.tenantId(), ctx.workspaceId());
    }

    @PostMapping("/datasources/test")
    public ProbeResult testConnection(HttpServletRequest req, @Valid @RequestBody TestConnReq body) {
        RoleGuard.requireAny(RequestContext.from(req), RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        return envService.testMysqlConnection(body.host(), body.port(), body.username(), body.password());
    }

    @PostMapping("/datasources")
    public DatasourceView createDatasource(HttpServletRequest req,
                                           @RequestParam(required = false) Long workspaceId,
                                           @Valid @RequestBody CreateDatasourceReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return envService.createMysqlDatasource(ctx, ctx.workspaceId(),
                body.name(), body.host(), body.port(), body.username(), body.password());
    }

    @GetMapping("/db-mappings")
    public List<DbMappingView> listDbMappings(HttpServletRequest req, @RequestParam(required = false) Long workspaceId) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return envService.listDbMappings(ctx.tenantId(), ctx.workspaceId());
    }

    @PutMapping("/db-mappings")
    public DbMappingView upsertDbMapping(HttpServletRequest req,
                                         @RequestParam(required = false) Long workspaceId,
                                         @Valid @RequestBody UpsertMappingReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return envService.upsertDbMapping(ctx, ctx.workspaceId(),
                body.environmentId(), "MYSQL", body.logicalDbName(), body.datasourceId(), body.physicalSchema());
    }
}
