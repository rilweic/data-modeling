package com.datamodeling.publish.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.QueryBounds;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.iam.service.EnvironmentService;
import com.datamodeling.iam.service.EnvironmentService.EnvironmentView;
import com.datamodeling.modeling.service.ModelingService;
import com.datamodeling.modeling.service.ModelingService.ModelTableIdentity;
import com.datamodeling.publish.domain.PublishStateMachine.PublishStatus;
import com.datamodeling.publish.mapper.PubBatchMapper;
import com.datamodeling.publish.mapper.PubEnvDeploymentMapper;
import com.datamodeling.publish.mapper.PubPublishPlanMapper;
import com.datamodeling.publish.mapper.PubPublishStatementMapper;
import com.datamodeling.publish.model.entity.PubBatchEntity;
import com.datamodeling.publish.model.entity.PubEnvDeploymentEntity;
import com.datamodeling.publish.model.entity.PubPublishPlanEntity;
import com.datamodeling.publish.model.entity.PubPublishStatementEntity;
import com.datamodeling.publish.service.PublishAndAuditService.EnvDeploymentView;
import com.datamodeling.publish.service.PublishAndAuditService.PublishBatchView;
import com.datamodeling.publish.service.PublishAndAuditService.PublishPlanView;
import com.datamodeling.publish.service.PublishAndAuditService.PublishStatementView;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Read/query service for publish batches, publish plans, statements, and per-environment deployment pointers.
 * Enforces bounded pagination on list queries to prevent unbounded full-table scans in production.
 */
@Service
public class PublishQueryService {

    private final PubBatchMapper batchMapper;
    private final PubPublishPlanMapper publishPlanMapper;
    private final PubPublishStatementMapper publishStatementMapper;
    private final PubEnvDeploymentMapper envDeploymentMapper;
    private final ModelingService modelingService;
    private final EnvironmentService envService;

    public PublishQueryService(
            PubBatchMapper batchMapper,
            PubPublishPlanMapper publishPlanMapper,
            PubPublishStatementMapper publishStatementMapper,
            PubEnvDeploymentMapper envDeploymentMapper,
            ModelingService modelingService,
            EnvironmentService envService
    ) {
        this.batchMapper = batchMapper;
        this.publishPlanMapper = publishPlanMapper;
        this.publishStatementMapper = publishStatementMapper;
        this.envDeploymentMapper = envDeploymentMapper;
        this.modelingService = modelingService;
        this.envService = envService;
    }

    public List<PublishBatchView> listBatches(long tenantId, long workspaceId) {
        return listBatches(tenantId, workspaceId, 1, QueryBounds.DEFAULT_PAGE_SIZE);
    }

    public List<PublishBatchView> listBatches(long tenantId, long workspaceId, Integer page, Integer size) {
        int safePage = QueryBounds.clampPage(page);
        int safeSize = QueryBounds.clampSize(size, QueryBounds.DEFAULT_PAGE_SIZE, QueryBounds.MAX_PAGE_SIZE);

        Map<Long, EnvironmentView> envMap = envService.listEnvironments(tenantId, workspaceId).stream()
                .collect(Collectors.toMap(EnvironmentView::id, e -> e));
        Map<Long, String> tableNames = modelingService.listTableNamesInWorkspace(tenantId, workspaceId);

        List<PubBatchEntity> batchRows = batchMapper.selectPage(
                Page.of(safePage, safeSize, false),
                Wrappers.<PubBatchEntity>lambdaQuery()
                        .eq(PubBatchEntity::getTenantId, tenantId)
                        .eq(PubBatchEntity::getWorkspaceId, workspaceId)
                        .orderByDesc(PubBatchEntity::getId))
                .getRecords();

        List<Long> batchIds = batchRows.stream().map(PubBatchEntity::getId).toList();
        List<PubPublishPlanEntity> planEntities = new ArrayList<>();
        if (!batchIds.isEmpty()) {
            planEntities.addAll(publishPlanMapper.selectList(Wrappers.<PubPublishPlanEntity>lambdaQuery()
                    .eq(PubPublishPlanEntity::getTenantId, tenantId)
                    .eq(PubPublishPlanEntity::getWorkspaceId, workspaceId)
                    .in(PubPublishPlanEntity::getBatchId, batchIds)
                    .orderByDesc(PubPublishPlanEntity::getId)));
        }
        // Include bounded legacy single-plan records (created before V5 pub_batch) on page 1
        if (safePage == 1) {
            List<PubPublishPlanEntity> legacyPlans = publishPlanMapper.selectPage(
                    Page.of(1, safeSize, false),
                    Wrappers.<PubPublishPlanEntity>lambdaQuery()
                            .eq(PubPublishPlanEntity::getTenantId, tenantId)
                            .eq(PubPublishPlanEntity::getWorkspaceId, workspaceId)
                            .isNull(PubPublishPlanEntity::getBatchId)
                            .orderByDesc(PubPublishPlanEntity::getId))
                    .getRecords();
            planEntities.addAll(legacyPlans);
        }

        Map<Long, List<PublishStatementView>> statementsByPlan = loadStatementsByPlanIds(
                tenantId, planEntities.stream().map(PubPublishPlanEntity::getId).toList(), false);

        Map<Long, List<PublishPlanView>> byBatch = new LinkedHashMap<>();
        List<PublishBatchView> out = new ArrayList<>();

        for (PubPublishPlanEntity pe : planEntities) {
            PublishPlanView pv = toPublishPlanView(pe, tableNames, envMap, statementsByPlan.getOrDefault(pe.getId(), List.of()));
            if (pe.getBatchId() != null) {
                byBatch.computeIfAbsent(pe.getBatchId(), k -> new ArrayList<>()).add(pv);
            } else {
                EnvironmentView env = envMap.get(pv.environmentId());
                out.add(buildBatchView(
                        -pv.id(), "#" + pv.id(), pv.environmentId(),
                        env != null ? env.envCode() : pv.envCode(),
                        env != null ? env.envName() : pv.envCode(),
                        env != null ? env.controlMode() : EnvironmentService.MODE_DIRECT,
                        pv.execMode(), null, pe.getCreatedBy(), pv.createdAt(), List.of(pv)));
            }
        }

        for (PubBatchEntity br : batchRows) {
            List<PublishPlanView> plans = byBatch.getOrDefault(br.getId(), List.of());
            if (plans.isEmpty()) continue;
            EnvironmentView env = envMap.get(br.getEnvironmentId());
            out.add(buildBatchView(
                    br.getId(), br.getBatchNo(), br.getEnvironmentId(),
                    env != null ? env.envCode() : plans.get(0).envCode(),
                    env != null ? env.envName() : plans.get(0).envCode(),
                    env != null ? env.controlMode() : EnvironmentService.MODE_DIRECT,
                    br.getExecMode(), br.getRemark(), br.getCreatedBy(), br.getCreatedAt(), plans));
        }

        out.sort(Comparator.comparing(PublishBatchView::createdAt, Comparator.nullsLast(Comparator.reverseOrder())));
        return out.size() > safeSize ? out.subList(0, safeSize) : out;
    }

    public PublishBatchView getBatch(long tenantId, long workspaceId, long batchId, List<PublishPlanView> createdPlans) {
        if (batchId < 0) {
            PublishPlanView pv = getPublishPlan(tenantId, workspaceId, -batchId, false);
            EnvironmentView env = envService.getEnvironment(tenantId, workspaceId, pv.environmentId());
            PubPublishPlanEntity meta = publishPlanMapper.selectOne(Wrappers.<PubPublishPlanEntity>lambdaQuery()
                    .select(PubPublishPlanEntity::getCreatedBy)
                    .eq(PubPublishPlanEntity::getTenantId, tenantId)
                    .eq(PubPublishPlanEntity::getWorkspaceId, workspaceId)
                    .eq(PubPublishPlanEntity::getId, pv.id())
                    .last("LIMIT 1"));
            String createdBy = meta == null ? null : meta.getCreatedBy();
            return buildBatchView(
                    -pv.id(), "#" + pv.id(), pv.environmentId(), env.envCode(), env.envName(), env.controlMode(),
                    pv.execMode(), null, createdBy, pv.createdAt(), List.of(pv));
        }
        PubBatchEntity br = batchMapper.selectOne(Wrappers.<PubBatchEntity>lambdaQuery()
                .eq(PubBatchEntity::getTenantId, tenantId)
                .eq(PubBatchEntity::getWorkspaceId, workspaceId)
                .eq(PubBatchEntity::getId, batchId)
                .last("LIMIT 1"));
        if (br == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "物化批次不存在或不属于当前工作空间: " + batchId);
        }
        EnvironmentView env = envService.getEnvironment(tenantId, workspaceId, br.getEnvironmentId());
        Map<Long, String> tableNames = modelingService.listTableNamesInWorkspace(tenantId, workspaceId);
        Map<Long, EnvironmentView> envMap = Map.of(env.id(), env);
        List<PublishPlanView> plans;
        if (createdPlans != null) {
            plans = createdPlans;
        } else {
            List<PubPublishPlanEntity> batchPlanEntities = publishPlanMapper.selectList(Wrappers.<PubPublishPlanEntity>lambdaQuery()
                    .eq(PubPublishPlanEntity::getTenantId, tenantId)
                    .eq(PubPublishPlanEntity::getWorkspaceId, workspaceId)
                    .eq(PubPublishPlanEntity::getBatchId, batchId)
                    .orderByAsc(PubPublishPlanEntity::getId));
            Map<Long, List<PublishStatementView>> stmtMap = loadStatementsByPlanIds(
                    tenantId, batchPlanEntities.stream().map(PubPublishPlanEntity::getId).toList(), false);
            plans = batchPlanEntities.stream()
                    .map(pe -> toPublishPlanView(pe, tableNames, envMap, stmtMap.getOrDefault(pe.getId(), List.of())))
                    .toList();
        }
        return buildBatchView(
                batchId, br.getBatchNo(), br.getEnvironmentId(), env.envCode(), env.envName(), env.controlMode(),
                br.getExecMode(), br.getRemark(), br.getCreatedBy(), br.getCreatedAt(), plans);
    }

    public List<Long> listPlanIdsInBatch(long tenantId, long workspaceId, long batchId) {
        if (batchId < 0) {
            return List.of(-batchId);
        }
        return publishPlanMapper.selectList(Wrappers.<PubPublishPlanEntity>lambdaQuery()
                .select(PubPublishPlanEntity::getId)
                .eq(PubPublishPlanEntity::getTenantId, tenantId)
                .eq(PubPublishPlanEntity::getWorkspaceId, workspaceId)
                .eq(PubPublishPlanEntity::getBatchId, batchId)
                .orderByAsc(PubPublishPlanEntity::getId))
                .stream()
                .map(PubPublishPlanEntity::getId)
                .toList();
    }

    public List<PublishPlanView> listPublishPlans(long tenantId, long workspaceId) {
        return listPublishPlans(tenantId, workspaceId, 1, QueryBounds.DEFAULT_LOG_PAGE_SIZE);
    }

    public List<PublishPlanView> listPublishPlans(long tenantId, long workspaceId, Integer page, Integer size) {
        int safePage = QueryBounds.clampPage(page);
        int safeSize = QueryBounds.clampSize(size, QueryBounds.DEFAULT_LOG_PAGE_SIZE, QueryBounds.MAX_PAGE_SIZE);
        List<PubPublishPlanEntity> entities = publishPlanMapper.selectPage(
                Page.of(safePage, safeSize, false),
                Wrappers.<PubPublishPlanEntity>lambdaQuery()
                        .eq(PubPublishPlanEntity::getTenantId, tenantId)
                        .eq(PubPublishPlanEntity::getWorkspaceId, workspaceId)
                        .orderByDesc(PubPublishPlanEntity::getId))
                .getRecords();
        if (entities.isEmpty()) {
            return List.of();
        }
        Map<Long, String> tableNames = modelingService.listTableNamesInWorkspace(tenantId, workspaceId);
        Map<Long, EnvironmentView> envMap = envService.listEnvironments(tenantId, workspaceId).stream()
                .collect(Collectors.toMap(EnvironmentView::id, e -> e));
        Map<Long, List<PublishStatementView>> statementsByPlan = loadStatementsByPlanIds(
                tenantId, entities.stream().map(PubPublishPlanEntity::getId).toList(), false);
        return entities.stream()
                .map(e -> toPublishPlanView(e, tableNames, envMap, statementsByPlan.getOrDefault(e.getId(), List.of())))
                .toList();
    }

    public PublishPlanView getPublishPlan(long tenantId, long workspaceId, long planId, boolean includeSql) {
        PubPublishPlanEntity e = publishPlanMapper.selectOne(Wrappers.<PubPublishPlanEntity>lambdaQuery()
                .eq(PubPublishPlanEntity::getTenantId, tenantId)
                .eq(PubPublishPlanEntity::getWorkspaceId, workspaceId)
                .eq(PubPublishPlanEntity::getId, planId)
                .last("LIMIT 1"));
        if (e == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "Publish plan not found: " + planId);
        }
        ModelTableIdentity tbl = modelingService.findTableIdentity(tenantId, workspaceId, e.getModelTableId());
        EnvironmentView env = envService.getEnvironment(tenantId, workspaceId, e.getEnvironmentId());
        return new PublishPlanView(
                e.getId(),
                e.getPlanType() != null ? e.getPlanType() : "NORMAL",
                e.getParentPlanId(),
                e.getModelTableId(),
                tbl != null ? tbl.tableName() : ("#" + e.getModelTableId()),
                e.getModelVersionNo(), e.getEnvironmentId(), env.envCode(),
                e.getCanonicalTargetKey(), e.getMaxDataRisk(), e.getMaxRuntimeImpact(),
                e.getExecMode(), e.getStatus(), e.getCreatedAt(),
                loadStatementsByPlanIds(tenantId, List.of(planId), includeSql).getOrDefault(planId, List.of())
        );
    }

    public List<EnvDeploymentView> listDeployments(long tenantId, long workspaceId) {
        Map<Long, String> tableNames = modelingService.listTableNamesInWorkspace(tenantId, workspaceId);
        if (tableNames.isEmpty()) {
            return List.of();
        }
        Map<Long, EnvironmentView> envMap = envService.listEnvironments(tenantId, workspaceId).stream()
                .collect(Collectors.toMap(EnvironmentView::id, e -> e));
        List<PubEnvDeploymentEntity> rows = envDeploymentMapper.selectList(Wrappers.<PubEnvDeploymentEntity>lambdaQuery()
                .eq(PubEnvDeploymentEntity::getTenantId, tenantId)
                .in(PubEnvDeploymentEntity::getModelTableId, tableNames.keySet()));
        return rows.stream()
                .filter(d -> envMap.containsKey(d.getEnvironmentId()))
                .sorted(Comparator.comparing(PubEnvDeploymentEntity::getModelTableId)
                        .thenComparingInt(d -> envMap.get(d.getEnvironmentId()).sortOrder())
                        .thenComparing(PubEnvDeploymentEntity::getEnvironmentId))
                .map(d -> new EnvDeploymentView(
                        d.getModelTableId(),
                        d.getEnvironmentId(),
                        envMap.get(d.getEnvironmentId()).envCode(),
                        d.getDeployedVersionNo(),
                        d.getDeploymentRevision(),
                        d.getLastPublishPlanId(),
                        d.getDeployedAt()))
                .toList();
    }

    private PublishBatchView buildBatchView(
            long id, String batchNo, long envId, String envCode, String envName, String controlMode,
            String execMode, String remark, String createdBy, LocalDateTime createdAt, List<PublishPlanView> plans
    ) {
        int approval = 0, executing = 0, ok = 0, pendingVerify = 0, ready = 0, failed = 0, cancelled = 0;
        for (PublishPlanView p : plans) {
            PublishStatus ps = parsePublishStatus(p.status());
            if (ps == PublishStatus.SUCCEEDED || ps == PublishStatus.VERIFIED_SUCCEEDED || ps == PublishStatus.VERIFIED_STALE) {
                ok++;
            } else if (ps == PublishStatus.EXPORTED) {
                pendingVerify++;
            } else if (ps == PublishStatus.EXECUTING) {
                executing++;
            } else if (ps == PublishStatus.PENDING_APPROVAL || "NEEDS_APPROVAL".equals(p.status())) {
                approval++;
            } else if (ps == PublishStatus.READY) {
                ready++;
            } else if (ps == PublishStatus.CANCELLED) {
                cancelled++;
            } else {
                failed++;
            }
        }
        String overall;
        if (executing > 0) overall = PublishStatus.EXECUTING.name();
        else if (approval > 0) overall = PublishStatus.PENDING_APPROVAL.name();
        else if (pendingVerify > 0) overall = "PENDING_VERIFY";
        else if (ready > 0) overall = PublishStatus.READY.name();
        else if (failed > 0 && ok > 0) overall = PublishStatus.PARTIAL_FAILED.name();
        else if (failed > 0) overall = "FAILED";
        else if (cancelled == plans.size() && !plans.isEmpty()) overall = PublishStatus.CANCELLED.name();
        else overall = "COMPLETED";

        return new PublishBatchView(
                id, batchNo, envId, envCode, envName, controlMode, execMode, remark, overall,
                plans.size(), approval, executing, ok, pendingVerify, failed, cancelled, createdBy, createdAt, plans);
    }

    private static PublishStatus parsePublishStatus(String status) {
        if (status == null) return null;
        try {
            return PublishStatus.valueOf(status);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private PublishPlanView toPublishPlanView(
            PubPublishPlanEntity e, Map<Long, String> tableNames, Map<Long, EnvironmentView> envMap,
            List<PublishStatementView> statements
    ) {
        EnvironmentView env = envMap.get(e.getEnvironmentId());
        return new PublishPlanView(
                e.getId(),
                e.getPlanType() != null ? e.getPlanType() : "NORMAL",
                e.getParentPlanId(),
                e.getModelTableId(),
                tableNames.getOrDefault(e.getModelTableId(), "#" + e.getModelTableId()),
                e.getModelVersionNo(),
                e.getEnvironmentId(),
                env != null ? env.envCode() : ("#" + e.getEnvironmentId()),
                e.getCanonicalTargetKey(),
                e.getMaxDataRisk(),
                e.getMaxRuntimeImpact(),
                e.getExecMode(),
                e.getStatus(),
                e.getCreatedAt(),
                statements
        );
    }

    private Map<Long, List<PublishStatementView>> loadStatementsByPlanIds(
            long tenantId, Collection<Long> planIds, boolean includeSql
    ) {
        if (planIds == null || planIds.isEmpty()) {
            return Map.of();
        }
        var query = Wrappers.<PubPublishStatementEntity>lambdaQuery()
                .eq(PubPublishStatementEntity::getTenantId, tenantId)
                .in(PubPublishStatementEntity::getPublishPlanId, planIds)
                .orderByAsc(PubPublishStatementEntity::getPublishPlanId)
                .orderByAsc(PubPublishStatementEntity::getSeqNo);
        if (!includeSql) {
            query.select(PubPublishStatementEntity::getPublishPlanId, PubPublishStatementEntity::getSeqNo,
                    PubPublishStatementEntity::getDataRisk, PubPublishStatementEntity::getRuntimeImpact,
                    PubPublishStatementEntity::getStatus);
        }
        Map<Long, List<PublishStatementView>> byPlan = new HashMap<>();
        for (PubPublishStatementEntity s : publishStatementMapper.selectList(query)) {
            byPlan.computeIfAbsent(s.getPublishPlanId(), k -> new ArrayList<>())
                    .add(new PublishStatementView(
                            s.getSeqNo(), includeSql ? s.getDdlSql() : "", s.getDataRisk(), s.getRuntimeImpact(), s.getStatus()));
        }
        return byPlan;
    }
}
