package com.datamodeling.iam.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.iam.mapper.IamMemberRoleMapper;
import com.datamodeling.iam.mapper.IamUserMapper;
import com.datamodeling.iam.mapper.IamWorkspaceMapper;
import com.datamodeling.iam.model.entity.IamMemberRoleEntity;
import com.datamodeling.iam.model.entity.IamUserEntity;
import com.datamodeling.iam.model.entity.IamWorkspaceEntity;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Two-level multi-workspace RBAC service backed by iam_workspace and iam_member_role.
 *
 * Level 1 (TENANT): TENANT_ADMIN (all workspaces) and STANDARD_ADMIN (tenant standards + read access).
 * Level 2 (WORKSPACE): WORKSPACE_ADMIN / DW_DEVELOPER / VIEWER per workspace in iam_member_role.
 */
@Service
public class WorkspaceService {

    public static final String SCOPE_TENANT = "TENANT";
    public static final String SCOPE_WORKSPACE = "WORKSPACE";

    private static final Set<String> WORKSPACE_ROLES = Set.of(
            RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER, RoleGuard.VIEWER
    );

    private final IamWorkspaceMapper workspaceMapper;
    private final IamMemberRoleMapper memberRoleMapper;
    private final IamUserMapper userMapper;
    private final EnvironmentService environmentService;
    private final AuditAndOutboxWriter auditWriter;
    private final ApplicationEventPublisher eventPublisher;

    public WorkspaceService(
            IamWorkspaceMapper workspaceMapper,
            IamMemberRoleMapper memberRoleMapper,
            IamUserMapper userMapper,
            EnvironmentService environmentService,
            AuditAndOutboxWriter auditWriter,
            ApplicationEventPublisher eventPublisher
    ) {
        this.workspaceMapper = workspaceMapper;
        this.memberRoleMapper = memberRoleMapper;
        this.userMapper = userMapper;
        this.environmentService = environmentService;
        this.auditWriter = auditWriter;
        this.eventPublisher = eventPublisher;
    }

    public record WorkspaceView(
            long id,
            String code,
            String name,
            String effectiveRoleCode,
            LocalDateTime createdAt
    ) {}

    public record WorkspaceMemberView(
            long id,
            long workspaceId,
            String username,
            String displayName,
            String tenantRoleCode,
            String workspaceRoleCode,
            LocalDateTime updatedAt
    ) {}

    /**
     * Resolves a user's effective role in the requested workspace, enforcing tenant ownership
     * and workspace membership. Throws 404 if workspace does not exist in tenant, or 403 if denied.
     */
    public String resolveEffectiveRole(long tenantId, String username, String tenantRoleCode, long workspaceId) {
        IamWorkspaceEntity ws = workspaceMapper.selectOne(Wrappers.<IamWorkspaceEntity>lambdaQuery()
                .select(IamWorkspaceEntity::getId)
                .eq(IamWorkspaceEntity::getTenantId, tenantId)
                .eq(IamWorkspaceEntity::getId, workspaceId)
                .last("LIMIT 1"));
        if (ws == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "工作空间不存在: " + workspaceId);
        }

        if (RoleGuard.TENANT_ADMIN.equalsIgnoreCase(tenantRoleCode)) {
            return RoleGuard.TENANT_ADMIN;
        }

        IamMemberRoleEntity member = memberRoleMapper.selectOne(Wrappers.<IamMemberRoleEntity>lambdaQuery()
                .eq(IamMemberRoleEntity::getTenantId, tenantId)
                .eq(IamMemberRoleEntity::getUserId, username)
                .eq(IamMemberRoleEntity::getScopeType, SCOPE_WORKSPACE)
                .eq(IamMemberRoleEntity::getScopeId, workspaceId)
                .last("LIMIT 1"));
        if (member != null) {
            // STANDARD_ADMIN with no higher role keeps STANDARD_ADMIN unless explicitly granted workspace admin/dev
            return member.getRoleCode();
        }

        if (RoleGuard.STANDARD_ADMIN.equalsIgnoreCase(tenantRoleCode)) {
            return RoleGuard.STANDARD_ADMIN;
        }

        throw new DomainException(HttpStatus.FORBIDDEN,
                "无权访问工作空间 #" + workspaceId + "，请联系管理员在「用户与工作空间」中授予该工作空间角色");
    }

    public List<WorkspaceView> listAccessibleWorkspaces(long tenantId, String username, String tenantRoleCode) {
        List<IamWorkspaceEntity> all = workspaceMapper.selectList(Wrappers.<IamWorkspaceEntity>lambdaQuery()
                .eq(IamWorkspaceEntity::getTenantId, tenantId)
                .orderByAsc(IamWorkspaceEntity::getId));
        if (all.isEmpty()) {
            return List.of();
        }
        if (RoleGuard.TENANT_ADMIN.equalsIgnoreCase(tenantRoleCode)) {
            return all.stream()
                    .map(w -> new WorkspaceView(w.getId(), w.getCode(), w.getName(), RoleGuard.TENANT_ADMIN, w.getCreatedAt()))
                    .toList();
        }

        Map<Long, String> wsRoleMap = memberRoleMapper.selectList(Wrappers.<IamMemberRoleEntity>lambdaQuery()
                        .eq(IamMemberRoleEntity::getTenantId, tenantId)
                        .eq(IamMemberRoleEntity::getUserId, username)
                        .eq(IamMemberRoleEntity::getScopeType, SCOPE_WORKSPACE))
                .stream()
                .collect(Collectors.toMap(IamMemberRoleEntity::getScopeId, IamMemberRoleEntity::getRoleCode, (a, b) -> a));

        boolean isStandardAdmin = RoleGuard.STANDARD_ADMIN.equalsIgnoreCase(tenantRoleCode);
        List<WorkspaceView> out = new ArrayList<>();
        for (IamWorkspaceEntity w : all) {
            String assigned = wsRoleMap.get(w.getId());
            if (assigned != null) {
                out.add(new WorkspaceView(w.getId(), w.getCode(), w.getName(), assigned, w.getCreatedAt()));
            } else if (isStandardAdmin) {
                out.add(new WorkspaceView(w.getId(), w.getCode(), w.getName(), RoleGuard.STANDARD_ADMIN, w.getCreatedAt()));
            }
        }
        return out;
    }

    @Transactional
    public WorkspaceView createWorkspace(RequestContext ctx, String code, String name) {
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN);
        String cleanCode = code == null ? "" : code.trim().toLowerCase(Locale.ROOT);
        String cleanName = name == null ? "" : name.trim();
        if (!cleanCode.matches("^[a-z][a-z0-9_]{1,62}$")) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "工作空间编码必须以小写字母开头，仅含小写字母/数字/下划线（2-63位）");
        }
        if (cleanName.isBlank()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "工作空间名称不能为空");
        }

        IamWorkspaceEntity ws = new IamWorkspaceEntity();
        ws.setTenantId(ctx.tenantId());
        ws.setCode(cleanCode);
        ws.setName(cleanName);
        ws.setCreatedBy(ctx.actorId());
        ws.setUpdatedBy(ctx.actorId());
        try {
            workspaceMapper.insert(ws);
        } catch (DuplicateKeyException ex) {
            throw new DomainException(HttpStatus.CONFLICT, "工作空间编码已存在: " + cleanCode);
        }

        long wsId = ws.getId();
        RequestContext wsCtx = new RequestContext(ctx.tenantId(), wsId, ctx.actorId(), ctx.roleCode());
        // Seed default DEV (direct) and PROD (controlled export-only) environments
        environmentService.createEnvironment(wsCtx, wsId, "DEV", "开发环境", 1, EnvironmentService.MODE_DIRECT, "默认直连开发环境");
        environmentService.createEnvironment(wsCtx, wsId, "PROD", "生产环境", 2, EnvironmentService.MODE_CONTROLLED_EXPORT_ONLY, "默认受控生产环境");

        // Notify downstream modules (e.g., modeling) to seed default DW layers & starter subject area
        eventPublisher.publishEvent(new WorkspaceCreatedEvent(ctx.tenantId(), wsId, ctx.actorId()));

        auditWriter.recordAudit(ctx.tenantId(), wsId, ctx.actorId(), "CREATE_WORKSPACE",
                "WORKSPACE", String.valueOf(wsId), null, cleanCode + " / " + cleanName, null);
        return new WorkspaceView(wsId, cleanCode, cleanName, RoleGuard.TENANT_ADMIN, ws.getCreatedAt());
    }

    public List<WorkspaceMemberView> listWorkspaceMembers(RequestContext ctx, long workspaceId) {
        requireCanManageWorkspaceMembers(ctx, workspaceId);
        List<IamMemberRoleEntity> roles = memberRoleMapper.selectList(Wrappers.<IamMemberRoleEntity>lambdaQuery()
                .eq(IamMemberRoleEntity::getTenantId, ctx.tenantId())
                .eq(IamMemberRoleEntity::getScopeType, SCOPE_WORKSPACE)
                .eq(IamMemberRoleEntity::getScopeId, workspaceId)
                .orderByAsc(IamMemberRoleEntity::getUserId));
        if (roles.isEmpty()) {
            return List.of();
        }
        Set<String> usernames = roles.stream().map(IamMemberRoleEntity::getUserId).collect(Collectors.toSet());
        Map<String, IamUserEntity> userMap = userMapper.selectList(Wrappers.<IamUserEntity>lambdaQuery()
                        .eq(IamUserEntity::getTenantId, ctx.tenantId())
                        .in(IamUserEntity::getUsername, usernames))
                .stream()
                .collect(Collectors.toMap(IamUserEntity::getUsername, u -> u, (a, b) -> a));

        return roles.stream().map(r -> {
            IamUserEntity u = userMap.get(r.getUserId());
            return new WorkspaceMemberView(
                    r.getId(),
                    workspaceId,
                    r.getUserId(),
                    u != null ? u.getDisplayName() : r.getUserId(),
                    u != null ? u.getRoleCode() : "",
                    r.getRoleCode(),
                    r.getUpdatedAt()
            );
        }).toList();
    }

    @Transactional
    public WorkspaceMemberView assignWorkspaceMemberRole(
            RequestContext ctx, long workspaceId, String username, String roleCode
    ) {
        requireCanManageWorkspaceMembers(ctx, workspaceId);
        String cleanUser = username == null ? "" : username.trim();
        String normRole = roleCode == null ? "" : roleCode.trim().toUpperCase(Locale.ROOT);
        if (!WORKSPACE_ROLES.contains(normRole)) {
            throw new DomainException(HttpStatus.BAD_REQUEST,
                    "工作空间级角色仅支持 WORKSPACE_ADMIN / DW_DEVELOPER / VIEWER，收到：" + roleCode);
        }

        IamUserEntity user = userMapper.selectOne(Wrappers.<IamUserEntity>lambdaQuery()
                .eq(IamUserEntity::getTenantId, ctx.tenantId())
                .eq(IamUserEntity::getUsername, cleanUser)
                .last("LIMIT 1"));
        if (user == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "用户不存在: " + cleanUser);
        }

        // Replace any existing workspace role for (tenant, user, workspace) so effective role is unique
        memberRoleMapper.delete(Wrappers.<IamMemberRoleEntity>lambdaQuery()
                .eq(IamMemberRoleEntity::getTenantId, ctx.tenantId())
                .eq(IamMemberRoleEntity::getUserId, cleanUser)
                .eq(IamMemberRoleEntity::getScopeType, SCOPE_WORKSPACE)
                .eq(IamMemberRoleEntity::getScopeId, workspaceId));

        IamMemberRoleEntity entity = new IamMemberRoleEntity();
        entity.setTenantId(ctx.tenantId());
        entity.setUserId(cleanUser);
        entity.setScopeType(SCOPE_WORKSPACE);
        entity.setScopeId(workspaceId);
        entity.setRoleCode(normRole);
        entity.setCreatedBy(ctx.actorId());
        entity.setUpdatedBy(ctx.actorId());
        memberRoleMapper.insert(entity);

        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "ASSIGN_WORKSPACE_ROLE",
                "WORKSPACE_MEMBER", workspaceId + ":" + cleanUser, null, normRole, null);

        return new WorkspaceMemberView(
                entity.getId(), workspaceId, cleanUser, user.getDisplayName(),
                user.getRoleCode(), normRole, LocalDateTime.now());
    }

    @Transactional
    public void removeWorkspaceMember(RequestContext ctx, long workspaceId, String username) {
        requireCanManageWorkspaceMembers(ctx, workspaceId);
        String cleanUser = username == null ? "" : username.trim();
        int deleted = memberRoleMapper.delete(Wrappers.<IamMemberRoleEntity>lambdaQuery()
                .eq(IamMemberRoleEntity::getTenantId, ctx.tenantId())
                .eq(IamMemberRoleEntity::getUserId, cleanUser)
                .eq(IamMemberRoleEntity::getScopeType, SCOPE_WORKSPACE)
                .eq(IamMemberRoleEntity::getScopeId, workspaceId));
        if (deleted == 0) {
            throw new DomainException(HttpStatus.NOT_FOUND, "该用户不在当前工作空间成员列表中: " + cleanUser);
        }
        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "REMOVE_WORKSPACE_ROLE",
                "WORKSPACE_MEMBER", workspaceId + ":" + cleanUser, "MEMBER", "REMOVED", null);
    }

    public void grantInitialMembership(long tenantId, long workspaceId, String username, String roleCode, String actorId) {
        String normRole = roleCode == null ? "" : roleCode.trim().toUpperCase(Locale.ROOT);
        IamMemberRoleEntity entity = new IamMemberRoleEntity();
        entity.setTenantId(tenantId);
        entity.setUserId(username);
        if (RoleGuard.TENANT_ADMIN.equals(normRole) || RoleGuard.STANDARD_ADMIN.equals(normRole)) {
            entity.setScopeType(SCOPE_TENANT);
            entity.setScopeId(tenantId);
        } else {
            entity.setScopeType(SCOPE_WORKSPACE);
            entity.setScopeId(workspaceId);
        }
        entity.setRoleCode(normRole);
        entity.setCreatedBy(actorId);
        entity.setUpdatedBy(actorId);
        try {
            memberRoleMapper.insert(entity);
        } catch (DuplicateKeyException ignored) {
            // idempotent
        }
    }

    private void requireCanManageWorkspaceMembers(RequestContext ctx, long workspaceId) {
        IamWorkspaceEntity ws = workspaceMapper.selectOne(Wrappers.<IamWorkspaceEntity>lambdaQuery()
                .select(IamWorkspaceEntity::getId)
                .eq(IamWorkspaceEntity::getTenantId, ctx.tenantId())
                .eq(IamWorkspaceEntity::getId, workspaceId)
                .last("LIMIT 1"));
        if (ws == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "工作空间不存在: " + workspaceId);
        }
        if (RoleGuard.TENANT_ADMIN.equalsIgnoreCase(ctx.roleCode())) {
            return;
        }
        if (RoleGuard.WORKSPACE_ADMIN.equalsIgnoreCase(ctx.roleCode()) && ctx.workspaceId() == workspaceId) {
            return;
        }
        throw new DomainException(HttpStatus.FORBIDDEN, "仅租户管理员或目标工作空间管理员可管理工作空间成员权限");
    }
}
