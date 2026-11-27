package com.datamodeling.common;

import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import org.springframework.http.HttpStatus;

import java.util.Set;

/**
 * Central server-side RBAC enforcement helper.
 */
public final class RoleGuard {

    public static final long DEFAULT_WORKSPACE_ID = 1L;

    public static final String TENANT_ADMIN = "TENANT_ADMIN";
    public static final String STANDARD_ADMIN = "STANDARD_ADMIN";
    public static final String WORKSPACE_ADMIN = "WORKSPACE_ADMIN";
    public static final String DW_DEVELOPER = "DW_DEVELOPER";
    public static final String VIEWER = "VIEWER";

    private static final Set<String> VALID_ROLES = Set.of(
            TENANT_ADMIN, STANDARD_ADMIN, WORKSPACE_ADMIN, DW_DEVELOPER, VIEWER
    );

    private RoleGuard() {}

    public static void requireAny(RequestContext ctx, String... allowedRoles) {
        for (String role : allowedRoles) {
            if (role.equalsIgnoreCase(ctx.roleCode())) {
                return;
            }
        }
        throw new DomainException(HttpStatus.FORBIDDEN,
                "权限不足：当前角色 [" + ctx.roleCode() + "] 无权执行该操作");
    }

    public static void requireValidRoleCode(String roleCode) {
        if (roleCode == null || !VALID_ROLES.contains(roleCode.trim().toUpperCase())) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "无效角色代码：" + roleCode);
        }
    }

    /**
     * Enforces the V1 single-workspace boundary on the server side so callers cannot
     * probe or write into arbitrary non-default workspace IDs before multi-workspace RBAC is enabled.
     */
    public static void requireSingleWorkspaceBoundary(Long workspaceId) {
        if (workspaceId != null && workspaceId != DEFAULT_WORKSPACE_ID) {
            throw new DomainException(HttpStatus.FORBIDDEN,
                    "当前 V1 单工作空间模式仅允许访问默认工作空间 (workspaceId=" + DEFAULT_WORKSPACE_ID + ")");
        }
    }
}
