package com.datamodeling.iam.service;

/**
 * Synchronous in-transaction Spring application event emitted after a new workspace is created,
 * allowing downstream modules (e.g. modeling) to seed starter layers/subject areas without
 * creating bean dependency cycles.
 */
public record WorkspaceCreatedEvent(long tenantId, long workspaceId, String actorId) {
}
