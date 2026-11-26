package com.datamodeling.iam.service;

import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;

@Service
public class GovernanceAndUserService {

    private final JdbcTemplate jdbcTemplate;
    private final AuthService authService;
    private final AuditAndOutboxWriter auditWriter;

    public GovernanceAndUserService(JdbcTemplate jdbcTemplate, AuthService authService, AuditAndOutboxWriter auditWriter) {
        this.jdbcTemplate = jdbcTemplate;
        this.authService = authService;
        this.auditWriter = auditWriter;
    }

    public record ApprovalView(
            long id,
            String resourceType,
            String resourceId,
            String title,
            String status,
            String requesterId,
            String approverId,
            String decisionComment,
            LocalDateTime createdAt,
            LocalDateTime decidedAt
    ) {}

    public record AuditLogView(
            long id,
            String actorId,
            String action,
            String resourceType,
            String resourceId,
            String beforeJson,
            String afterJson,
            String reason,
            LocalDateTime createdAt
    ) {}

    public record UserSummaryView(
            long id,
            String username,
            String displayName,
            String roleCode,
            String status,
            LocalDateTime createdAt
    ) {}

    public List<ApprovalView> listApprovals(long tenantId, String status) {
        if (status != null && !status.isBlank()) {
            return jdbcTemplate.query("""
                    SELECT id, resource_type, resource_id, title, status, requester_id, approver_id,
                           decision_comment, created_at, decided_at
                    FROM sys_approval_request WHERE tenant_id = ? AND status = ? ORDER BY id DESC LIMIT 100
                    """, this::mapApproval, tenantId, status);
        }
        return jdbcTemplate.query("""
                SELECT id, resource_type, resource_id, title, status, requester_id, approver_id,
                       decision_comment, created_at, decided_at
                FROM sys_approval_request WHERE tenant_id = ? ORDER BY id DESC LIMIT 100
                """, this::mapApproval, tenantId);
    }

    @Transactional
    public ApprovalView createApproval(RequestContext ctx, Long workspaceId, String resourceType, String resourceId, String title) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO sys_approval_request
                      (tenant_id, workspace_id, resource_type, resource_id, title, status, requester_id)
                    VALUES (?, ?, ?, ?, ?, 'PENDING', ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, ctx.tenantId());
            if (workspaceId == null) ps.setNull(2, java.sql.Types.BIGINT); else ps.setLong(2, workspaceId);
            ps.setString(3, resourceType);
            ps.setString(4, resourceId);
            ps.setString(5, title);
            ps.setString(6, ctx.actorId());
            return ps;
        }, kh);
        long id = kh.getKey().longValue();
        return listApprovals(ctx.tenantId(), null).stream().filter(a -> a.id() == id).findFirst().orElseThrow();
    }

    @Transactional
    public ApprovalView decideApproval(RequestContext ctx, long approvalId, boolean approve, String comment) {
        String nextStatus = approve ? "APPROVED" : "REJECTED";
        int updated = jdbcTemplate.update("""
                UPDATE sys_approval_request
                SET status = ?, approver_id = ?, decision_comment = ?, decided_at = CURRENT_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ? AND status = 'PENDING'
                """, nextStatus, ctx.actorId(), comment, ctx.tenantId(), approvalId);
        if (updated == 0) {
            throw new DomainException(HttpStatus.CONFLICT, "审批单不存在或已被处理");
        }
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "DECIDE_APPROVAL",
                "APPROVAL", String.valueOf(approvalId), "PENDING", nextStatus, comment);
        return listApprovals(ctx.tenantId(), null).stream().filter(a -> a.id() == approvalId).findFirst().orElseThrow();
    }

    public List<AuditLogView> listAuditLogs(long tenantId) {
        return jdbcTemplate.query("""
                SELECT id, actor_id, action, resource_type, resource_id, before_json, after_json, reason, created_at
                FROM sys_audit_log WHERE tenant_id = ? ORDER BY id DESC LIMIT 100
                """, (rs, r) -> {
            Timestamp ts = rs.getTimestamp("created_at");
            return new AuditLogView(
                    rs.getLong("id"), rs.getString("actor_id"), rs.getString("action"),
                    rs.getString("resource_type"), rs.getString("resource_id"),
                    rs.getString("before_json"), rs.getString("after_json"),
                    rs.getString("reason"), ts == null ? null : ts.toLocalDateTime()
            );
        }, tenantId);
    }

    public List<UserSummaryView> listUsers(long tenantId) {
        return jdbcTemplate.query("""
                SELECT id, username, display_name, role_code, status, created_at
                FROM iam_user WHERE tenant_id = ? ORDER BY id ASC
                """, (rs, r) -> {
            Timestamp ts = rs.getTimestamp("created_at");
            return new UserSummaryView(
                    rs.getLong("id"), rs.getString("username"), rs.getString("display_name"),
                    rs.getString("role_code"), rs.getString("status"), ts == null ? null : ts.toLocalDateTime()
            );
        }, tenantId);
    }

    @Transactional
    public UserSummaryView createUser(RequestContext ctx, String username, String displayName, String rawPassword, String roleCode) {
        String hash = authService.hashPassword(rawPassword);
        KeyHolder kh = new GeneratedKeyHolder();
        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO iam_user (tenant_id, username, display_name, password_hash, role_code, status)
                    VALUES (?, ?, ?, ?, ?, 'ACTIVE')
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, ctx.tenantId());
            ps.setString(2, username.trim());
            ps.setString(3, displayName.trim());
            ps.setString(4, hash);
            ps.setString(5, roleCode.trim());
            return ps;
        }, kh);
        long id = kh.getKey().longValue();
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "CREATE_USER",
                "USER", String.valueOf(id), null, username.trim() + " (" + roleCode + ")", null);
        return listUsers(ctx.tenantId()).stream().filter(u -> u.id() == id).findFirst().orElseThrow();
    }

    private ApprovalView mapApproval(java.sql.ResultSet rs, int r) throws java.sql.SQLException {
        Timestamp ct = rs.getTimestamp("created_at");
        Timestamp dt = rs.getTimestamp("decided_at");
        return new ApprovalView(
                rs.getLong("id"), rs.getString("resource_type"), rs.getString("resource_id"),
                rs.getString("title"), rs.getString("status"), rs.getString("requester_id"),
                rs.getString("approver_id"), rs.getString("decision_comment"),
                ct == null ? null : ct.toLocalDateTime(), dt == null ? null : dt.toLocalDateTime()
        );
    }
}
