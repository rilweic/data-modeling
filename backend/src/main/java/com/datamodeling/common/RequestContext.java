package com.datamodeling.common;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Authenticated request context carrying tenantId, actorId, and roleCode.
 */
public record RequestContext(long tenantId, String actorId, String roleCode) {

    public static final String ATTR_TENANT_ID = "dm.tenantId";
    public static final String ATTR_ACTOR_ID = "dm.actorId";
    public static final String ATTR_ROLE_CODE = "dm.roleCode";

    public RequestContext(long tenantId, String actorId) {
        this(tenantId, actorId, "TENANT_ADMIN");
    }

    public static RequestContext from(HttpServletRequest request) {
        Object attrTenant = request.getAttribute(ATTR_TENANT_ID);
        Object attrActor = request.getAttribute(ATTR_ACTOR_ID);
        Object attrRole = request.getAttribute(ATTR_ROLE_CODE);
        if (attrTenant instanceof Long t && attrActor instanceof String a && attrRole instanceof String r) {
            return new RequestContext(t, a, r);
        }
        String tenantHeader = request.getHeader("X-Tenant-Id");
        String actorHeader = request.getHeader("X-Actor-Id");
        String roleHeader = request.getHeader("X-Role-Code");
        long tenantId = (tenantHeader != null && !tenantHeader.isBlank()) ? Long.parseLong(tenantHeader.trim()) : 1L;
        String actorId = (actorHeader != null && !actorHeader.isBlank()) ? actorHeader.trim() : "admin";
        String roleCode = (roleHeader != null && !roleHeader.isBlank()) ? roleHeader.trim() : "VIEWER";
        return new RequestContext(tenantId, actorId, roleCode);
    }
}
