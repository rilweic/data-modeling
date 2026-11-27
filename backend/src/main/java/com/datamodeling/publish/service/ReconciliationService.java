package com.datamodeling.publish.service;

import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.engine.mysql.Mysql8Dialect;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector.IntrospectResult;
import com.datamodeling.engine.spi.CanonicalTableSchema;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalColumn;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalIndex;
import com.datamodeling.engine.spi.EngineDialect.IntrospectState;
import com.datamodeling.iam.service.EnvironmentService;
import com.datamodeling.iam.service.EnvironmentService.DatasourceWithSecret;
import com.datamodeling.iam.service.EnvironmentService.DbMappingView;
import com.datamodeling.modeling.service.ModelingService;
import com.datamodeling.modeling.service.ModelingService.ModelColumnInput;
import com.datamodeling.modeling.service.ModelingService.ModelDraftView;
import com.datamodeling.modeling.service.ModelingService.ModelIndexColumnInput;
import com.datamodeling.modeling.service.ModelingService.ModelIndexInput;
import com.datamodeling.modeling.service.ModelingService.ReconciledColumnDraft;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Phase 3 bidirectional drift reconciliation protecting design intent.
 * Never overwrites immutable published snapshots; always writes into mdl_table_draft via ModelingService with NEEDS_REVIEW flags.
 */
@Service
public class ReconciliationService {

    private final ModelingService modelingService;
    private final EnvironmentService envService;
    private final Mysql8JdbcIntrospector introspector;
    private final AuditAndOutboxWriter auditWriter;

    public ReconciliationService(
            ModelingService modelingService,
            EnvironmentService envService,
            Mysql8JdbcIntrospector introspector,
            AuditAndOutboxWriter auditWriter
    ) {
        this.modelingService = modelingService;
        this.envService = envService;
        this.introspector = introspector;
        this.auditWriter = auditWriter;
    }

    public record ReconcileSummary(
            long modelTableId,
            int preservedColumns,
            int addedLiveColumnsNeedsReview,
            int droppedInLiveColumns,
            List<String> reviewNotes
    ) {}

    @Transactional
    public ReconcileSummary reconcileFromLive(RequestContext ctx, long workspaceId, long modelTableId, long environmentId) {
        ModelDraftView draft = modelingService.getDraft(ctx.tenantId(), workspaceId, modelTableId);
        DbMappingView mapping = envService.listDbMappings(ctx.tenantId(), workspaceId).stream()
                .filter(m -> m.environmentId() == environmentId && m.logicalDbName().equals(draft.logicalDbName()))
                .findFirst()
                .orElseThrow(() -> new DomainException(HttpStatus.BAD_REQUEST, "当前环境未配置逻辑库映射"));

        DatasourceWithSecret ds = envService.loadDatasourceSecret(ctx.tenantId(), workspaceId, mapping.datasourceId());
        IntrospectResult live = introspector.introspectTable(
                ds.host(), ds.port(), ds.username(), ds.password(),
                mapping.physicalSchema(), draft.tableName(), ds.caseSensitivityMode());

        if (live.state() != IntrospectState.EXISTS || live.schema() == null) {
            throw new DomainException(HttpStatus.BAD_REQUEST,
                    "线上表无法采集（" + live.state() + "），无法执行以线上为准回写草稿");
        }

        CanonicalTableSchema liveSchema = live.schema();
        Map<String, ModelColumnInput> existingByName = draft.columns().stream()
                .collect(Collectors.toMap(c -> c.colName().toLowerCase(Locale.ROOT), c -> c, (a, b) -> a));
        Set<String> livePk = new HashSet<>(liveSchema.primaryKeyColumns() == null ? List.of() : liveSchema.primaryKeyColumns());
        Set<String> liveColNames = liveSchema.columns().stream().map(CanonicalColumn::normalizedName).collect(Collectors.toSet());

        List<String> reviewNotes = new ArrayList<>();
        List<ReconciledColumnDraft> reconciledCols = new ArrayList<>();
        int preserved = 0;
        int addedNeedsReview = 0;

        int order = 1;
        for (CanonicalColumn lc : liveSchema.columns()) {
            ModelColumnInput prev = existingByName.get(lc.normalizedName());
            Mysql8Dialect.ParsedColumnType pt = Mysql8Dialect.parseCanonicalType(lc.canonicalType());
            String reviewState = "OK";

            if (prev != null) {
                preserved++;
                if (!prev.physicalType().equalsIgnoreCase(pt.baseType())
                        || !Objects.equals(prev.lengthVal(), pt.lengthVal())) {
                    reviewState = "NEEDS_REVIEW";
                    reviewNotes.add("字段 " + lc.normalizedName() + " 物理类型发生漂移，已保留原数据元绑定并标记待确认");
                }
            } else {
                addedNeedsReview++;
                reviewState = "NEEDS_REVIEW";
                reviewNotes.add("线上新增字段 " + lc.normalizedName() + "（或由原字段改名而来），已写入草稿并标记待确认");
            }

            reconciledCols.add(new ReconciledColumnDraft(
                    order++,
                    lc.normalizedName(),
                    prev != null ? prev.cnName() : (lc.dbComment().isBlank() ? lc.normalizedName() : lc.dbComment()),
                    pt.baseType(), pt.lengthVal(), pt.scaleVal(),
                    lc.unsigned(), lc.nullable(), livePk.contains(lc.normalizedName()), lc.autoIncrement(),
                    lc.defaultKind().name(), lc.defaultValue(), lc.onUpdateCurrentTimestamp(),
                    prev != null ? prev.bizDescription() : "",
                    lc.dbComment(),
                    prev != null ? prev.dataElementId() : null,
                    prev != null ? prev.dataElementVersion() : null,
                    prev != null ? prev.localClassificationId() : null,
                    prev != null ? prev.overrideReason() : "",
                    reviewState
            ));
        }

        int dropped = 0;
        for (String oldName : existingByName.keySet()) {
            if (!liveColNames.contains(oldName)) {
                dropped++;
                reviewNotes.add("原模型字段 " + oldName + " 在线上已不存在（若为改名请手动迁移数据元绑定）");
            }
        }

        List<ModelIndexInput> reconciledIndexes = new ArrayList<>();
        int idxOrder = 1;
        for (CanonicalIndex idx : (liveSchema.secondaryIndexes() == null ? List.<CanonicalIndex>of() : liveSchema.secondaryIndexes())) {
            List<ModelIndexColumnInput> idxCols = idx.columns().stream()
                    .map(ic -> new ModelIndexColumnInput(ic.normalizedColumnName(), ic.prefixLength()))
                    .toList();
            reconciledIndexes.add(new ModelIndexInput(idxOrder++, idx.normalizedName(), idx.unique(), idxCols, ""));
        }

        modelingService.applyLiveReconciliationToDraft(ctx, modelTableId, liveSchema.dbComment(), reconciledCols, reconciledIndexes);

        ReconcileSummary summary = new ReconcileSummary(modelTableId, preserved, addedNeedsReview, dropped, reviewNotes);
        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "RECONCILE_FROM_LIVE",
                "MODEL_TABLE", String.valueOf(modelTableId), null, summary, "Protected design metadata in draft");
        return summary;
    }
}
