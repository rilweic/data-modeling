package com.datamodeling.common;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.datamodeling.common.mapper.SysAuditLogMapper;
import com.datamodeling.common.mapper.SysOutboxEventMapper;
import com.datamodeling.common.model.entity.SysAuditLogEntity;
import com.datamodeling.common.model.entity.SysOutboxEventEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Append-only audit log and transactional outbox writer/reader (ADR-0004).
 */
@Component
public class AuditAndOutboxWriter {

    private final SysAuditLogMapper auditLogMapper;
    private final SysOutboxEventMapper outboxEventMapper;
    private final ObjectMapper objectMapper;

    public AuditAndOutboxWriter(
            SysAuditLogMapper auditLogMapper,
            SysOutboxEventMapper outboxEventMapper,
            ObjectMapper objectMapper
    ) {
        this.auditLogMapper = auditLogMapper;
        this.outboxEventMapper = outboxEventMapper;
        this.objectMapper = objectMapper;
    }

    public void recordAudit(long tenantId, Long workspaceId, String actorId, String action,
                            String resourceType, String resourceId, Object beforeObj, Object afterObj, String reason) {
        SysAuditLogEntity entity = new SysAuditLogEntity();
        entity.setTenantId(tenantId);
        entity.setWorkspaceId(workspaceId);
        entity.setActorId(actorId);
        entity.setAction(action);
        entity.setResourceType(resourceType);
        entity.setResourceId(resourceId);
        entity.setBeforeJson(toJson(beforeObj));
        entity.setAfterJson(toJson(afterObj));
        entity.setReason(reason);
        auditLogMapper.insert(entity);
    }

    public void enqueueOutbox(long tenantId, String aggregateType, String aggregateId, String eventType, Object payload) {
        SysOutboxEventEntity entity = new SysOutboxEventEntity();
        entity.setTenantId(tenantId);
        entity.setAggregateType(aggregateType);
        entity.setAggregateId(aggregateId);
        entity.setEventType(eventType);
        entity.setPayloadJson(toJson(payload));
        entity.setStatus("PENDING");
        outboxEventMapper.insert(entity);
    }

    public List<SysAuditLogEntity> listRecentAuditLogs(long tenantId, Long workspaceId, List<String> resourceTypes, int limit) {
        return listRecentAuditLogs(tenantId, workspaceId, resourceTypes, 1, limit);
    }

    public List<SysAuditLogEntity> listRecentAuditLogs(long tenantId, Long workspaceId, List<String> resourceTypes, int page, int size) {
        int safePage = QueryBounds.clampPage(page);
        int safeSize = QueryBounds.clampSize(size, QueryBounds.DEFAULT_LOG_PAGE_SIZE, QueryBounds.MAX_PAGE_SIZE);
        LambdaQueryWrapper<SysAuditLogEntity> qw = Wrappers.<SysAuditLogEntity>lambdaQuery()
                .eq(SysAuditLogEntity::getTenantId, tenantId)
                .eq(workspaceId != null, SysAuditLogEntity::getWorkspaceId, workspaceId)
                .in(resourceTypes != null && !resourceTypes.isEmpty(), SysAuditLogEntity::getResourceType, resourceTypes)
                .orderByDesc(SysAuditLogEntity::getId);
        return auditLogMapper.selectPage(Page.of(safePage, safeSize, false), qw).getRecords();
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
