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
     * Ensures the explicitly passed workspaceId matches the authenticated workspace context.
     */
    public static void requireMatchingWorkspace(RequestContext ctx, Long workspaceId) {
        if (workspaceId != null && workspaceId != ctx.workspaceId()) {
            throw new DomainException(HttpStatus.FORBIDDEN,
                    "请求参数 workspaceId=" + workspaceId + " 与当前授权工作空间 #" + ctx.workspaceId() + " 不一致");
        }
    }
}
