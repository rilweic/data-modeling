package com.datamodeling.iam.service;

/**
 * Extension point implemented by downstream domain modules (e.g. publish, standards) to bind
 * approval gates onto their owned resources without violating unidirectional module boundaries.
 */
public interface ApprovalTargetBinder {

    boolean supports(String resourceType);

    /**
     * Optional pre-insert hook invoked inside createApproval's transaction BEFORE inserting sys_approval_request.
     * Allows domain modules to acquire row locks in a consistent order and return a frozen resourceId.
     * Returning null keeps the original resourceId.
     */
    default String prepareBeforeCreate(long tenantId, long workspaceId, String resourceType, String resourceId) {
        return null;
    }

    void bindOnCreate(long tenantId, long workspaceId, String resourceType, String resourceId, long approvalId, String actorId);

    void onDecided(long tenantId, long workspaceId, long approvalId, boolean approved, String actorId);

    default void onWithdrawn(long tenantId, long workspaceId, long approvalId, String actorId) {
        // Optional hook for domain resources that transition on approval withdrawal (e.g. PENDING_APPROVAL -> CANCELLED)
    }
}
