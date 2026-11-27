package com.datamodeling.modeling.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.engine.mysql.Mysql8Dialect;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector.IntrospectResult;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector.PhysicalTableSummary;
import com.datamodeling.engine.spi.CanonicalTableSchema;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalColumn;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalIndex;
import com.datamodeling.engine.spi.EngineDialect.IntrospectState;
import com.datamodeling.iam.service.EnvironmentService;
import com.datamodeling.iam.service.EnvironmentService.DatasourceWithSecret;
import com.datamodeling.modeling.mapper.MdlTableMapper;
import com.datamodeling.modeling.mapper.MdlTableRelationMapper;
import com.datamodeling.modeling.mapper.MdlTableRelationMapper.TableRelationJoinRow;
import com.datamodeling.modeling.mapper.MdlTableTargetLockMapper;
import com.datamodeling.modeling.model.entity.MdlTableEntity;
import com.datamodeling.modeling.model.entity.MdlTableRelationEntity;
import com.datamodeling.modeling.model.entity.MdlTableTargetLockEntity;
import com.datamodeling.modeling.service.ModelingService.ModelColumnInput;
import com.datamodeling.modeling.service.ModelingService.ModelDraftView;
import com.datamodeling.modeling.service.ModelingService.ModelIndexColumnInput;
import com.datamodeling.modeling.service.ModelingService.ModelIndexInput;
import com.datamodeling.standards.domain.StandardModels.DataElementSummary;
import com.datamodeling.standards.service.DataElementService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
public class ReverseAndRelationService {

    private final MdlTableMapper tableMapper;
    private final MdlTableTargetLockMapper targetLockMapper;
    private final MdlTableRelationMapper relationMapper;
    private final EnvironmentService envService;
    private final Mysql8JdbcIntrospector introspector;
    private final Mysql8Dialect mysql8Dialect;
    private final ModelingService modelingService;
    private final DataElementService dataElementService;
    private final AuditAndOutboxWriter auditWriter;

    public ReverseAndRelationService(
            MdlTableMapper tableMapper,
            MdlTableTargetLockMapper targetLockMapper,
            MdlTableRelationMapper relationMapper,
            EnvironmentService envService,
            Mysql8JdbcIntrospector introspector,
            Mysql8Dialect mysql8Dialect,
            ModelingService modelingService,
            DataElementService dataElementService,
            AuditAndOutboxWriter auditWriter
    ) {
        this.tableMapper = tableMapper;
        this.targetLockMapper = targetLockMapper;
        this.relationMapper = relationMapper;
        this.envService = envService;
        this.introspector = introspector;
        this.mysql8Dialect = mysql8Dialect;
        this.modelingService = modelingService;
        this.dataElementService = dataElementService;
        this.auditWriter = auditWriter;
    }

    public record CandidateTableView(
            String tableName,
            String engine,
            String tableComment,
            Long tableRows,
            boolean alreadyManaged,
            Long managedModelTableId
    ) {}

    public record ReverseIngestResult(
            ModelDraftView draft,
            int totalColumns,
            int autoMatchedDataElements
    ) {}

    public record TableRelationView(
            long id,
            long sourceTableId,
            String sourceTableName,
            String sourceColName,
            long targetTableId,
            String targetTableName,
            String targetColName,
            String relationType
    ) {}

    public List<CandidateTableView> listCandidateTables(long tenantId, long datasourceId, String physicalSchema) {
        return listCandidateTables(tenantId, RoleGuard.DEFAULT_WORKSPACE_ID, datasourceId, physicalSchema);
    }

    public List<CandidateTableView> listCandidateTables(long tenantId, long workspaceId, long datasourceId, String physicalSchema) {
        DatasourceWithSecret ds = envService.loadDatasourceSecret(tenantId, workspaceId, datasourceId);
        List<PhysicalTableSummary> liveTables = introspector.listTablesInSchema(
                ds.host(), ds.port(), ds.username(), ds.password(), physicalSchema.trim());

        Map<String, Long> ownedTargets = new HashMap<>();
        List<MdlTableTargetLockEntity> locks = targetLockMapper.selectList(Wrappers.<MdlTableTargetLockEntity>lambdaQuery()
                .select(MdlTableTargetLockEntity::getCanonicalTargetKey, MdlTableTargetLockEntity::getModelTableId)
                .eq(MdlTableTargetLockEntity::getTenantId, tenantId)
                .eq(MdlTableTargetLockEntity::getPhysicalInstanceId, ds.physicalInstanceId()));
        for (MdlTableTargetLockEntity lock : locks) {
            ownedTargets.put(lock.getCanonicalTargetKey(), lock.getModelTableId());
        }

        return liveTables.stream().map(t -> {
            String key = mysql8Dialect.normalizeTargetKey(physicalSchema.trim(), null, t.tableName(), ds.caseSensitivityMode());
            Long ownerId = ownedTargets.get(key);
            return new CandidateTableView(t.tableName(), t.engine(), t.tableComment(), t.tableRows(), ownerId != null, ownerId);
        }).toList();
    }

    @Transactional
    public ReverseIngestResult reverseIngestTable(
            RequestContext ctx, long workspaceId, long datasourceId, long environmentId,
            String physicalSchema, String tableName, long layerId, Long subjectAreaId, String logicalDbName
    ) {
        envService.getEnvironment(ctx.tenantId(), workspaceId, environmentId);
        DatasourceWithSecret ds = envService.loadDatasourceSecret(ctx.tenantId(), workspaceId, datasourceId);
        String targetKey = mysql8Dialect.normalizeTargetKey(physicalSchema.trim(), null, tableName.trim(), ds.caseSensitivityMode());

        // Single-owner check
        MdlTableTargetLockEntity existingOwner = targetLockMapper.selectOne(Wrappers.<MdlTableTargetLockEntity>lambdaQuery()
                .select(MdlTableTargetLockEntity::getModelTableId)
                .eq(MdlTableTargetLockEntity::getTenantId, ctx.tenantId())
                .eq(MdlTableTargetLockEntity::getPhysicalInstanceId, ds.physicalInstanceId())
                .eq(MdlTableTargetLockEntity::getCanonicalTargetKey, targetKey)
                .last("LIMIT 1"));
        if (existingOwner != null) {
            throw new DomainException(HttpStatus.CONFLICT,
                    "物理表 [" + targetKey + "] 已被模型表 #" + existingOwner.getModelTableId() + " 纳管，禁止重复纳管");
        }

        IntrospectResult live = introspector.introspectTable(
                ds.host(), ds.port(), ds.username(), ds.password(),
                physicalSchema.trim(), tableName.trim(), ds.caseSensitivityMode());
        if (live.state() != IntrospectState.EXISTS || live.schema() == null) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "无法逆向采集该表：" + live.state() + " " + live.errorMessage());
        }

        CanonicalTableSchema schema = live.schema();
        Map<String, DataElementSummary> publishedElementsByEnName = new HashMap<>();
        for (DataElementSummary de : dataElementService.listDataElements(ctx.tenantId(), null)) {
            if (de.latestVersion() > 0) {
                publishedElementsByEnName.putIfAbsent(de.enName().toLowerCase(Locale.ROOT), de);
            }
        }

        Set<String> pkSet = new HashSet<>(schema.primaryKeyColumns() == null ? List.of() : schema.primaryKeyColumns());
        List<ModelColumnInput> cols = new ArrayList<>();
        int matchedCount = 0;
        int order = 1;
        for (CanonicalColumn c : schema.columns()) {
            DataElementSummary matchedDe = publishedElementsByEnName.get(c.normalizedName());
            if (matchedDe != null) matchedCount++;

            Mysql8Dialect.ParsedColumnType pt = Mysql8Dialect.parseCanonicalType(c.canonicalType());
            cols.add(new ModelColumnInput(
                    order++,
                    c.normalizedName(),
                    (c.dbComment() != null && !c.dbComment().isBlank()) ? c.dbComment() : c.normalizedName(),
                    pt.baseType(),
                    pt.lengthVal(),
                    pt.scaleVal(),
                    c.unsigned(),
                    c.nullable(),
                    pkSet.contains(c.normalizedName()),
                    c.autoIncrement(),
                    c.defaultKind().name(),
                    c.defaultValue(),
                    c.onUpdateCurrentTimestamp(),
                    "",
                    c.dbComment() == null ? "" : c.dbComment(),
                    matchedDe != null ? matchedDe.id() : null,
                    matchedDe != null ? matchedDe.latestVersion() : null,
                    null,
                    ""
            ));
        }

        List<ModelIndexInput> indexes = new ArrayList<>();
        int idxOrder = 1;
        for (CanonicalIndex idx : (schema.secondaryIndexes() == null ? List.<CanonicalIndex>of() : schema.secondaryIndexes())) {
            List<ModelIndexColumnInput> idxCols = idx.columns().stream()
                    .map(ic -> new ModelIndexColumnInput(ic.normalizedColumnName(), ic.prefixLength()))
                    .toList();
            indexes.add(new ModelIndexInput(idxOrder++, idx.normalizedName(), idx.unique(), idxCols, ""));
        }

        String cnName = (schema.dbComment() != null && !schema.dbComment().isBlank()) ? schema.dbComment() : tableName.trim();
        ModelDraftView draft = modelingService.createModelTable(
                ctx, workspaceId, subjectAreaId, layerId,
                logicalDbName.trim(), tableName.trim(), cnName, "NORMAL",
                "逆向纳管自 " + targetKey, schema.dbComment(), cols, indexes
        );

        MdlTableTargetLockEntity lock = new MdlTableTargetLockEntity();
        lock.setTenantId(ctx.tenantId());
        lock.setPhysicalInstanceId(ds.physicalInstanceId());
        lock.setCanonicalTargetKey(targetKey);
        lock.setModelTableId(draft.modelTableId());
        lock.setEnvironmentId(environmentId);
        lock.setCreatedBy(ctx.actorId());
        targetLockMapper.insert(lock);

        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "REVERSE_INGEST_TABLE",
                "MODEL_TABLE", String.valueOf(draft.modelTableId()), null, targetKey, "autoMatched=" + matchedCount);
        return new ReverseIngestResult(draft, cols.size(), matchedCount);
    }

    // ==================== Table Relations (ER Canvas) ====================

    public List<TableRelationView> listRelations(long tenantId, long workspaceId) {
        return relationMapper.listRelationViews(tenantId, workspaceId).stream()
                .map(this::toRelationView)
                .toList();
    }

    @Transactional
    public TableRelationView createRelation(RequestContext ctx, long workspaceId, long sourceTableId, String sourceColName,
                                            long targetTableId, String targetColName, String relationType) {
        Long matchedTables = tableMapper.selectCount(Wrappers.<MdlTableEntity>lambdaQuery()
                .eq(MdlTableEntity::getTenantId, ctx.tenantId())
                .eq(MdlTableEntity::getWorkspaceId, workspaceId)
                .in(MdlTableEntity::getId, List.of(sourceTableId, targetTableId)));
        int expected = (sourceTableId == targetTableId) ? 1 : 2;
        if (matchedTables == null || matchedTables < expected) {
            throw new DomainException(HttpStatus.NOT_FOUND, "源模型表或目标模型表不存在或不属于当前工作空间");
        }

        MdlTableRelationEntity entity = new MdlTableRelationEntity();
        entity.setTenantId(ctx.tenantId());
        entity.setWorkspaceId(workspaceId);
        entity.setSourceTableId(sourceTableId);
        entity.setSourceColName(sourceColName.trim().toLowerCase(Locale.ROOT));
        entity.setTargetTableId(targetTableId);
        entity.setTargetColName(targetColName.trim().toLowerCase(Locale.ROOT));
        entity.setRelationType((relationType == null || relationType.isBlank()) ? "N_TO_1" : relationType);
        entity.setCreatedBy(ctx.actorId());
        relationMapper.insert(entity);

        TableRelationJoinRow row = relationMapper.selectRelationViewById(ctx.tenantId(), entity.getId());
        return toRelationView(row);
    }

    @Transactional
    public void deleteRelation(long tenantId, long relationId) {
        deleteRelation(tenantId, RoleGuard.DEFAULT_WORKSPACE_ID, relationId);
    }

    @Transactional
    public void deleteRelation(long tenantId, long workspaceId, long relationId) {
        relationMapper.delete(Wrappers.<MdlTableRelationEntity>lambdaQuery()
                .eq(MdlTableRelationEntity::getTenantId, tenantId)
                .eq(MdlTableRelationEntity::getWorkspaceId, workspaceId)
                .eq(MdlTableRelationEntity::getId, relationId));
    }

    private TableRelationView toRelationView(TableRelationJoinRow r) {
        return new TableRelationView(
                r.getId(), r.getSourceTableId(), r.getSourceTableName(), r.getSourceColName(),
                r.getTargetTableId(), r.getTargetTableName(), r.getTargetColName(), r.getRelationType()
        );
    }
}
