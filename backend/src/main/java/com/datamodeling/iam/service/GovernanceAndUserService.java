package com.datamodeling.iam.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.QueryBounds;
import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.common.model.entity.SysAuditLogEntity;
import com.datamodeling.iam.mapper.IamUserMapper;
import com.datamodeling.iam.mapper.SysApprovalRequestMapper;
import com.datamodeling.iam.model.entity.IamUserEntity;
import com.datamodeling.iam.model.entity.SysApprovalRequestEntity;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class GovernanceAndUserService {

    private static final List<String> STANDARD_RESOURCE_TYPES = List.of(
            "WORD_ROOT", "CODE_SET", "DATA_ELEMENT", "CLASSIFICATION"
    );

    private final SysApprovalRequestMapper approvalMapper;
    private final IamUserMapper userMapper;
    private final AuthService authService;
    private final WorkspaceService workspaceService;
    private final AuditAndOutboxWriter auditWriter;
    private final List<ApprovalTargetBinder> targetBinders;

    public GovernanceAndUserService(
            SysApprovalRequestMapper approvalMapper,
            IamUserMapper userMapper,
            AuthService authService,
            WorkspaceService workspaceService,
            AuditAndOutboxWriter auditWriter,
            List<ApprovalTargetBinder> targetBinders
    ) {
        this.approvalMapper = approvalMapper;
        this.userMapper = userMapper;
        this.authService = authService;
        this.workspaceService = workspaceService;
        this.auditWriter = auditWriter;
        this.targetBinders = targetBinders == null ? List.of() : targetBinders;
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

    public List<ApprovalView> listApprovals(RequestContext ctx, long workspaceId, String status) {
        return listApprovals(ctx, workspaceId, status, 1, QueryBounds.DEFAULT_LOG_PAGE_SIZE);
    }

    public List<ApprovalView> listApprovals(RequestContext ctx, long workspaceId, String status, Integer page, Integer size) {
        int safePage = QueryBounds.clampPage(page);
        int safeSize = QueryBounds.clampSize(size, QueryBounds.DEFAULT_LOG_PAGE_SIZE, QueryBounds.MAX_PAGE_SIZE);
        boolean isTenantAdmin = RoleGuard.TENANT_ADMIN.equalsIgnoreCase(ctx.roleCode());
        boolean isStandardAdmin = RoleGuard.STANDARD_ADMIN.equalsIgnoreCase(ctx.roleCode());

        LambdaQueryWrapper<SysApprovalRequestEntity> qw = Wrappers.<SysApprovalRequestEntity>lambdaQuery()
                .eq(SysApprovalRequestEntity::getTenantId, ctx.tenantId())
                .eq(status != null && !status.isBlank(), SysApprovalRequestEntity::getStatus, status)
                .orderByDesc(SysApprovalRequestEntity::getId);

        if (isTenantAdmin) {
            // Tenant admin sees active workspace approvals + tenant-level standard approvals (never other workspaces)
            qw.and(w -> w.eq(SysApprovalRequestEntity::getWorkspaceId, workspaceId)
                    .or(s -> s.isNull(SysApprovalRequestEntity::getWorkspaceId)
                            .in(SysApprovalRequestEntity::getResourceType, STANDARD_RESOURCE_TYPES)));
        } else if (isStandardAdmin) {
            // Standard admin sees ONLY tenant-level standard approvals
            qw.isNull(SysApprovalRequestEntity::getWorkspaceId)
                    .in(SysApprovalRequestEntity::getResourceType, STANDARD_RESOURCE_TYPES);
        } else {
            // Workspace-scoped roles & VIEWER see ONLY approvals belonging to their workspace
            qw.eq(SysApprovalRequestEntity::getWorkspaceId, workspaceId);
        }

        return approvalMapper.selectPage(Page.of(safePage, safeSize, false), qw).getRecords().stream()
                .map(this::toApprovalView)
                .toList();
    }

    public String findApprovalStatus(long tenantId, long approvalId) {
        SysApprovalRequestEntity req = approvalMapper.selectOne(Wrappers.<SysApprovalRequestEntity>lambdaQuery()
                .select(SysApprovalRequestEntity::getStatus)
                .eq(SysApprovalRequestEntity::getTenantId, tenantId)
                .eq(SysApprovalRequestEntity::getId, approvalId)
                .last("LIMIT 1"));
        return req == null ? null : req.getStatus();
    }

    public void verifyAndConsumeStandardApproval(
            long tenantId, String resourceType, long standardId, String expectedFrozenKey, boolean policyRequired
    ) {
        String exactId = String.valueOf(standardId);
        String prefixLike = exactId + "@%";
        SysApprovalRequestEntity latest = approvalMapper.selectLatestForStandardForUpdate(
                tenantId, resourceType, exactId, prefixLike);

        if (latest == null
                || STATUS_CONSUMED.equalsIgnoreCase(latest.getStatus())
                || STATUS_CANCELLED.equalsIgnoreCase(latest.getStatus())) {
            if (policyRequired) {
                throw new DomainException(HttpStatus.FORBIDDEN,
                        "当前已开启数据标准发布审批门禁，" + resourceType + " #" + standardId + " 当前草稿版本尚未审批通过，禁止发布");
            }
            return;
        }
        if (STATUS_PENDING.equalsIgnoreCase(latest.getStatus()) || STATUS_REJECTED.equalsIgnoreCase(latest.getStatus())) {
            throw new DomainException(HttpStatus.FORBIDDEN,
                    resourceType + " #" + standardId + " 存在未通过的审批单（状态：" + latest.getStatus() + "），禁止发布新版本");
        }
        if (STATUS_APPROVED.equalsIgnoreCase(latest.getStatus())) {
            if (!expectedFrozenKey.equals(latest.getResourceId())) {
                throw new DomainException(HttpStatus.FORBIDDEN,
                        resourceType + " #" + standardId + " 草稿在审批通过后已发生变更（审批冻结版本不匹配），请重新发起审批后再发布");
            }
            int consumed = approvalMapper.consumeApprovedRequest(tenantId, latest.getId());
            if (consumed != 1) {
                throw new DomainException(HttpStatus.CONFLICT,
                        resourceType + " #" + standardId + " 审批单已被消费或状态已变更，请重新发起审批");
            }
            return;
        }
        throw new DomainException(HttpStatus.FORBIDDEN,
                resourceType + " #" + standardId + " 审批状态异常（" + latest.getStatus() + "），禁止发布");
    }

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_REJECTED = "REJECTED";
    public static final String STATUS_CONSUMED = "CONSUMED";
    public static final String STATUS_CANCELLED = "CANCELLED";

    @Transactional
    public ApprovalView createApproval(RequestContext ctx, Long workspaceId, String resourceType, String resourceId, String title) {
        String normType = resourceType == null ? "" : resourceType.trim().toUpperCase();
        boolean isStandardResource = STANDARD_RESOURCE_TYPES.contains(normType);
        long activeWsId = workspaceId != null ? workspaceId : ctx.workspaceId();
        Long effectiveWorkspaceId = isStandardResource ? null : activeWsId;
        String effectiveResourceId = resourceId == null ? "" : resourceId.trim();

        // Pre-insert hook acquires domain row locks FIRST (consistent lock ordering) and freezes draft revision if applicable
        for (ApprovalTargetBinder binder : targetBinders) {
            if (binder.supports(normType)) {
                String frozen = binder.prepareBeforeCreate(ctx.tenantId(), activeWsId, normType, effectiveResourceId);
                if (frozen != null && !frozen.isBlank()) {
                    effectiveResourceId = frozen;
                }
            }
        }

        SysApprovalRequestEntity entity = new SysApprovalRequestEntity();
        entity.setTenantId(ctx.tenantId());
        entity.setWorkspaceId(effectiveWorkspaceId);
        entity.setResourceType(normType);
        entity.setResourceId(effectiveResourceId);
        entity.setTitle(title);
        entity.setStatus(STATUS_PENDING);
        entity.setRequesterId(ctx.actorId());
        approvalMapper.insert(entity);

        long id = entity.getId();
        for (ApprovalTargetBinder binder : targetBinders) {
            if (binder.supports(normType)) {
                binder.bindOnCreate(ctx.tenantId(), activeWsId, normType, effectiveResourceId, id, ctx.actorId());
            }
        }
        return getApproval(ctx.tenantId(), id);
    }

    @Transactional
    public ApprovalView decideApproval(RequestContext ctx, long approvalId, boolean approve, String comment) {
        long activeWsId = ctx.workspaceId();
        SysApprovalRequestEntity req = approvalMapper.selectOne(Wrappers.<SysApprovalRequestEntity>lambdaQuery()
                .eq(SysApprovalRequestEntity::getTenantId, ctx.tenantId())
                .eq(SysApprovalRequestEntity::getId, approvalId)
                .and(w -> w.isNull(SysApprovalRequestEntity::getWorkspaceId)
                        .or()
                        .eq(SysApprovalRequestEntity::getWorkspaceId, activeWsId))
                .last("LIMIT 1"));
        if (req == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "审批单不存在或不属于当前工作空间");
        }
        String resourceType = req.getResourceType();
        enforceApprovalDecisionRole(ctx, resourceType);

        String nextStatus = approve ? STATUS_APPROVED : STATUS_REJECTED;
        int updated = approvalMapper.decidePendingApproval(
                ctx.tenantId(), activeWsId, approvalId, nextStatus, ctx.actorId(), comment);
        if (updated == 0) {
            throw new DomainException(HttpStatus.CONFLICT, "审批单不存在或已被处理");
        }
        for (ApprovalTargetBinder binder : targetBinders) {
            if (binder.supports(resourceType)) {
                binder.onDecided(ctx.tenantId(), activeWsId, approvalId, approve, ctx.actorId());
            }
        }
        auditWriter.recordAudit(ctx.tenantId(), req.getWorkspaceId(), ctx.actorId(), "DECIDE_APPROVAL",
                "APPROVAL", String.valueOf(approvalId), STATUS_PENDING, nextStatus, comment);
        return getApproval(ctx.tenantId(), approvalId);
    }

    @Transactional
    public ApprovalView withdrawApproval(RequestContext ctx, long approvalId, String reason) {
        long activeWsId = ctx.workspaceId();
        SysApprovalRequestEntity req = approvalMapper.selectOne(Wrappers.<SysApprovalRequestEntity>lambdaQuery()
                .eq(SysApprovalRequestEntity::getTenantId, ctx.tenantId())
                .eq(SysApprovalRequestEntity::getId, approvalId)
                .and(w -> w.isNull(SysApprovalRequestEntity::getWorkspaceId)
                        .or()
                        .eq(SysApprovalRequestEntity::getWorkspaceId, activeWsId))
                .last("LIMIT 1"));
        if (req == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "审批单不存在或不属于当前工作空间");
        }
        boolean isRequester = ctx.actorId() != null && ctx.actorId().equals(req.getRequesterId());
        if (!isRequester) {
            enforceApprovalDecisionRole(ctx, req.getResourceType());
        }
        String comment = (reason == null || reason.isBlank()) ? "申请人撤回审批" : reason.trim();
        int updated = approvalMapper.withdrawPendingApproval(
                ctx.tenantId(), activeWsId, approvalId, ctx.actorId(), comment);
        if (updated == 0) {
            throw new DomainException(HttpStatus.CONFLICT, "审批单不存在或已非待审批状态，无法撤回");
        }
        for (ApprovalTargetBinder binder : targetBinders) {
            if (binder.supports(req.getResourceType())) {
                binder.onWithdrawn(ctx.tenantId(), activeWsId, approvalId, ctx.actorId());
            }
        }
        auditWriter.recordAudit(ctx.tenantId(), req.getWorkspaceId(), ctx.actorId(), "WITHDRAW_APPROVAL",
                "APPROVAL", String.valueOf(approvalId), STATUS_PENDING, STATUS_CANCELLED, comment);
        return getApproval(ctx.tenantId(), approvalId);
    }

    public void cancelPendingApprovalIfBound(RequestContext ctx, Long approvalId, String reason) {
        if (approvalId == null) {
            return;
        }
        long activeWsId = ctx.workspaceId();
        SysApprovalRequestEntity req = approvalMapper.selectOne(Wrappers.<SysApprovalRequestEntity>lambdaQuery()
                .eq(SysApprovalRequestEntity::getTenantId, ctx.tenantId())
                .eq(SysApprovalRequestEntity::getId, approvalId)
                .and(w -> w.isNull(SysApprovalRequestEntity::getWorkspaceId)
                        .or()
                        .eq(SysApprovalRequestEntity::getWorkspaceId, activeWsId))
                .last("LIMIT 1"));
        if (req == null || !STATUS_PENDING.equals(req.getStatus())) {
            return;
        }
        String comment = (reason == null || reason.isBlank()) ? "关联发布单已撤销" : reason.trim();
        int updated = approvalMapper.withdrawPendingApproval(
                ctx.tenantId(), activeWsId, approvalId, ctx.actorId(), comment);
        if (updated > 0) {
            for (ApprovalTargetBinder binder : targetBinders) {
                if (binder.supports(req.getResourceType())) {
                    binder.onWithdrawn(ctx.tenantId(), activeWsId, approvalId, ctx.actorId());
                }
            }
            auditWriter.recordAudit(ctx.tenantId(), req.getWorkspaceId(), ctx.actorId(), "WITHDRAW_APPROVAL",
                    "APPROVAL", String.valueOf(approvalId), STATUS_PENDING, STATUS_CANCELLED, comment);
        }
    }

    private void enforceApprovalDecisionRole(RequestContext ctx, String resourceType) {
        String rt = resourceType == null ? "" : resourceType.trim().toUpperCase();
        switch (rt) {
            case "WORD_ROOT", "CODE_SET", "DATA_ELEMENT", "CLASSIFICATION" ->
                    RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
            default ->
                    // PUBLISH_PLAN, PUBLISH_BATCH, MODEL_TABLE, etc. MUST be decided by TENANT_ADMIN or WORKSPACE_ADMIN
                    RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        }
    }

    private ApprovalView getApproval(long tenantId, long approvalId) {
        SysApprovalRequestEntity e = approvalMapper.selectOne(Wrappers.<SysApprovalRequestEntity>lambdaQuery()
                .eq(SysApprovalRequestEntity::getTenantId, tenantId)
                .eq(SysApprovalRequestEntity::getId, approvalId)
                .last("LIMIT 1"));
        if (e == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "审批单不存在: " + approvalId);
        }
        return toApprovalView(e);
    }

    public List<AuditLogView> listAuditLogs(RequestContext ctx, long workspaceId) {
        return listAuditLogs(ctx, workspaceId, 1, QueryBounds.DEFAULT_LOG_PAGE_SIZE);
    }

    public List<AuditLogView> listAuditLogs(RequestContext ctx, long workspaceId, Integer page, Integer size) {
        int safePage = QueryBounds.clampPage(page);
        int safeSize = QueryBounds.clampSize(size, QueryBounds.DEFAULT_LOG_PAGE_SIZE, QueryBounds.MAX_PAGE_SIZE);
        boolean isTenantAdmin = RoleGuard.TENANT_ADMIN.equalsIgnoreCase(ctx.roleCode());
        boolean isStandardAdmin = RoleGuard.STANDARD_ADMIN.equalsIgnoreCase(ctx.roleCode());
        boolean isViewer = RoleGuard.VIEWER.equalsIgnoreCase(ctx.roleCode());

        Long wsFilter = (!isTenantAdmin && !isStandardAdmin) ? workspaceId : null;
        List<String> resourceFilter = isStandardAdmin ? STANDARD_RESOURCE_TYPES : null;

        return auditWriter.listRecentAuditLogs(ctx.tenantId(), wsFilter, resourceFilter, safePage, safeSize).stream()
                .map(e -> {
                    String actor = e.getActorId();
                    String before = e.getBeforeJson();
                    String after = e.getAfterJson();
                    String reason = e.getReason();
                    if (isViewer) {
                        actor = maskActor(actor);
                        before = (before != null && !before.isBlank()) ? "[只读访客已脱敏]" : null;
                        after = (after != null && !after.isBlank()) ? "[只读访客已脱敏]" : null;
                        reason = (reason != null && !reason.isBlank()) ? "[只读访客已脱敏]" : null;
                    }
                    return new AuditLogView(
                            e.getId(), actor, e.getAction(), e.getResourceType(), e.getResourceId(),
                            before, after, reason, e.getCreatedAt());
                })
                .toList();
    }

    private static String maskActor(String actor) {
        if (actor == null || actor.isBlank()) return "-";
        if (actor.length() <= 2) return actor.charAt(0) + "***";
        return actor.substring(0, 2) + "***";
    }

    public List<UserSummaryView> listUsers(long tenantId) {
        return userMapper.selectList(Wrappers.<IamUserEntity>lambdaQuery()
                .eq(IamUserEntity::getTenantId, tenantId)
                .orderByAsc(IamUserEntity::getId))
                .stream()
                .map(u -> new UserSummaryView(
                        u.getId(), u.getUsername(), u.getDisplayName(),
                        u.getRoleCode(), u.getStatus(), u.getCreatedAt()))
                .toList();
    }

    @Transactional
    public UserSummaryView createUser(RequestContext ctx, String username, String displayName, String rawPassword, String roleCode) {
        String hash = authService.hashPassword(rawPassword);
        IamUserEntity entity = new IamUserEntity();
        entity.setTenantId(ctx.tenantId());
        entity.setUsername(username.trim());
        entity.setDisplayName(displayName.trim());
        entity.setPasswordHash(hash);
        entity.setRoleCode(roleCode.trim());
        entity.setStatus("ACTIVE");
        userMapper.insert(entity);

        long id = entity.getId();
        workspaceService.grantInitialMembership(ctx.tenantId(), ctx.workspaceId(), username.trim(), roleCode.trim(), ctx.actorId());
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "CREATE_USER",
                "USER", String.valueOf(id), null, username.trim() + " (" + roleCode + ")", null);
        return listUsers(ctx.tenantId()).stream().filter(u -> u.id() == id).findFirst().orElseThrow();
    }

    private ApprovalView toApprovalView(SysApprovalRequestEntity e) {
        return new ApprovalView(
                e.getId(), e.getResourceType(), e.getResourceId(), e.getTitle(),
                e.getStatus(), e.getRequesterId(), e.getApproverId(),
                e.getDecisionComment(), e.getCreatedAt(), e.getDecidedAt()
        );
    }
}
