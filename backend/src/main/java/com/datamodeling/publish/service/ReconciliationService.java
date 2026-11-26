package com.datamodeling.publish.service;

import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector.IntrospectResult;
import com.datamodeling.engine.spi.CanonicalTableSchema;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalColumn;
import com.datamodeling.engine.spi.EngineDialect.IntrospectState;
import com.datamodeling.iam.service.EnvironmentService;
import com.datamodeling.iam.service.EnvironmentService.DatasourceWithSecret;
import com.datamodeling.iam.service.EnvironmentService.DbMappingView;
import com.datamodeling.modeling.service.ModelingService;
import com.datamodeling.modeling.service.ModelingService.ModelColumnInput;
import com.datamodeling.modeling.service.ModelingService.ModelDraftView;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Phase 3 bidirectional drift reconciliation protecting design intent.
 * Never overwrites immutable published snapshots; always writes into mdl_table_draft with NEEDS_REVIEW flags.
 */
@Service
public class ReconciliationService {

    private static final Pattern TYPE_ARGS_PATTERN = Pattern.compile("^([a-z0-9_]+)(?:\\((\\d+)(?:,(\\d+))?\\))?$");

    private final JdbcTemplate jdbcTemplate;
    private final ModelingService modelingService;
    private final EnvironmentService envService;
    private final Mysql8JdbcIntrospector introspector;
    private final AuditAndOutboxWriter auditWriter;

    public ReconciliationService(
            JdbcTemplate jdbcTemplate,
            ModelingService modelingService,
            EnvironmentService envService,
            Mysql8JdbcIntrospector introspector,
            AuditAndOutboxWriter auditWriter
    ) {
        this.jdbcTemplate = jdbcTemplate;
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
        ModelDraftView draft = modelingService.getDraft(ctx.tenantId(), modelTableId);
        DbMappingView mapping = envService.listDbMappings(ctx.tenantId(), workspaceId).stream()
                .filter(m -> m.environmentId() == environmentId && m.logicalDbName().equals(draft.logicalDbName()))
                .findFirst()
                .orElseThrow(() -> new DomainException(HttpStatus.BAD_REQUEST, "当前环境未配置逻辑库映射"));

        DatasourceWithSecret ds = envService.loadDatasourceSecret(ctx.tenantId(), mapping.datasourceId());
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
        int preserved = 0;
        int addedNeedsReview = 0;

        jdbcTemplate.update("DELETE FROM mdl_column_draft WHERE tenant_id = ? AND model_table_id = ?", ctx.tenantId(), modelTableId);

        int order = 1;
        for (CanonicalColumn lc : liveSchema.columns()) {
            ModelColumnInput prev = existingByName.get(lc.normalizedName());
            ParsedType pt = parseType(lc.canonicalType());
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

            jdbcTemplate.update("""
                    INSERT INTO mdl_column_draft
                      (tenant_id, model_table_id, col_order, col_name, cn_name, physical_type, length_val, scale_val,
                       unsigned_flag, nullable, is_pk, auto_increment, default_kind, default_value, on_update_current_ts,
                       biz_description, db_comment, data_element_id, data_element_version, local_classification_id,
                       override_reason, review_state)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    ctx.tenantId(), modelTableId, order++, lc.normalizedName(),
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
            );
        }

        int dropped = 0;
        for (String oldName : existingByName.keySet()) {
            if (!liveColNames.contains(oldName)) {
                dropped++;
                reviewNotes.add("原模型字段 " + oldName + " 在线上已不存在（若为改名请手动迁移数据元绑定）");
            }
        }

        jdbcTemplate.update("""
                UPDATE mdl_table_draft
                SET db_comment = ?, draft_source = 'REVERSE_RECONCILE', lock_version = lock_version + 1, updated_by = ?
                WHERE tenant_id = ? AND model_table_id = ?
                """, liveSchema.dbComment(), ctx.actorId(), ctx.tenantId(), modelTableId);

        ReconcileSummary summary = new ReconcileSummary(modelTableId, preserved, addedNeedsReview, dropped, reviewNotes);
        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "RECONCILE_FROM_LIVE",
                "MODEL_TABLE", String.valueOf(modelTableId), null, summary, "Protected design metadata in draft");
        return summary;
    }

    private ParsedType parseType(String canonicalType) {
        if ("tinyint(1)".equals(canonicalType)) return new ParsedType("tinyint(1)", null, null);
        Matcher m = TYPE_ARGS_PATTERN.matcher(canonicalType);
        if (m.matches()) {
            return new ParsedType(
                    m.group(1),
                    m.group(2) != null ? Integer.parseInt(m.group(2)) : null,
                    m.group(3) != null ? Integer.parseInt(m.group(3)) : null
            );
        }
        return new ParsedType(canonicalType, null, null);
    }

    private record ParsedType(String baseType, Integer lengthVal, Integer scaleVal) {}
}
