package com.datamodeling.common;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Authenticated request context carrying tenantId, active workspaceId, actorId, and effective roleCode.
 */
public record RequestContext(long tenantId, long workspaceId, String actorId, String roleCode) {

    public static final String ATTR_TENANT_ID = "dm.tenantId";
    public static final String ATTR_WORKSPACE_ID = "dm.workspaceId";
    public static final String ATTR_ACTOR_ID = "dm.actorId";
    public static final String ATTR_ROLE_CODE = "dm.roleCode";

    public RequestContext(long tenantId, String actorId) {
        this(tenantId, RoleGuard.DEFAULT_WORKSPACE_ID, actorId, RoleGuard.TENANT_ADMIN);
    }

    public RequestContext(long tenantId, String actorId, String roleCode) {
        this(tenantId, RoleGuard.DEFAULT_WORKSPACE_ID, actorId, roleCode);
    }

    public static RequestContext from(HttpServletRequest request) {
        Object attrTenant = request.getAttribute(ATTR_TENANT_ID);
        Object attrWs = request.getAttribute(ATTR_WORKSPACE_ID);
        Object attrActor = request.getAttribute(ATTR_ACTOR_ID);
        Object attrRole = request.getAttribute(ATTR_ROLE_CODE);
        if (attrTenant instanceof Long t && attrActor instanceof String a && attrRole instanceof String r) {
            long wsId = attrWs instanceof Long w ? w : RoleGuard.DEFAULT_WORKSPACE_ID;
            return new RequestContext(t, wsId, a, r);
        }
        String tenantHeader = request.getHeader("X-Tenant-Id");
        String wsHeader = request.getHeader("X-Workspace-Id");
        String wsParam = request.getParameter("workspaceId");
        String actorHeader = request.getHeader("X-Actor-Id");
        String roleHeader = request.getHeader("X-Role-Code");
        long tenantId = (tenantHeader != null && !tenantHeader.isBlank()) ? Long.parseLong(tenantHeader.trim()) : 1L;
        long workspaceId = RoleGuard.DEFAULT_WORKSPACE_ID;
        if (wsParam != null && !wsParam.isBlank()) {
            workspaceId = Long.parseLong(wsParam.trim());
        } else if (wsHeader != null && !wsHeader.isBlank()) {
            workspaceId = Long.parseLong(wsHeader.trim());
        }
        String actorId = (actorHeader != null && !actorHeader.isBlank()) ? actorHeader.trim() : "admin";
        String roleCode = (roleHeader != null && !roleHeader.isBlank()) ? roleHeader.trim() : RoleGuard.VIEWER;
        return new RequestContext(tenantId, workspaceId, actorId, roleCode);
    }
}
