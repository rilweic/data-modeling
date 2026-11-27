package com.datamodeling.modeling.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.engine.mysql.Mysql8Dialect;
import com.datamodeling.engine.spi.CanonicalTableSchema;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalColumn;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalIndex;
import com.datamodeling.engine.spi.CanonicalTableSchema.IndexColumn;
import com.datamodeling.iam.service.WorkspaceCreatedEvent;
import com.datamodeling.modeling.mapper.MdlColumnDraftMapper;
import com.datamodeling.modeling.mapper.MdlColumnVersionMapper;
import com.datamodeling.modeling.mapper.MdlIndexDraftMapper;
import com.datamodeling.modeling.mapper.MdlIndexVersionMapper;
import com.datamodeling.modeling.mapper.MdlLayerMapper;
import com.datamodeling.modeling.mapper.MdlSubjectAreaMapper;
import com.datamodeling.modeling.mapper.MdlTableDraftMapper;
import com.datamodeling.modeling.mapper.MdlTableDraftMapper.ModelDraftJoinRow;
import com.datamodeling.modeling.mapper.MdlTableMapper;
import com.datamodeling.modeling.mapper.MdlTableTargetLockMapper;
import com.datamodeling.modeling.mapper.MdlTableVersionMapper;
import com.datamodeling.modeling.model.entity.MdlColumnDraftEntity;
import com.datamodeling.modeling.model.entity.MdlColumnVersionEntity;
import com.datamodeling.modeling.model.entity.MdlIndexDraftEntity;
import com.datamodeling.modeling.model.entity.MdlIndexVersionEntity;
import com.datamodeling.modeling.model.entity.MdlLayerEntity;
import com.datamodeling.modeling.model.entity.MdlSubjectAreaEntity;
import com.datamodeling.modeling.model.entity.MdlTableDraftEntity;
import com.datamodeling.modeling.model.entity.MdlTableEntity;
import com.datamodeling.modeling.model.entity.MdlTableTargetLockEntity;
import com.datamodeling.modeling.model.entity.MdlTableVersionEntity;
import com.datamodeling.standards.domain.StandardModels.DataElementVersionSnapshot;
import com.datamodeling.standards.service.DataElementService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;

@Service
public class ModelingService {

    private static final Logger log = LoggerFactory.getLogger(ModelingService.class);

    private final MdlSubjectAreaMapper subjectAreaMapper;
    private final MdlLayerMapper layerMapper;
    private final MdlTableMapper tableMapper;
    private final MdlTableDraftMapper tableDraftMapper;
    private final MdlColumnDraftMapper columnDraftMapper;
    private final MdlIndexDraftMapper indexDraftMapper;
    private final MdlTableVersionMapper tableVersionMapper;
    private final MdlColumnVersionMapper columnVersionMapper;
    private final MdlIndexVersionMapper indexVersionMapper;
    private final MdlTableTargetLockMapper targetLockMapper;
    private final Mysql8Dialect mysql8Dialect;
    private final DataElementService dataElementService;
    private final AuditAndOutboxWriter auditWriter;
    private final ObjectMapper objectMapper;

    public ModelingService(
            MdlSubjectAreaMapper subjectAreaMapper,
            MdlLayerMapper layerMapper,
            MdlTableMapper tableMapper,
            MdlTableDraftMapper tableDraftMapper,
            MdlColumnDraftMapper columnDraftMapper,
            MdlIndexDraftMapper indexDraftMapper,
            MdlTableVersionMapper tableVersionMapper,
            MdlColumnVersionMapper columnVersionMapper,
            MdlIndexVersionMapper indexVersionMapper,
            MdlTableTargetLockMapper targetLockMapper,
            Mysql8Dialect mysql8Dialect,
            DataElementService dataElementService,
            AuditAndOutboxWriter auditWriter,
            ObjectMapper objectMapper
    ) {
        this.subjectAreaMapper = subjectAreaMapper;
        this.layerMapper = layerMapper;
        this.tableMapper = tableMapper;
        this.tableDraftMapper = tableDraftMapper;
        this.columnDraftMapper = columnDraftMapper;
        this.indexDraftMapper = indexDraftMapper;
        this.tableVersionMapper = tableVersionMapper;
        this.columnVersionMapper = columnVersionMapper;
        this.indexVersionMapper = indexVersionMapper;
        this.targetLockMapper = targetLockMapper;
        this.mysql8Dialect = mysql8Dialect;
        this.dataElementService = dataElementService;
        this.auditWriter = auditWriter;
        this.objectMapper = objectMapper;
    }

    public record LayerView(long id, String code, String name, String enforcementLevel, String namingTemplate, boolean requireWordRoot) {}
    public record SubjectAreaView(long id, Long parentId, String code, String name, String ownerId) {}

    public record ModelTableSummary(
            long id,
            long workspaceId,
            Long subjectAreaId,
            long layerId,
            String layerCode,
            String engineType,
            String logicalDbName,
            String tableName,
            String cnName,
            String tableType,
            int latestPublishedVersion,
            boolean hasUnpublishedChanges,
            String status
    ) {}

    public record ModelColumnInput(
            int colOrder,
            String colName,
            String cnName,
            String physicalType,
            Integer lengthVal,
            Integer scaleVal,
            boolean unsignedFlag,
            boolean nullable,
            boolean isPk,
            boolean autoIncrement,
            String defaultKind,
            String defaultValue,
            boolean onUpdateCurrentTs,
            String bizDescription,
            String dbComment,
            Long dataElementId,
            Integer dataElementVersion,
            Long localClassificationId,
            String overrideReason
    ) {}

    public record ModelIndexColumnInput(
            String colName,
            Integer prefixLength
    ) {}

    public record ModelIndexInput(
            int idxOrder,
            String indexName,
            boolean uniqueFlag,
            List<ModelIndexColumnInput> columns,
            String comment
    ) {}

    public record ModelDraftView(
            long modelTableId,
            int baseVersionNo,
            Long subjectAreaId,
            long layerId,
            String engineType,
            String logicalDbName,
            String tableName,
            String cnName,
            String tableType,
            String bizDescription,
            String dbComment,
            int lockVersion,
            List<ModelColumnInput> columns,
            List<ModelIndexInput> indexes
    ) {}

    public record ModelVersionSnapshot(
            long id,
            long modelTableId,
            int versionNo,
            String changeType,
            Long subjectAreaId,
            long layerId,
            String engineType,
            String logicalDbName,
            String tableName,
            String cnName,
            String tableType,
            String bizDescription,
            String dbComment,
            String canonicalSchemaHash,
            String publishedBy,
            LocalDateTime publishedAt,
            List<ModelColumnInput> columns,
            List<ModelIndexInput> indexes
    ) {
        public ModelVersionSnapshot(
                long id, long modelTableId, int versionNo, String changeType,
                Long subjectAreaId, long layerId, String engineType, String logicalDbName,
                String tableName, String cnName, String tableType, String bizDescription,
                String dbComment, String canonicalSchemaHash, String publishedBy,
                LocalDateTime publishedAt, List<ModelColumnInput> columns
        ) {
            this(id, modelTableId, versionNo, changeType, subjectAreaId, layerId, engineType, logicalDbName,
                    tableName, cnName, tableType, bizDescription, dbComment, canonicalSchemaHash,
                    publishedBy, publishedAt, columns, List.of());
        }
    }

    public record DataElementColumnUsage(
            long modelTableId,
            String tableName,
            String colName,
            int pinnedVersion,
            Long localClassificationId
    ) {}

    public record ReconciledColumnDraft(
            int colOrder,
            String colName,
            String cnName,
            String physicalType,
            Integer lengthVal,
            Integer scaleVal,
            boolean unsignedFlag,
            boolean nullable,
            boolean isPk,
            boolean autoIncrement,
            String defaultKind,
            String defaultValue,
            boolean onUpdateCurrentTs,
            String bizDescription,
            String dbComment,
            Long dataElementId,
            Integer dataElementVersion,
            Long localClassificationId,
            String overrideReason,
            String reviewState
    ) {}

    public List<LayerView> listLayers(long tenantId, long workspaceId) {
        return layerMapper.selectList(Wrappers.<MdlLayerEntity>lambdaQuery()
                .eq(MdlLayerEntity::getTenantId, tenantId)
                .eq(MdlLayerEntity::getWorkspaceId, workspaceId)
                .orderByAsc(MdlLayerEntity::getId))
                .stream()
                .map(this::toLayerView)
                .toList();
    }

    public List<SubjectAreaView> listSubjectAreas(long tenantId, long workspaceId) {
        return subjectAreaMapper.selectList(Wrappers.<MdlSubjectAreaEntity>lambdaQuery()
                .eq(MdlSubjectAreaEntity::getTenantId, tenantId)
                .and(w -> w.eq(MdlSubjectAreaEntity::getWorkspaceId, workspaceId)
                        .or()
                        .isNull(MdlSubjectAreaEntity::getWorkspaceId))
                .orderByAsc(MdlSubjectAreaEntity::getId))
                .stream()
                .map(s -> new SubjectAreaView(s.getId(), s.getParentId(), s.getCode(), s.getName(), s.getOwnerId()))
                .toList();
    }

    @Transactional
    public SubjectAreaView createSubjectArea(RequestContext ctx, long workspaceId, Long parentId, String code, String name, String ownerId) {
        MdlSubjectAreaEntity entity = new MdlSubjectAreaEntity();
        entity.setTenantId(ctx.tenantId());
        entity.setWorkspaceId(workspaceId);
        entity.setParentId(parentId);
        entity.setCode(code.trim());
        entity.setName(name.trim());
        entity.setOwnerId(ownerId == null || ownerId.isBlank() ? ctx.actorId() : ownerId.trim());
        entity.setCreatedBy(ctx.actorId());
        entity.setUpdatedBy(ctx.actorId());
        subjectAreaMapper.insert(entity);

        long id = entity.getId();
        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "CREATE_SUBJECT_AREA", "SUBJECT_AREA", String.valueOf(id), null, code.trim() + " / " + name.trim(), null);
        return listSubjectAreas(ctx.tenantId(), workspaceId).stream().filter(s -> s.id() == id).findFirst().orElseThrow();
    }

    @Transactional
    public SubjectAreaView updateSubjectArea(RequestContext ctx, long workspaceId, long id, Long parentId, String name, String ownerId) {
        if (parentId != null && parentId == id) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "主题域不能将自身设为父级");
        }
        int updated = subjectAreaMapper.update(null, Wrappers.<MdlSubjectAreaEntity>lambdaUpdate()
                .set(MdlSubjectAreaEntity::getParentId, parentId)
                .set(MdlSubjectAreaEntity::getName, name.trim())
                .set(MdlSubjectAreaEntity::getOwnerId, ownerId == null || ownerId.isBlank() ? ctx.actorId() : ownerId.trim())
                .set(MdlSubjectAreaEntity::getUpdatedBy, ctx.actorId())
                .eq(MdlSubjectAreaEntity::getTenantId, ctx.tenantId())
                .eq(MdlSubjectAreaEntity::getWorkspaceId, workspaceId)
                .eq(MdlSubjectAreaEntity::getId, id));
        if (updated == 0) {
            throw new DomainException(HttpStatus.NOT_FOUND, "主题域不存在或不属于当前工作空间: " + id);
        }
        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "UPDATE_SUBJECT_AREA", "SUBJECT_AREA", String.valueOf(id), null, name.trim(), null);
        return listSubjectAreas(ctx.tenantId(), workspaceId).stream().filter(s -> s.id() == id).findFirst().orElseThrow();
    }

    @EventListener
    public void onWorkspaceCreated(WorkspaceCreatedEvent event) {
        long tenantId = event.tenantId();
        long workspaceId = event.workspaceId();
        String actorId = event.actorId();
        RequestContext wsCtx = new RequestContext(tenantId, workspaceId, actorId, RoleGuard.TENANT_ADMIN);
        createLayer(wsCtx, workspaceId, "ODS", "贴源层", "WARN", "ods_{biz}", false);
        createLayer(wsCtx, workspaceId, "DWD", "明细事实层", "STRICT", "dwd_{subject}_{biz}", true);
        createLayer(wsCtx, workspaceId, "DIM", "公共维度层", "STRICT", "dim_{subject}_{biz}", true);
        createLayer(wsCtx, workspaceId, "DWS", "轻度汇总层", "STRICT", "dws_{subject}_{biz}", true);
        createLayer(wsCtx, workspaceId, "ADS", "应用数据层", "WARN", "ads_{biz}", false);
        createSubjectArea(wsCtx, workspaceId, null, "biz", "核心业务域", actorId);
    }

    @Transactional
    public void deleteSubjectArea(RequestContext ctx, long id) {
        long wsId = ctx.workspaceId();
        Long exists = subjectAreaMapper.selectCount(Wrappers.<MdlSubjectAreaEntity>lambdaQuery()
                .eq(MdlSubjectAreaEntity::getTenantId, ctx.tenantId())
                .eq(MdlSubjectAreaEntity::getWorkspaceId, wsId)
                .eq(MdlSubjectAreaEntity::getId, id));
        if (exists == null || exists == 0L) {
            throw new DomainException(HttpStatus.NOT_FOUND, "主题域不存在或不属于当前工作空间: " + id);
        }
        Long children = subjectAreaMapper.selectCount(Wrappers.<MdlSubjectAreaEntity>lambdaQuery()
                .eq(MdlSubjectAreaEntity::getTenantId, ctx.tenantId())
                .eq(MdlSubjectAreaEntity::getParentId, id));
        if (children != null && children > 0L) {
            throw new DomainException(HttpStatus.CONFLICT, "该主题域下存在子主题域，请先删除子主题域");
        }
        Long usedByTables = tableMapper.selectCount(Wrappers.<MdlTableEntity>lambdaQuery()
                .eq(MdlTableEntity::getTenantId, ctx.tenantId())
                .eq(MdlTableEntity::getSubjectAreaId, id));
        if (usedByTables != null && usedByTables > 0L) {
            throw new DomainException(HttpStatus.CONFLICT, "该主题域已被 " + usedByTables + " 张模型表引用，无法删除");
        }
        subjectAreaMapper.delete(Wrappers.<MdlSubjectAreaEntity>lambdaQuery()
                .eq(MdlSubjectAreaEntity::getTenantId, ctx.tenantId())
                .eq(MdlSubjectAreaEntity::getWorkspaceId, wsId)
                .eq(MdlSubjectAreaEntity::getId, id));
        auditWriter.recordAudit(ctx.tenantId(), wsId, ctx.actorId(), "DELETE_SUBJECT_AREA", "SUBJECT_AREA", String.valueOf(id), null, "DELETED", null);
    }

    @Transactional
    public LayerView createLayer(RequestContext ctx, long workspaceId, String code, String name,
                                 String enforcementLevel, String namingTemplate, boolean requireWordRoot) {
        MdlLayerEntity entity = new MdlLayerEntity();
        entity.setTenantId(ctx.tenantId());
        entity.setWorkspaceId(workspaceId);
        entity.setCode(code.trim().toUpperCase(Locale.ROOT));
        entity.setName(name.trim());
        entity.setEnforcementLevel(enforcementLevel.trim().toUpperCase(Locale.ROOT));
        entity.setNamingTemplate(namingTemplate);
        entity.setRequireWordRoot(requireWordRoot);
        entity.setCreatedBy(ctx.actorId());
        entity.setUpdatedBy(ctx.actorId());
        layerMapper.insert(entity);

        long id = entity.getId();
        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "CREATE_LAYER", "LAYER", String.valueOf(id), null, code.trim(), null);
        return getLayer(ctx.tenantId(), id);
    }

    @Transactional
    public LayerView updateLayer(RequestContext ctx, long id, String name, String enforcementLevel,
                                 String namingTemplate, boolean requireWordRoot) {
        long wsId = ctx.workspaceId();
        int updated = layerMapper.update(null, Wrappers.<MdlLayerEntity>lambdaUpdate()
                .set(MdlLayerEntity::getName, name.trim())
                .set(MdlLayerEntity::getEnforcementLevel, enforcementLevel.trim().toUpperCase(Locale.ROOT))
                .set(MdlLayerEntity::getNamingTemplate, namingTemplate)
                .set(MdlLayerEntity::getRequireWordRoot, requireWordRoot)
                .set(MdlLayerEntity::getUpdatedBy, ctx.actorId())
                .eq(MdlLayerEntity::getTenantId, ctx.tenantId())
                .eq(MdlLayerEntity::getWorkspaceId, wsId)
                .eq(MdlLayerEntity::getId, id));
        if (updated == 0) {
            throw new DomainException(HttpStatus.NOT_FOUND, "数仓分层不存在或不属于当前工作空间: " + id);
        }
        auditWriter.recordAudit(ctx.tenantId(), wsId, ctx.actorId(), "UPDATE_LAYER", "LAYER", String.valueOf(id), null, name.trim() + " / " + enforcementLevel, null);
        return getLayer(ctx.tenantId(), id);
    }

    public List<ModelTableSummary> listModelTables(long tenantId, long workspaceId) {
        return tableMapper.listModelTableRows(tenantId, workspaceId).stream()
                .map(r -> {
                    long id = r.getId();
                    int latestVer = r.getLatestPublishedVersion() == null ? 0 : r.getLatestPublishedVersion();
                    boolean dirty = latestVer <= 0 || hasUnpublishedChanges(tenantId, id, latestVer);
                    return new ModelTableSummary(
                            id, r.getWorkspaceId(), r.getSubjectAreaId(), r.getLayerId(), r.getLayerCode(),
                            r.getEngineType(), r.getLogicalDbName(), r.getTableName(), r.getCnName(),
                            r.getTableType(), latestVer, dirty, r.getStatus());
                })
                .toList();
    }

    public record ModelTableIdentity(
            long id,
            long workspaceId,
            String engineType,
            String logicalDbName,
            String tableName
    ) {}

    public ModelTableIdentity findTableIdentity(long tenantId, long workspaceId, long modelTableId) {
        MdlTableEntity tbl = tableMapper.selectOne(Wrappers.<MdlTableEntity>lambdaQuery()
                .select(MdlTableEntity::getId, MdlTableEntity::getWorkspaceId,
                        MdlTableEntity::getEngineType, MdlTableEntity::getLogicalDbName, MdlTableEntity::getTableName)
                .eq(MdlTableEntity::getTenantId, tenantId)
                .eq(MdlTableEntity::getWorkspaceId, workspaceId)
                .eq(MdlTableEntity::getId, modelTableId)
                .last("LIMIT 1"));
        if (tbl == null) {
            return null;
        }
        return new ModelTableIdentity(tbl.getId(), tbl.getWorkspaceId(), tbl.getEngineType(), tbl.getLogicalDbName(), tbl.getTableName());
    }

    public Map<Long, String> listTableNamesInWorkspace(long tenantId, long workspaceId) {
        List<MdlTableEntity> list = tableMapper.selectList(Wrappers.<MdlTableEntity>lambdaQuery()
                .select(MdlTableEntity::getId, MdlTableEntity::getTableName)
                .eq(MdlTableEntity::getTenantId, tenantId)
                .eq(MdlTableEntity::getWorkspaceId, workspaceId));
        Map<Long, String> map = new HashMap<>(list.size());
        for (MdlTableEntity t : list) {
            map.put(t.getId(), t.getTableName());
        }
        return map;
    }

    public void requireTableInWorkspace(long tenantId, long workspaceId, long modelTableId) {
        Long cnt = tableMapper.selectCount(Wrappers.<MdlTableEntity>lambdaQuery()
                .eq(MdlTableEntity::getTenantId, tenantId)
                .eq(MdlTableEntity::getWorkspaceId, workspaceId)
                .eq(MdlTableEntity::getId, modelTableId));
        if (cnt == null || cnt == 0L) {
            throw new DomainException(HttpStatus.NOT_FOUND, "模型表不存在或不属于当前工作空间");
        }
    }

    public void claimOrVerifyTargetOwner(RequestContext ctx, long physicalInstanceId, String targetKey,
                                         long modelTableId, long environmentId) {
        MdlTableTargetLockEntity existing = targetLockMapper.selectOne(Wrappers.<MdlTableTargetLockEntity>lambdaQuery()
                .eq(MdlTableTargetLockEntity::getTenantId, ctx.tenantId())
                .eq(MdlTableTargetLockEntity::getPhysicalInstanceId, physicalInstanceId)
                .eq(MdlTableTargetLockEntity::getCanonicalTargetKey, targetKey)
                .last("LIMIT 1"));
        if (existing == null) {
            MdlTableTargetLockEntity entity = new MdlTableTargetLockEntity();
            entity.setTenantId(ctx.tenantId());
            entity.setPhysicalInstanceId(physicalInstanceId);
            entity.setCanonicalTargetKey(targetKey);
            entity.setModelTableId(modelTableId);
            entity.setEnvironmentId(environmentId);
            entity.setCreatedBy(ctx.actorId());
            targetLockMapper.insert(entity);
        } else if (!Objects.equals(existing.getModelTableId(), modelTableId)) {
            throw new DomainException(HttpStatus.CONFLICT,
                    "物理目标 [" + targetKey + "] 已被模型表 #" + existing.getModelTableId() + " 独占纳管，禁止重复纳管");
        }
    }

    public List<DataElementColumnUsage> listDraftColumnsByDataElement(long tenantId, long dataElementId) {
        return columnDraftMapper.listDraftColumnsByDataElement(tenantId, dataElementId).stream()
                .map(r -> new DataElementColumnUsage(
                        r.getModelTableId(),
                        r.getTableName(),
                        r.getColName(),
                        r.getDataElementVersion() == null ? 0 : r.getDataElementVersion(),
                        r.getLocalClassificationId()))
                .toList();
    }

    @Transactional
    public void applyLiveReconciliationToDraft(RequestContext ctx, long modelTableId, String liveDbComment,
                                               List<ReconciledColumnDraft> columns) {
        applyLiveReconciliationToDraft(ctx, modelTableId, liveDbComment, columns, null);
    }

    @Transactional
    public void applyLiveReconciliationToDraft(RequestContext ctx, long modelTableId, String liveDbComment,
                                               List<ReconciledColumnDraft> columns, List<ModelIndexInput> indexes) {
        columnDraftMapper.delete(Wrappers.<MdlColumnDraftEntity>lambdaQuery()
                .eq(MdlColumnDraftEntity::getTenantId, ctx.tenantId())
                .eq(MdlColumnDraftEntity::getModelTableId, modelTableId));

        for (ReconciledColumnDraft col : columns) {
            MdlColumnDraftEntity e = new MdlColumnDraftEntity();
            e.setTenantId(ctx.tenantId());
            e.setModelTableId(modelTableId);
            e.setColOrder(col.colOrder());
            e.setColName(col.colName());
            e.setCnName(col.cnName());
            e.setPhysicalType(col.physicalType());
            e.setLengthVal(col.lengthVal());
            e.setScaleVal(col.scaleVal());
            e.setUnsignedFlag(col.unsignedFlag());
            e.setNullable(col.nullable());
            e.setIsPk(col.isPk());
            e.setAutoIncrement(col.autoIncrement());
            e.setDefaultKind(col.defaultKind());
            e.setDefaultValue(col.defaultValue());
            e.setOnUpdateCurrentTs(col.onUpdateCurrentTs());
            e.setBizDescription(col.bizDescription());
            e.setDbComment(col.dbComment());
            e.setDataElementId(col.dataElementId());
            e.setDataElementVersion(col.dataElementVersion());
            e.setLocalClassificationId(col.localClassificationId());
            e.setOverrideReason(col.overrideReason());
            e.setReviewState(col.reviewState());
            columnDraftMapper.insert(e);
        }

        if (indexes != null) {
            replaceDraftIndexes(ctx.tenantId(), modelTableId, indexes);
        }

        tableDraftMapper.updateDraftOnReconcile(ctx.tenantId(), modelTableId, liveDbComment, ctx.actorId());
    }

    public boolean hasUnpublishedChanges(long tenantId, long modelTableId) {
        MdlTableEntity tbl = tableMapper.selectOne(Wrappers.<MdlTableEntity>lambdaQuery()
                .select(MdlTableEntity::getLatestPublishedVersion)
                .eq(MdlTableEntity::getTenantId, tenantId)
                .eq(MdlTableEntity::getId, modelTableId)
                .last("LIMIT 1"));
        int ver = (tbl == null || tbl.getLatestPublishedVersion() == null) ? 0 : tbl.getLatestPublishedVersion();
        return ver <= 0 || hasUnpublishedChanges(tenantId, modelTableId, ver);
    }

    private boolean hasUnpublishedChanges(long tenantId, long modelTableId, int latestPublishedVersion) {
        if (latestPublishedVersion <= 0) return true;
        try {
            ModelDraftView draft = getDraft(tenantId, modelTableId);
            ModelVersionSnapshot prev = getVersion(tenantId, modelTableId, latestPublishedVersion);
            return !isDraftEqualToVersion(draft, prev);
        } catch (Exception ex) {
            return true;
        }
    }

    private boolean isDraftEqualToVersion(ModelDraftView draft, ModelVersionSnapshot prev) {
        if (!Objects.equals(draft.subjectAreaId(), prev.subjectAreaId())) return false;
        if (draft.layerId() != prev.layerId()) return false;
        if (!safe(draft.tableName()).trim().equals(safe(prev.tableName()).trim())) return false;
        if (!safe(draft.cnName()).trim().equals(safe(prev.cnName()).trim())) return false;
        if (!safe(draft.tableType()).equals(safe(prev.tableType()))) return false;
        if (!safe(draft.bizDescription()).equals(safe(prev.bizDescription()))) return false;
        if (!safe(draft.dbComment()).equals(safe(prev.dbComment()))) return false;

        List<ModelColumnInput> aCols = draft.columns();
        List<ModelColumnInput> bCols = prev.columns();
        if (aCols.size() != bCols.size()) return false;
        for (int i = 0; i < aCols.size(); i++) {
            ModelColumnInput a = aCols.get(i);
            ModelColumnInput b = bCols.get(i);
            if (a.colOrder() != b.colOrder()) return false;
            if (!safe(a.colName()).trim().toLowerCase(Locale.ROOT)
                    .equals(safe(b.colName()).trim().toLowerCase(Locale.ROOT))) return false;
            if (!safe(a.cnName()).equals(safe(b.cnName()))) return false;
            if (!safe(a.physicalType()).trim().equalsIgnoreCase(safe(b.physicalType()).trim())) return false;
            if (!Objects.equals(a.lengthVal(), b.lengthVal())) return false;
            if (!Objects.equals(a.scaleVal(), b.scaleVal())) return false;
            if (a.unsignedFlag() != b.unsignedFlag()) return false;
            if ((a.isPk() ? false : a.nullable()) != (b.isPk() ? false : b.nullable())) return false;
            if (a.isPk() != b.isPk()) return false;
            if (a.autoIncrement() != b.autoIncrement()) return false;
            String ak = (a.defaultKind() == null || a.defaultKind().isBlank()) ? "NONE" : a.defaultKind();
            String bk = (b.defaultKind() == null || b.defaultKind().isBlank()) ? "NONE" : b.defaultKind();
            if (!ak.equals(bk)) return false;
            if (!safe(a.defaultValue()).equals(safe(b.defaultValue()))) return false;
            if (a.onUpdateCurrentTs() != b.onUpdateCurrentTs()) return false;
            if (!safe(a.bizDescription()).equals(safe(b.bizDescription()))) return false;
            if (!safe(a.dbComment()).equals(safe(b.dbComment()))) return false;
            if (!Objects.equals(a.dataElementId(), b.dataElementId())) return false;
            if (!Objects.equals(a.dataElementVersion(), b.dataElementVersion())) return false;
            if (!Objects.equals(a.localClassificationId(), b.localClassificationId())) return false;
            if (!safe(a.overrideReason()).equals(safe(b.overrideReason()))) return false;
        }
        return normalizeIndexesForComparison(draft.indexes()).equals(normalizeIndexesForComparison(prev.indexes()));
    }

    public Optional<Long> findTableId(long tenantId, long workspaceId, String engineType, String logicalDbName, String tableName) {
        MdlTableEntity tbl = tableMapper.selectOne(Wrappers.<MdlTableEntity>lambdaQuery()
                .select(MdlTableEntity::getId)
                .eq(MdlTableEntity::getTenantId, tenantId)
                .eq(MdlTableEntity::getWorkspaceId, workspaceId)
                .eq(MdlTableEntity::getEngineType, engineType)
                .eq(MdlTableEntity::getLogicalDbName, logicalDbName.trim())
                .eq(MdlTableEntity::getTableName, tableName.trim())
                .last("LIMIT 1"));
        return tbl == null ? Optional.empty() : Optional.of(tbl.getId());
    }

    @Transactional
    public ModelDraftView createModelTable(RequestContext ctx, long workspaceId, Long subjectAreaId, long layerId,
                                           String logicalDbName, String tableName, String cnName, String tableType,
                                           String bizDescription, String dbComment, List<ModelColumnInput> columns) {
        return createModelTable(ctx, workspaceId, subjectAreaId, layerId, logicalDbName, tableName, cnName,
                tableType, bizDescription, dbComment, columns, List.of());
    }

    @Transactional
    public ModelDraftView createModelTable(RequestContext ctx, long workspaceId, Long subjectAreaId, long layerId,
                                           String logicalDbName, String tableName, String cnName, String tableType,
                                           String bizDescription, String dbComment, List<ModelColumnInput> columns,
                                           List<ModelIndexInput> indexes) {
        LayerView layer = getLayer(ctx.tenantId(), layerId);
        validateColumnsAgainstStandards(ctx.tenantId(), layer, columns);
        List<ModelIndexInput> safeIndexes = validateAndNormalizeIndexes(columns, indexes);

        String normType = (tableType == null || tableType.isBlank()) ? "NORMAL" : tableType;
        MdlTableEntity tbl = new MdlTableEntity();
        tbl.setTenantId(ctx.tenantId());
        tbl.setWorkspaceId(workspaceId);
        tbl.setSubjectAreaId(subjectAreaId);
        tbl.setLayerId(layerId);
        tbl.setEngineType("MYSQL");
        tbl.setLogicalDbName(logicalDbName.trim());
        tbl.setTableName(tableName.trim());
        tbl.setCnName(cnName.trim());
        tbl.setTableType(normType);
        tbl.setLatestPublishedVersion(0);
        tbl.setStatus("ACTIVE");
        tbl.setCreatedBy(ctx.actorId());
        tbl.setUpdatedBy(ctx.actorId());
        tableMapper.insert(tbl);

        long tableId = tbl.getId();
        MdlTableDraftEntity draft = new MdlTableDraftEntity();
        draft.setTenantId(ctx.tenantId());
        draft.setModelTableId(tableId);
        draft.setBaseVersionNo(0);
        draft.setSubjectAreaId(subjectAreaId);
        draft.setLayerId(layerId);
        draft.setTableName(tableName.trim());
        draft.setCnName(cnName.trim());
        draft.setTableType(normType);
        draft.setBizDescription(bizDescription);
        draft.setDbComment(dbComment);
        draft.setDraftSource("USER_EDIT");
        draft.setLockVersion(1);
        draft.setCreatedBy(ctx.actorId());
        draft.setUpdatedBy(ctx.actorId());
        tableDraftMapper.insert(draft);

        replaceDraftColumns(ctx.tenantId(), tableId, columns);
        replaceDraftIndexes(ctx.tenantId(), tableId, safeIndexes);
        return getDraft(ctx.tenantId(), workspaceId, tableId);
    }

    public ModelDraftView getDraft(long tenantId, long modelTableId) {
        return getDraft(tenantId, RoleGuard.DEFAULT_WORKSPACE_ID, modelTableId);
    }

    public ModelDraftView getDraft(long tenantId, long workspaceId, long modelTableId) {
        ModelDraftJoinRow r = tableDraftMapper.selectDraftWithTable(tenantId, workspaceId, modelTableId);
        if (r == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "Model table draft not found: " + modelTableId);
        }
        return new ModelDraftView(
                r.getId(),
                r.getBaseVersionNo() == null ? 0 : r.getBaseVersionNo(),
                r.getSubjectAreaId(),
                r.getLayerId(),
                r.getEngineType(),
                r.getLogicalDbName(),
                r.getTableName(),
                r.getCnName(),
                r.getTableType(),
                r.getBizDescription(),
                r.getDbComment(),
                r.getLockVersion() == null ? 1 : r.getLockVersion(),
                loadDraftColumns(tenantId, modelTableId),
                loadDraftIndexes(tenantId, modelTableId)
        );
    }

    @Transactional
    public ModelDraftView saveDraft(RequestContext ctx, long modelTableId, Long subjectAreaId, long layerId,
                                    String tableName, String cnName, String tableType, String bizDescription,
                                    String dbComment, int expectedLockVersion, List<ModelColumnInput> columns) {
        ModelDraftView existing = getDraft(ctx.tenantId(), ctx.workspaceId(), modelTableId);
        return saveDraft(ctx, modelTableId, subjectAreaId, layerId, tableName, cnName, tableType, bizDescription,
                dbComment, expectedLockVersion, columns, existing.indexes());
    }

    @Transactional
    public ModelDraftView saveDraft(RequestContext ctx, long modelTableId, Long subjectAreaId, long layerId,
                                    String tableName, String cnName, String tableType, String bizDescription,
                                    String dbComment, int expectedLockVersion, List<ModelColumnInput> columns,
                                    List<ModelIndexInput> indexes) {
        // Ensure target table belongs to the active workspace before updating draft
        getDraft(ctx.tenantId(), ctx.workspaceId(), modelTableId);
        LayerView layer = getLayer(ctx.tenantId(), layerId);
        validateColumnsAgainstStandards(ctx.tenantId(), layer, columns);
        List<ModelIndexInput> safeIndexes = validateAndNormalizeIndexes(columns, indexes);

        int updated = tableDraftMapper.updateDraftOptimistic(
                ctx.tenantId(), modelTableId, subjectAreaId, layerId, tableName.trim(), cnName.trim(),
                tableType, bizDescription, dbComment, ctx.actorId(), expectedLockVersion);
        if (updated == 0) {
            throw new DomainException(HttpStatus.CONFLICT, "Model draft modified concurrently or not found");
        }
        replaceDraftColumns(ctx.tenantId(), modelTableId, columns);
        replaceDraftIndexes(ctx.tenantId(), modelTableId, safeIndexes);
        return getDraft(ctx.tenantId(), ctx.workspaceId(), modelTableId);
    }

    @Transactional
    public ModelVersionSnapshot publishVersion(RequestContext ctx, long modelTableId) {
        return publishVersionInternal(ctx, modelTableId, false);
    }

    @Transactional
    public ModelVersionSnapshot publishMetadataOnlyVersion(RequestContext ctx, long modelTableId) {
        return publishVersionInternal(ctx, modelTableId, true);
    }

    private ModelVersionSnapshot publishVersionInternal(RequestContext ctx, long modelTableId, boolean requireMetadataOnly) {
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        ModelDraftView draft = getDraft(ctx.tenantId(), ctx.workspaceId(), modelTableId);
        if (draft.columns().isEmpty()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "Cannot publish a model table with 0 columns");
        }

        LayerView layer = getLayer(ctx.tenantId(), draft.layerId());
        validateColumnsAgainstStandards(ctx.tenantId(), layer, draft.columns());

        Integer latestVer = tableMapper.selectLatestPublishedVersionForUpdate(ctx.tenantId(), modelTableId);
        int prevVer = latestVer == null ? 0 : latestVer;
        int nextVer = prevVer + 1;

        CanonicalTableSchema canonical = toCanonicalSchema(draft.tableName(), draft.dbComment(), draft.columns(), draft.indexes());
        String schemaHash = canonical.computeSchemaHash();

        String changeType = "DDL_CHANGE";
        if (prevVer > 0) {
            ModelVersionSnapshot prev = getVersion(ctx.tenantId(), ctx.workspaceId(), modelTableId, prevVer);
            if (isDraftEqualToVersion(draft, prev)) {
                throw new DomainException(HttpStatus.CONFLICT,
                        "当前草稿与最新定版 v" + prevVer + " 完全一致，无任何变更，无需重复定版");
            }
            if (Objects.equals(prev.canonicalSchemaHash(), schemaHash)
                    && Objects.equals(safe(prev.dbComment()), safe(draft.dbComment()))
                    && !hasColumnDbCommentChange(prev.columns(), draft.columns())) {
                changeType = "METADATA_ONLY";
            }
        }
        if (requireMetadataOnly && (prevVer == 0 || !"METADATA_ONLY".equals(changeType))) {
            throw new DomainException(HttpStatus.CONFLICT,
                    "草稿包含物理结构或物理注释变更，无法作为 METADATA_ONLY 版本自动定版");
        }

        MdlTableVersionEntity verEntity = new MdlTableVersionEntity();
        verEntity.setTenantId(ctx.tenantId());
        verEntity.setModelTableId(modelTableId);
        verEntity.setVersionNo(nextVer);
        verEntity.setChangeType(changeType);
        verEntity.setSubjectAreaId(draft.subjectAreaId());
        verEntity.setLayerId(draft.layerId());
        verEntity.setEngineType(draft.engineType());
        verEntity.setLogicalDbName(draft.logicalDbName());
        verEntity.setTableName(draft.tableName());
        verEntity.setCnName(draft.cnName());
        verEntity.setTableType(draft.tableType());
        verEntity.setBizDescription(draft.bizDescription());
        verEntity.setDbComment(draft.dbComment());
        verEntity.setCanonicalSchemaHash(schemaHash);
        verEntity.setPublishedBy(ctx.actorId());
        tableVersionMapper.insert(verEntity);

        long versionId = verEntity.getId();
        for (ModelColumnInput col : draft.columns()) {
            Long pinnedClassId = null;
            if (col.dataElementId() != null && col.dataElementVersion() != null) {
                DataElementVersionSnapshot deVer = dataElementService.getVersion(ctx.tenantId(), col.dataElementId(), col.dataElementVersion());
                pinnedClassId = deVer.classificationId();
            }
            MdlColumnVersionEntity colVer = new MdlColumnVersionEntity();
            colVer.setTenantId(ctx.tenantId());
            colVer.setModelTableVersionId(versionId);
            colVer.setColOrder(col.colOrder());
            colVer.setColName(col.colName().trim().toLowerCase(Locale.ROOT));
            colVer.setCnName(col.cnName());
            colVer.setPhysicalType(col.physicalType().trim());
            colVer.setLengthVal(col.lengthVal());
            colVer.setScaleVal(col.scaleVal());
            colVer.setUnsignedFlag(col.unsignedFlag());
            colVer.setNullable(!col.isPk() && col.nullable());
            colVer.setIsPk(col.isPk());
            colVer.setAutoIncrement(col.autoIncrement());
            colVer.setDefaultKind((col.defaultKind() == null || col.defaultKind().isBlank()) ? "NONE" : col.defaultKind());
            colVer.setDefaultValue(col.defaultValue());
            colVer.setOnUpdateCurrentTs(col.onUpdateCurrentTs());
            colVer.setBizDescription(col.bizDescription());
            colVer.setDbComment(col.dbComment());
            colVer.setDataElementId(col.dataElementId());
            colVer.setDataElementVersion(col.dataElementVersion());
            colVer.setPinnedClassificationId(pinnedClassId);
            colVer.setLocalClassificationId(col.localClassificationId());
            colVer.setOverrideReason(col.overrideReason());
            columnVersionMapper.insert(colVer);
        }
        int idxOrd = 1;
        for (ModelIndexInput idx : (draft.indexes() == null ? List.<ModelIndexInput>of() : draft.indexes())) {
            MdlIndexVersionEntity idxVer = new MdlIndexVersionEntity();
            idxVer.setTenantId(ctx.tenantId());
            idxVer.setModelTableVersionId(versionId);
            idxVer.setIdxOrder(idx.idxOrder() > 0 ? idx.idxOrder() : idxOrd);
            idxOrd++;
            idxVer.setIndexName(idx.indexName().trim().toLowerCase(Locale.ROOT));
            idxVer.setUniqueFlag(idx.uniqueFlag());
            idxVer.setColumnsJson(writeIndexColumnsJson(idx.columns()));
            idxVer.setComment(idx.comment());
            indexVersionMapper.insert(idxVer);
        }

        tableMapper.update(null, Wrappers.<MdlTableEntity>lambdaUpdate()
                .set(MdlTableEntity::getSubjectAreaId, draft.subjectAreaId())
                .set(MdlTableEntity::getLayerId, draft.layerId())
                .set(MdlTableEntity::getTableName, draft.tableName())
                .set(MdlTableEntity::getCnName, draft.cnName())
                .set(MdlTableEntity::getTableType, draft.tableType())
                .set(MdlTableEntity::getLatestPublishedVersion, nextVer)
                .set(MdlTableEntity::getUpdatedBy, ctx.actorId())
                .eq(MdlTableEntity::getTenantId, ctx.tenantId())
                .eq(MdlTableEntity::getId, modelTableId));

        tableDraftMapper.update(null, Wrappers.<MdlTableDraftEntity>lambdaUpdate()
                .set(MdlTableDraftEntity::getBaseVersionNo, nextVer)
                .eq(MdlTableDraftEntity::getTenantId, ctx.tenantId())
                .eq(MdlTableDraftEntity::getModelTableId, modelTableId));

        ModelVersionSnapshot snapshot = getVersion(ctx.tenantId(), ctx.workspaceId(), modelTableId, nextVer);
        auditWriter.recordAudit(ctx.tenantId(), ctx.workspaceId(), ctx.actorId(), "PUBLISH_MODEL_VERSION", "MODEL_TABLE",
                modelTableId + "@v" + nextVer, null, snapshot, changeType);
        auditWriter.enqueueOutbox(ctx.tenantId(), "MODEL_TABLE", String.valueOf(modelTableId), "MODEL_VERSION_PUBLISHED", snapshot);
        return snapshot;
    }

    public List<ModelVersionSnapshot> listVersions(long tenantId, long modelTableId) {
        return listVersions(tenantId, RoleGuard.DEFAULT_WORKSPACE_ID, modelTableId);
    }

    public List<ModelVersionSnapshot> listVersions(long tenantId, long workspaceId, long modelTableId) {
        List<MdlTableVersionEntity> versions = tableVersionMapper.listVersionsInWorkspace(
                tenantId, workspaceId, modelTableId);
        if (versions.isEmpty()) {
            return List.of();
        }
        List<Long> verIds = versions.stream().map(MdlTableVersionEntity::getId).toList();
        Map<Long, List<ModelColumnInput>> colsByVer = loadVersionColumnsByVersionIds(tenantId, verIds);
        Map<Long, List<ModelIndexInput>> idxsByVer = loadVersionIndexesByVersionIds(tenantId, verIds);
        return versions.stream()
                .map(v -> new ModelVersionSnapshot(
                        v.getId(), v.getModelTableId(), v.getVersionNo(), v.getChangeType(),
                        v.getSubjectAreaId(), v.getLayerId(), v.getEngineType(), v.getLogicalDbName(),
                        v.getTableName(), v.getCnName(), v.getTableType(), v.getBizDescription(),
                        v.getDbComment(), v.getCanonicalSchemaHash(), v.getPublishedBy(), v.getPublishedAt(),
                        colsByVer.getOrDefault(v.getId(), List.of()),
                        idxsByVer.getOrDefault(v.getId(), List.of())))
                .toList();
    }

    public ModelVersionSnapshot getVersion(long tenantId, long modelTableId, int versionNo) {
        return getVersion(tenantId, RoleGuard.DEFAULT_WORKSPACE_ID, modelTableId, versionNo);
    }

    public ModelVersionSnapshot getVersion(long tenantId, long workspaceId, long modelTableId, int versionNo) {
        return listVersions(tenantId, workspaceId, modelTableId).stream()
                .filter(v -> v.versionNo() == versionNo)
                .findFirst()
                .orElseThrow(() -> new DomainException(HttpStatus.NOT_FOUND, "Model version not found: v" + versionNo));
    }

    public record DdlPreviewView(String sourceLabel, String ddlSql) {}

    public DdlPreviewView previewCreateDdl(long tenantId, long modelTableId, Integer versionNo) {
        return previewCreateDdl(tenantId, RoleGuard.DEFAULT_WORKSPACE_ID, modelTableId, versionNo);
    }

    public DdlPreviewView previewCreateDdl(long tenantId, long workspaceId, long modelTableId, Integer versionNo) {
        String logicalDb;
        String tableName;
        String dbComment;
        List<ModelColumnInput> cols;
        List<ModelIndexInput> indexes;
        String label;
        if (versionNo != null && versionNo > 0) {
            ModelVersionSnapshot ver = getVersion(tenantId, workspaceId, modelTableId, versionNo);
            logicalDb = ver.logicalDbName();
            tableName = ver.tableName();
            dbComment = ver.dbComment();
            cols = ver.columns();
            indexes = ver.indexes();
            label = "已定版 v" + versionNo;
        } else {
            ModelDraftView draft = getDraft(tenantId, workspaceId, modelTableId);
            logicalDb = draft.logicalDbName();
            tableName = draft.tableName();
            dbComment = draft.dbComment();
            cols = draft.columns();
            indexes = draft.indexes();
            label = "当前草稿";
        }
        CanonicalTableSchema target = toCanonicalSchema(tableName, dbComment, cols, indexes);
        var plan = mysql8Dialect.planDiff(logicalDb, null, target);
        String ddl = plan.statements().stream()
                .map(s -> s.ddlSql())
                .reduce((a, b) -> a + "\n\n" + b)
                .orElse("");
        return new DdlPreviewView(label, ddl);
    }

    public CanonicalTableSchema toCanonicalSchema(String tableName, String dbComment, List<ModelColumnInput> cols) {
        return toCanonicalSchema(tableName, dbComment, cols, List.of());
    }

    public CanonicalTableSchema toCanonicalSchema(
            String tableName, String dbComment, List<ModelColumnInput> cols, List<ModelIndexInput> indexes
    ) {
        List<CanonicalColumn> canonicalCols = new ArrayList<>();
        List<String> pkCols = new ArrayList<>();
        int pos = 1;
        for (ModelColumnInput c : cols) {
            String rawType = buildRawMysqlType(c);
            StringBuilder extra = new StringBuilder();
            if (c.autoIncrement()) extra.append("AUTO_INCREMENT ");
            if (c.onUpdateCurrentTs()) extra.append("ON UPDATE CURRENT_TIMESTAMP ");
            if ("EXPRESSION".equalsIgnoreCase(c.defaultKind())) extra.append("DEFAULT_GENERATED ");

            String rawDef = "NONE".equalsIgnoreCase(c.defaultKind()) ? null : c.defaultValue();
            CanonicalColumn cc = mysql8Dialect.canonicalizeRawColumn(
                    c.colName(), rawType, !c.isPk() && c.nullable(), rawDef, extra.toString(),
                    null, null, "utf8mb4", "utf8mb4_0900_ai_ci", c.dbComment(), pos++
            );
            canonicalCols.add(cc);
            if (c.isPk()) {
                pkCols.add(cc.normalizedName());
            }
        }
        List<CanonicalIndex> canonicalIndexes = new ArrayList<>();
        if (indexes != null) {
            for (ModelIndexInput idx : indexes) {
                List<IndexColumn> idxCols = (idx.columns() == null ? List.<ModelIndexColumnInput>of() : idx.columns())
                        .stream()
                        .map(ic -> new IndexColumn(ic.colName().trim().toLowerCase(Locale.ROOT), ic.prefixLength()))
                        .toList();
                canonicalIndexes.add(new CanonicalIndex(
                        idx.indexName().trim().toLowerCase(Locale.ROOT), idx.uniqueFlag(), idxCols));
            }
        }
        return new CanonicalTableSchema(
                tableName, "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", safe(dbComment),
                canonicalCols, pkCols, canonicalIndexes, null, null
        );
    }

    private void validateColumnsAgainstStandards(long tenantId, LayerView layer, List<ModelColumnInput> columns) {
        boolean strict = "STRICT".equalsIgnoreCase(layer.enforcementLevel());
        for (ModelColumnInput col : columns) {
            if ("LITERAL".equalsIgnoreCase(col.defaultKind())
                    && col.defaultValue() != null && !col.defaultValue().isEmpty()
                    && Mysql8Dialect.isNoLiteralDefaultType(col.physicalType())) {
                throw new DomainException(HttpStatus.BAD_REQUEST,
                        "MySQL 8.0 不支持为 " + col.physicalType() + " 字段 `" + col.colName() + "` 设置字面量默认值");
            }
            boolean hasId = col.dataElementId() != null;
            boolean hasVer = col.dataElementVersion() != null;
            if (hasId != hasVer) {
                throw new DomainException(HttpStatus.BAD_REQUEST,
                        "字段 " + col.colName() + " 绑定数据元时必须同时指定 dataElementId 和已发布的 dataElementVersion");
            }
            if (!hasId) {
                continue;
            }
            DataElementVersionSnapshot de = dataElementService.getVersion(tenantId, col.dataElementId(), col.dataElementVersion());
            if (!strict) {
                continue;
            }

            // Enforce canonical physical type family & effective length/precision match on STRICT layers
            String expectedCanonical = mysql8Dialect.mapLogicalTypeToCanonical(de.logicalType(), de.lengthVal(), de.scaleVal());
            String expectedBase = extractBaseType(expectedCanonical);
            String rawActualType = buildRawMysqlType(col);
            String actualBase = extractBaseType(rawActualType);
            if (!expectedBase.equalsIgnoreCase(actualBase)) {
                throw new DomainException(HttpStatus.BAD_REQUEST,
                        "强约束分层 [" + layer.code() + "] 字段 " + col.colName()
                                + " 物理类型 [" + actualBase + "] 与数据元标准映射类型 [" + expectedBase + "] 不一致");
            }

            // Parse effective (length, scale) from the FINAL DDL type so embedded parentheses like varchar(1) cannot bypass checks
            int[] effectiveArgs = parseEffectiveTypeArgs(rawActualType, col.lengthVal(), col.scaleVal());
            Integer effLen = effectiveArgs[0] >= 0 ? effectiveArgs[0] : null;
            Integer effScale = effectiveArgs[1] >= 0 ? effectiveArgs[1] : null;

            // Reject contradictory embedded length inside physicalType vs separate lengthVal
            if (col.physicalType().contains("(") && !"tinyint(1)".equalsIgnoreCase(col.physicalType().trim())
                    && col.lengthVal() != null && effLen != null && !Objects.equals(effLen, col.lengthVal())) {
                throw new DomainException(HttpStatus.BAD_REQUEST,
                        "字段 " + col.colName() + " 的物理类型声明 [" + col.physicalType()
                                + "] 与长度参数 (" + col.lengthVal() + ") 冲突，请统一参数");
            }

            // DECIMAL precision/scale AND integer-digit capacity check
            if ("decimal".equalsIgnoreCase(expectedBase)) {
                int deP = de.lengthVal() == null ? 10 : de.lengthVal();
                int deS = de.scaleVal() == null ? 0 : de.scaleVal();
                int colP = effLen == null ? 10 : effLen;
                int colS = effScale == null ? 0 : effScale;
                int deIntDigits = deP - deS;
                int colIntDigits = colP - colS;
                if (colP < deP || colS < deS || colIntDigits < deIntDigits) {
                    throw new DomainException(HttpStatus.BAD_REQUEST,
                            "强约束分层 [" + layer.code() + "] 字段 " + col.colName()
                                    + " DECIMAL(" + colP + "," + colS + ") 缩窄了数据元标准 DECIMAL(" + deP + "," + deS + ") 的整数或小数位容量");
                }
                if ((colP > deP || colS > deS) && (col.overrideReason() == null || col.overrideReason().isBlank())) {
                    throw new DomainException(HttpStatus.BAD_REQUEST,
                            "字段 " + col.colName() + " 放宽了数据元精度，强约束分层必须填写豁免原因");
                }
            } else if (de.lengthVal() != null && effLen != null) {
                if (effLen < de.lengthVal()) {
                    throw new DomainException(HttpStatus.BAD_REQUEST,
                            "强约束分层 [" + layer.code() + "] 禁止将字段 " + col.colName()
                                    + " 长度缩窄于数据元标准 (" + effLen + " < " + de.lengthVal() + ")");
                }
                if (effLen > de.lengthVal()
                        && (col.overrideReason() == null || col.overrideReason().isBlank())) {
                    throw new DomainException(HttpStatus.BAD_REQUEST,
                            "字段 " + col.colName() + " 放宽了数据元长度 (" + de.lengthVal() + " -> " + effLen + ")，强约束分层必须填写豁免原因");
                }
            }
        }
    }

    /**
     * Modeling-owned entrypoint for applying a safe Data Element upgrade to ONLY the explicitly approved
     * columns on a model table draft. Never touches breaking sibling columns and never shrinks widened lengths.
     */
    @Transactional
    public boolean applyStandardUpgradeToDraft(RequestContext ctx, long modelTableId, long dataElementId,
                                               Set<String> allowedColNames, int newVersionNo,
                                               Integer newLengthVal, Integer newScaleVal) {
        if (allowedColNames == null || allowedColNames.isEmpty()) {
            return false;
        }
        Map<String, Boolean> colMode = new LinkedHashMap<>();
        for (String name : allowedColNames) {
            if (name != null) {
                colMode.put(name, Boolean.FALSE);
            }
        }
        return applyStandardUpgradeToDraft(ctx, modelTableId, dataElementId, colMode, newVersionNo, newLengthVal, newScaleVal);
    }

    /**
     * Applies a safe data-element version upgrade ONLY to the explicitly approved (non-breaking)
     * columns on a model table draft. Columns marked {@code metadataOnly = true} update ONLY
     * {@code dataElementVersion} and never mutate physical type/length/scale.
     */
    @Transactional
    public boolean applyStandardUpgradeToDraft(RequestContext ctx, long modelTableId, long dataElementId,
                                               Map<String, Boolean> allowedColMetadataOnly, int newVersionNo,
                                               Integer newLengthVal, Integer newScaleVal) {
        if (allowedColMetadataOnly == null || allowedColMetadataOnly.isEmpty()) {
            return false;
        }
        Map<String, Boolean> normalizedAllowed = new HashMap<>();
        for (Map.Entry<String, Boolean> e : allowedColMetadataOnly.entrySet()) {
            if (e.getKey() != null) {
                normalizedAllowed.put(e.getKey().trim().toLowerCase(Locale.ROOT), Boolean.TRUE.equals(e.getValue()));
            }
        }
        ModelDraftView draft = getDraft(ctx.tenantId(), modelTableId);
        boolean modified = false;
        List<ModelColumnInput> nextCols = new ArrayList<>();
        for (ModelColumnInput col : draft.columns()) {
            String colNorm = col.colName() == null ? "" : col.colName().trim().toLowerCase(Locale.ROOT);
            if (normalizedAllowed.containsKey(colNorm)
                    && Objects.equals(col.dataElementId(), dataElementId)
                    && (col.dataElementVersion() == null || col.dataElementVersion() < newVersionNo)) {
                boolean metadataOnly = Boolean.TRUE.equals(normalizedAllowed.get(colNorm));
                String physicalType = col.physicalType();
                Integer safeLen = col.lengthVal();
                Integer safeScale = col.scaleVal();
                if (!metadataOnly) {
                    // Never silently shrink a column that already had a wider override (e.g. 200 vs new 150)
                    if (newLengthVal != null && (safeLen == null || newLengthVal > safeLen)) {
                        safeLen = newLengthVal;
                    }
                    if (newScaleVal != null && (safeScale == null || newScaleVal > safeScale)) {
                        safeScale = newScaleVal;
                    }
                    String rawType = buildRawMysqlType(col);
                    String baseType = extractBaseType(rawType);
                    if ("decimal".equals(baseType) || "numeric".equals(baseType)) {
                        int[] args = parseEffectiveTypeArgs(rawType, col.lengthVal(), col.scaleVal());
                        int oldPrecision = args[0] < 0 ? 10 : args[0];
                        int oldScale = Math.max(0, args[1]);
                        int targetScale = newScaleVal == null ? 0 : newScaleVal;
                        int targetPrecision = newLengthVal == null ? 10 : newLengthVal;
                        safeScale = Math.max(oldScale, targetScale);
                        long precision = (long) Math.max(oldPrecision - oldScale, targetPrecision - targetScale) + safeScale;
                        if (precision > 65 || safeScale > 30) {
                            throw new DomainException(HttpStatus.CONFLICT, "字段 " + col.colName()
                                    + " 保留现有整数与小数容量会超出 MySQL DECIMAL 上限，请人工调整");
                        }
                        safeLen = (int) precision;
                        if (physicalType.contains("(") || "numeric".equals(baseType)) {
                            physicalType = physicalType.replaceFirst("\\([^)]*\\)", "");
                            physicalType = physicalType.replaceFirst("(?i)^(decimal|numeric)", "$1(" + safeLen + "," + safeScale + ")");
                        }
                    } else if (safeLen != null && Set.of("varchar", "char", "varbinary", "binary", "datetime", "timestamp").contains(baseType)) {
                        int[] args = parseEffectiveTypeArgs(rawType, col.lengthVal(), col.scaleVal());
                        if (args[0] > safeLen) {
                            safeLen = args[0];
                        }
                        if (physicalType.contains("(")) {
                            physicalType = physicalType.replaceFirst("\\([^)]*\\)", "(" + safeLen + ")");
                        }
                    }
                }
                nextCols.add(new ModelColumnInput(
                        col.colOrder(), col.colName(), col.cnName(), physicalType, safeLen, safeScale,
                        col.unsignedFlag(), col.nullable(), col.isPk(), col.autoIncrement(), col.defaultKind(),
                        col.defaultValue(), col.onUpdateCurrentTs(), col.bizDescription(), col.dbComment(),
                        col.dataElementId(), newVersionNo, col.localClassificationId(), col.overrideReason()
                ));
                modified = true;
            } else {
                nextCols.add(col);
            }
        }
        if (!modified) {
            return false;
        }
        saveDraft(ctx, modelTableId, draft.subjectAreaId(), draft.layerId(), draft.tableName(), draft.cnName(),
                draft.tableType(), draft.bizDescription(), draft.dbComment(), draft.lockVersion(), nextCols);
        tableDraftMapper.update(null, Wrappers.<MdlTableDraftEntity>lambdaUpdate()
                .set(MdlTableDraftEntity::getDraftSource, "STD_UPGRADE")
                .eq(MdlTableDraftEntity::getTenantId, ctx.tenantId())
                .eq(MdlTableDraftEntity::getModelTableId, modelTableId));
        return true;
    }

    private int[] parseEffectiveTypeArgs(String rawMysqlType, Integer fallbackLen, Integer fallbackScale) {
        String s = rawMysqlType.trim().toLowerCase(Locale.ROOT).replace(" unsigned", "");
        int open = s.indexOf('(');
        int close = s.indexOf(')');
        if (open > 0 && close > open) {
            String inside = s.substring(open + 1, close).trim();
            String[] parts = inside.split(",");
            try {
                int p = Integer.parseInt(parts[0].trim());
                int sc = parts.length > 1 ? Integer.parseInt(parts[1].trim()) : -1;
                return new int[]{p, sc};
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        return new int[]{fallbackLen != null ? fallbackLen : -1, fallbackScale != null ? fallbackScale : -1};
    }

    private String extractBaseType(String typeStr) {
        String s = typeStr.trim().toLowerCase(Locale.ROOT).replace(" unsigned", "");
        if ("tinyint(1)".equals(s)) return "tinyint(1)";
        int paren = s.indexOf('(');
        return paren > 0 ? s.substring(0, paren) : s;
    }

    private String buildRawMysqlType(ModelColumnInput c) {
        String pt = c.physicalType().trim().toLowerCase(Locale.ROOT);
        String base = pt;
        if (!pt.contains("(")) {
            if (pt.equals("varchar") || pt.equals("varbinary")) {
                base = pt + "(" + (c.lengthVal() != null ? c.lengthVal() : 255) + ")";
            } else if (pt.equals("decimal")) {
                base = "decimal(" + (c.lengthVal() != null ? c.lengthVal() : 10) + "," + (c.scaleVal() != null ? c.scaleVal() : 0) + ")";
            } else if ((pt.equals("datetime") || pt.equals("timestamp")) && c.lengthVal() != null && c.lengthVal() > 0) {
                base = pt + "(" + c.lengthVal() + ")";
            }
        }
        return c.unsignedFlag() ? base + " unsigned" : base;
    }

    private void replaceDraftColumns(long tenantId, long modelTableId, List<ModelColumnInput> columns) {
        columnDraftMapper.delete(Wrappers.<MdlColumnDraftEntity>lambdaQuery()
                .eq(MdlColumnDraftEntity::getTenantId, tenantId)
                .eq(MdlColumnDraftEntity::getModelTableId, modelTableId));
        int order = 1;
        for (ModelColumnInput col : columns) {
            int colOrder = col.colOrder() > 0 ? col.colOrder() : order;
            order++;
            MdlColumnDraftEntity e = new MdlColumnDraftEntity();
            e.setTenantId(tenantId);
            e.setModelTableId(modelTableId);
            e.setColOrder(colOrder);
            e.setColName(col.colName().trim().toLowerCase(Locale.ROOT));
            e.setCnName(col.cnName());
            e.setPhysicalType(col.physicalType().trim());
            e.setLengthVal(col.lengthVal());
            e.setScaleVal(col.scaleVal());
            e.setUnsignedFlag(col.unsignedFlag());
            e.setNullable(!col.isPk() && col.nullable());
            e.setIsPk(col.isPk());
            e.setAutoIncrement(col.autoIncrement());
            e.setDefaultKind((col.defaultKind() == null || col.defaultKind().isBlank()) ? "NONE" : col.defaultKind());
            e.setDefaultValue(col.defaultValue());
            e.setOnUpdateCurrentTs(col.onUpdateCurrentTs());
            e.setBizDescription(col.bizDescription());
            e.setDbComment(col.dbComment());
            e.setDataElementId(col.dataElementId());
            e.setDataElementVersion(col.dataElementVersion());
            e.setLocalClassificationId(col.localClassificationId());
            e.setOverrideReason(col.overrideReason());
            columnDraftMapper.insert(e);
        }
    }

    private List<ModelColumnInput> loadDraftColumns(long tenantId, long modelTableId) {
        return columnDraftMapper.selectList(Wrappers.<MdlColumnDraftEntity>lambdaQuery()
                .eq(MdlColumnDraftEntity::getTenantId, tenantId)
                .eq(MdlColumnDraftEntity::getModelTableId, modelTableId)
                .orderByAsc(MdlColumnDraftEntity::getColOrder))
                .stream()
                .map(this::toColumnInput)
                .toList();
    }

    private Map<Long, List<ModelColumnInput>> loadVersionColumnsByVersionIds(long tenantId, Collection<Long> versionIds) {
        if (versionIds == null || versionIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, List<ModelColumnInput>> byVer = new HashMap<>();
        for (MdlColumnVersionEntity e : columnVersionMapper.selectList(Wrappers.<MdlColumnVersionEntity>lambdaQuery()
                .eq(MdlColumnVersionEntity::getTenantId, tenantId)
                .in(MdlColumnVersionEntity::getModelTableVersionId, versionIds)
                .orderByAsc(MdlColumnVersionEntity::getModelTableVersionId)
                .orderByAsc(MdlColumnVersionEntity::getColOrder))) {
            byVer.computeIfAbsent(e.getModelTableVersionId(), k -> new ArrayList<>()).add(toColumnInput(e));
        }
        return byVer;
    }

    private List<ModelIndexInput> loadDraftIndexes(long tenantId, long modelTableId) {
        return indexDraftMapper.selectList(Wrappers.<MdlIndexDraftEntity>lambdaQuery()
                .eq(MdlIndexDraftEntity::getTenantId, tenantId)
                .eq(MdlIndexDraftEntity::getModelTableId, modelTableId)
                .orderByAsc(MdlIndexDraftEntity::getIdxOrder)
                .orderByAsc(MdlIndexDraftEntity::getIndexName))
                .stream()
                .map(e -> new ModelIndexInput(
                        e.getIdxOrder() == null ? 1 : e.getIdxOrder(),
                        e.getIndexName(),
                        Boolean.TRUE.equals(e.getUniqueFlag()),
                        readIndexColumnsJson(e.getColumnsJson()),
                        safe(e.getComment())))
                .toList();
    }

    private Map<Long, List<ModelIndexInput>> loadVersionIndexesByVersionIds(long tenantId, Collection<Long> versionIds) {
        if (versionIds == null || versionIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, List<ModelIndexInput>> byVer = new HashMap<>();
        for (MdlIndexVersionEntity e : indexVersionMapper.selectList(Wrappers.<MdlIndexVersionEntity>lambdaQuery()
                .eq(MdlIndexVersionEntity::getTenantId, tenantId)
                .in(MdlIndexVersionEntity::getModelTableVersionId, versionIds)
                .orderByAsc(MdlIndexVersionEntity::getModelTableVersionId)
                .orderByAsc(MdlIndexVersionEntity::getIdxOrder)
                .orderByAsc(MdlIndexVersionEntity::getIndexName))) {
            byVer.computeIfAbsent(e.getModelTableVersionId(), k -> new ArrayList<>())
                    .add(new ModelIndexInput(
                            e.getIdxOrder() == null ? 1 : e.getIdxOrder(),
                            e.getIndexName(),
                            Boolean.TRUE.equals(e.getUniqueFlag()),
                            readIndexColumnsJson(e.getColumnsJson()),
                            safe(e.getComment())));
        }
        return byVer;
    }

    private void replaceDraftIndexes(long tenantId, long modelTableId, List<ModelIndexInput> indexes) {
        indexDraftMapper.delete(Wrappers.<MdlIndexDraftEntity>lambdaQuery()
                .eq(MdlIndexDraftEntity::getTenantId, tenantId)
                .eq(MdlIndexDraftEntity::getModelTableId, modelTableId));
        if (indexes == null || indexes.isEmpty()) {
            return;
        }
        int order = 1;
        for (ModelIndexInput idx : indexes) {
            MdlIndexDraftEntity e = new MdlIndexDraftEntity();
            e.setTenantId(tenantId);
            e.setModelTableId(modelTableId);
            e.setIdxOrder(idx.idxOrder() > 0 ? idx.idxOrder() : order);
            order++;
            e.setIndexName(idx.indexName().trim().toLowerCase(Locale.ROOT));
            e.setUniqueFlag(idx.uniqueFlag());
            e.setColumnsJson(writeIndexColumnsJson(idx.columns()));
            e.setComment(idx.comment());
            indexDraftMapper.insert(e);
        }
    }

    private List<ModelIndexInput> validateAndNormalizeIndexes(List<ModelColumnInput> columns, List<ModelIndexInput> indexes) {
        if (indexes == null || indexes.isEmpty()) {
            return List.of();
        }
        Set<String> validCols = new HashSet<>();
        for (ModelColumnInput c : columns) {
            if (c.colName() != null && !c.colName().isBlank()) {
                validCols.add(c.colName().trim().toLowerCase(Locale.ROOT));
            }
        }
        Set<String> seenNames = new HashSet<>();
        List<ModelIndexInput> normalized = new ArrayList<>(indexes.size());
        int order = 1;
        for (ModelIndexInput idx : indexes) {
            if (idx == null || idx.indexName() == null || idx.indexName().isBlank()) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "二级索引名称不能为空");
            }
            String normName = idx.indexName().trim().toLowerCase(Locale.ROOT);
            if ("primary".equals(normName)) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "二级索引名称不能使用保留字 primary");
            }
            if (!normName.matches("^[a-z_][a-z0-9_]{0,63}$")) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "无效的索引名称 [" + idx.indexName() + "]，须以字母或下划线开头且不超过 64 字符");
            }
            if (!seenNames.add(normName)) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "索引名称重复：" + normName);
            }
            if (idx.columns() == null || idx.columns().isEmpty()) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "索引 [" + normName + "] 必须至少包含一个索引列");
            }
            Set<String> seenIdxCols = new HashSet<>();
            List<ModelIndexColumnInput> normCols = new ArrayList<>(idx.columns().size());
            for (ModelIndexColumnInput ic : idx.columns()) {
                if (ic == null || ic.colName() == null || ic.colName().isBlank()) {
                    throw new DomainException(HttpStatus.BAD_REQUEST, "索引 [" + normName + "] 存在空列名");
                }
                String normCol = ic.colName().trim().toLowerCase(Locale.ROOT);
                if (!validCols.contains(normCol)) {
                    throw new DomainException(HttpStatus.BAD_REQUEST, "索引 [" + normName + "] 引用了不存在的字段：" + normCol);
                }
                if (!seenIdxCols.add(normCol)) {
                    throw new DomainException(HttpStatus.BAD_REQUEST, "索引 [" + normName + "] 中存在重复字段：" + normCol);
                }
                if (ic.prefixLength() != null && ic.prefixLength() <= 0) {
                    throw new DomainException(HttpStatus.BAD_REQUEST, "索引 [" + normName + "] 字段 " + normCol + " 的前缀长度必须为正整数");
                }
                normCols.add(new ModelIndexColumnInput(normCol, ic.prefixLength()));
            }
            normalized.add(new ModelIndexInput(order++, normName, idx.uniqueFlag(), normCols, safe(idx.comment())));
        }
        return normalized;
    }

    private List<String> normalizeIndexesForComparison(List<ModelIndexInput> indexes) {
        if (indexes == null || indexes.isEmpty()) {
            return List.of();
        }
        return indexes.stream()
                .map(idx -> {
                    String name = safe(idx.indexName()).trim().toLowerCase(Locale.ROOT);
                    String cols = (idx.columns() == null ? List.<ModelIndexColumnInput>of() : idx.columns())
                            .stream()
                            .map(c -> safe(c.colName()).trim().toLowerCase(Locale.ROOT)
                                    + (c.prefixLength() == null ? "" : "(" + c.prefixLength() + ")"))
                            .reduce((a, b) -> a + "," + b).orElse("");
                    return name + "|" + idx.uniqueFlag() + "|" + cols + "|" + safe(idx.comment());
                })
                .sorted()
                .toList();
    }

    private String writeIndexColumnsJson(List<ModelIndexColumnInput> cols) {
        try {
            return objectMapper.writeValueAsString(cols == null ? List.of() : cols);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize index columns", e);
        }
    }

    private List<ModelIndexColumnInput> readIndexColumnsJson(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            log.warn("Failed to deserialize index columns JSON: {}", json, e);
            return List.of();
        }
    }

    private ModelColumnInput toColumnInput(MdlColumnDraftEntity e) {
        return new ModelColumnInput(
                e.getColOrder(), e.getColName(), e.getCnName(), e.getPhysicalType(),
                e.getLengthVal(), e.getScaleVal(), Boolean.TRUE.equals(e.getUnsignedFlag()),
                Boolean.TRUE.equals(e.getNullable()), Boolean.TRUE.equals(e.getIsPk()),
                Boolean.TRUE.equals(e.getAutoIncrement()), e.getDefaultKind(), e.getDefaultValue(),
                Boolean.TRUE.equals(e.getOnUpdateCurrentTs()), e.getBizDescription(), e.getDbComment(),
                e.getDataElementId(), e.getDataElementVersion(), e.getLocalClassificationId(), e.getOverrideReason()
        );
    }

    private ModelColumnInput toColumnInput(MdlColumnVersionEntity e) {
        return new ModelColumnInput(
                e.getColOrder(), e.getColName(), e.getCnName(), e.getPhysicalType(),
                e.getLengthVal(), e.getScaleVal(), Boolean.TRUE.equals(e.getUnsignedFlag()),
                Boolean.TRUE.equals(e.getNullable()), Boolean.TRUE.equals(e.getIsPk()),
                Boolean.TRUE.equals(e.getAutoIncrement()), e.getDefaultKind(), e.getDefaultValue(),
                Boolean.TRUE.equals(e.getOnUpdateCurrentTs()), e.getBizDescription(), e.getDbComment(),
                e.getDataElementId(), e.getDataElementVersion(), e.getLocalClassificationId(), e.getOverrideReason()
        );
    }

    public LayerView getLayer(long tenantId, long layerId) {
        MdlLayerEntity e = layerMapper.selectOne(Wrappers.<MdlLayerEntity>lambdaQuery()
                .eq(MdlLayerEntity::getTenantId, tenantId)
                .eq(MdlLayerEntity::getId, layerId)
                .last("LIMIT 1"));
        if (e == null) throw new DomainException(HttpStatus.NOT_FOUND, "Layer not found: " + layerId);
        return toLayerView(e);
    }

    private LayerView toLayerView(MdlLayerEntity e) {
        return new LayerView(
                e.getId(), e.getCode(), e.getName(), e.getEnforcementLevel(),
                e.getNamingTemplate(), Boolean.TRUE.equals(e.getRequireWordRoot())
        );
    }

    private static boolean hasColumnDbCommentChange(List<ModelColumnInput> prevCols, List<ModelColumnInput> draftCols) {
        if (prevCols.size() != draftCols.size()) {
            return true;
        }
        Map<String, String> prevComments = new HashMap<>(prevCols.size());
        for (ModelColumnInput c : prevCols) {
            prevComments.put(safe(c.colName()).trim().toLowerCase(Locale.ROOT), safe(c.dbComment()));
        }
        for (ModelColumnInput c : draftCols) {
            String key = safe(c.colName()).trim().toLowerCase(Locale.ROOT);
            if (!prevComments.containsKey(key) || !Objects.equals(prevComments.get(key), safe(c.dbComment()))) {
                return true;
            }
        }
        return false;
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
