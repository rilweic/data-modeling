package com.datamodeling.modeling.service;

import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.engine.mysql.Mysql8Dialect;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector.IntrospectResult;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector.PhysicalTableSummary;
import com.datamodeling.engine.spi.CanonicalTableSchema;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalColumn;
import com.datamodeling.engine.spi.EngineDialect.IntrospectState;
import com.datamodeling.iam.service.EnvironmentService;
import com.datamodeling.iam.service.EnvironmentService.DatasourceWithSecret;
import com.datamodeling.modeling.service.ModelingService.ModelColumnInput;
import com.datamodeling.modeling.service.ModelingService.ModelDraftView;
import com.datamodeling.standards.domain.StandardModels.DataElementSummary;
import com.datamodeling.standards.service.DataElementService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class ReverseAndRelationService {

    private static final Pattern TYPE_ARGS_PATTERN = Pattern.compile("^([a-z0-9_]+)(?:\\((\\d+)(?:,(\\d+))?\\))?$");

    private final JdbcTemplate jdbcTemplate;
    private final EnvironmentService envService;
    private final Mysql8JdbcIntrospector introspector;
    private final Mysql8Dialect mysql8Dialect;
    private final ModelingService modelingService;
    private final DataElementService dataElementService;
    private final AuditAndOutboxWriter auditWriter;

    public ReverseAndRelationService(
            JdbcTemplate jdbcTemplate,
            EnvironmentService envService,
            Mysql8JdbcIntrospector introspector,
            Mysql8Dialect mysql8Dialect,
            ModelingService modelingService,
            DataElementService dataElementService,
            AuditAndOutboxWriter auditWriter
    ) {
        this.jdbcTemplate = jdbcTemplate;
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
        DatasourceWithSecret ds = envService.loadDatasourceSecret(tenantId, datasourceId);
        List<PhysicalTableSummary> liveTables = introspector.listTablesInSchema(
                ds.host(), ds.port(), ds.username(), ds.password(), physicalSchema.trim());

        Map<String, Long> ownedTargets = new HashMap<>();
        jdbcTemplate.query("""
                SELECT canonical_target_key, model_table_id
                FROM mdl_table_target_lock WHERE tenant_id = ? AND physical_instance_id = ?
                """, rs -> {
            ownedTargets.put(rs.getString("canonical_target_key"), rs.getLong("model_table_id"));
        }, tenantId, ds.physicalInstanceId());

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
        DatasourceWithSecret ds = envService.loadDatasourceSecret(ctx.tenantId(), datasourceId);
        String targetKey = mysql8Dialect.normalizeTargetKey(physicalSchema.trim(), null, tableName.trim(), ds.caseSensitivityMode());

        // Single-owner check
        List<Long> existingOwner = jdbcTemplate.queryForList("""
                SELECT model_table_id FROM mdl_table_target_lock
                WHERE tenant_id = ? AND physical_instance_id = ? AND canonical_target_key = ?
                """, Long.class, ctx.tenantId(), ds.physicalInstanceId(), targetKey);
        if (!existingOwner.isEmpty()) {
            throw new DomainException(HttpStatus.CONFLICT,
                    "物理表 [" + targetKey + "] 已被模型表 #" + existingOwner.get(0) + " 纳管，禁止重复纳管");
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

            ParsedType pt = parseCanonicalType(c.canonicalType());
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

        String cnName = (schema.dbComment() != null && !schema.dbComment().isBlank()) ? schema.dbComment() : tableName.trim();
        ModelDraftView draft = modelingService.createModelTable(
                ctx, workspaceId, subjectAreaId, layerId,
                logicalDbName.trim(), tableName.trim(), cnName, "NORMAL",
                "逆向纳管自 " + targetKey, schema.dbComment(), cols
        );

        jdbcTemplate.update("""
                INSERT INTO mdl_table_target_lock
                  (tenant_id, physical_instance_id, canonical_target_key, model_table_id, environment_id, created_by)
                VALUES (?, ?, ?, ?, ?, ?)
                """, ctx.tenantId(), ds.physicalInstanceId(), targetKey, draft.modelTableId(), environmentId, ctx.actorId());

        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "REVERSE_INGEST_TABLE",
                "MODEL_TABLE", String.valueOf(draft.modelTableId()), null, targetKey, "autoMatched=" + matchedCount);
        return new ReverseIngestResult(draft, cols.size(), matchedCount);
    }

    // ==================== Table Relations (ER Canvas) ====================

    public List<TableRelationView> listRelations(long tenantId, long workspaceId) {
        return jdbcTemplate.query("""
                SELECT r.id, r.source_table_id, st.table_name AS source_table_name, r.source_col_name,
                       r.target_table_id, tt.table_name AS target_table_name, r.target_col_name, r.relation_type
                FROM mdl_table_relation r
                JOIN mdl_table st ON st.id = r.source_table_id
                JOIN mdl_table tt ON tt.id = r.target_table_id
                WHERE r.tenant_id = ? AND r.workspace_id = ?
                ORDER BY r.id DESC
                """, (rs, idx) -> new TableRelationView(
                rs.getLong("id"), rs.getLong("source_table_id"), rs.getString("source_table_name"),
                rs.getString("source_col_name"), rs.getLong("target_table_id"), rs.getString("target_table_name"),
                rs.getString("target_col_name"), rs.getString("relation_type")
        ), tenantId, workspaceId);
    }

    @Transactional
    public TableRelationView createRelation(RequestContext ctx, long workspaceId, long sourceTableId, String sourceColName,
                                            long targetTableId, String targetColName, String relationType) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO mdl_table_relation
                      (tenant_id, workspace_id, source_table_id, source_col_name, target_table_id, target_col_name, relation_type, created_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, ctx.tenantId());
            ps.setLong(2, workspaceId);
            ps.setLong(3, sourceTableId);
            ps.setString(4, sourceColName.trim().toLowerCase(Locale.ROOT));
            ps.setLong(5, targetTableId);
            ps.setString(6, targetColName.trim().toLowerCase(Locale.ROOT));
            ps.setString(7, (relationType == null || relationType.isBlank()) ? "N_TO_1" : relationType);
            ps.setString(8, ctx.actorId());
            return ps;
        }, kh);
        long id = kh.getKey().longValue();
        return listRelations(ctx.tenantId(), workspaceId).stream().filter(r -> r.id() == id).findFirst().orElseThrow();
    }

    @Transactional
    public void deleteRelation(long tenantId, long relationId) {
        jdbcTemplate.update("DELETE FROM mdl_table_relation WHERE tenant_id = ? AND id = ?", tenantId, relationId);
    }

    private ParsedType parseCanonicalType(String canonicalType) {
        if ("tinyint(1)".equals(canonicalType)) {
            return new ParsedType("tinyint(1)", null, null);
        }
        Matcher m = TYPE_ARGS_PATTERN.matcher(canonicalType);
        if (m.matches()) {
            String base = m.group(1);
            Integer len = m.group(2) != null ? Integer.parseInt(m.group(2)) : null;
            Integer scale = m.group(3) != null ? Integer.parseInt(m.group(3)) : null;
            return new ParsedType(base, len, scale);
        }
        return new ParsedType(canonicalType, null, null);
    }

    private record ParsedType(String baseType, Integer lengthVal, Integer scaleVal) {}
}
