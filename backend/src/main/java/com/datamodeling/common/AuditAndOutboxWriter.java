package com.datamodeling.common;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Append-only audit log and transactional outbox writer (ADR-0004).
 */
@Component
public class AuditAndOutboxWriter {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public AuditAndOutboxWriter(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public void recordAudit(long tenantId, Long workspaceId, String actorId, String action,
                            String resourceType, String resourceId, Object beforeObj, Object afterObj, String reason) {
        jdbcTemplate.update("""
                INSERT INTO sys_audit_log
                  (tenant_id, workspace_id, actor_id, action, resource_type, resource_id, before_json, after_json, reason)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                tenantId, workspaceId, actorId, action, resourceType, resourceId,
                toJson(beforeObj), toJson(afterObj), reason);
    }

    public void enqueueOutbox(long tenantId, String aggregateType, String aggregateId, String eventType, Object payload) {
        jdbcTemplate.update("""
                INSERT INTO sys_outbox_event
                  (tenant_id, aggregate_type, aggregate_id, event_type, payload_json, status)
                VALUES (?, ?, ?, ?, ?, 'PENDING')
                """,
                tenantId, aggregateType, aggregateId, eventType, toJson(payload));
    }

    private String toJson(Object obj) {
        if (obj == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize JSON", e);
        }
    }
}
