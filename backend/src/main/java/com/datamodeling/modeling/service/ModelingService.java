package com.datamodeling.modeling.service;

import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.engine.mysql.Mysql8Dialect;
import com.datamodeling.engine.spi.CanonicalTableSchema;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalColumn;
import com.datamodeling.standards.domain.StandardModels.DataElementVersionSnapshot;
import com.datamodeling.standards.service.DataElementService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.*;

@Service
public class ModelingService {

    private final JdbcTemplate jdbcTemplate;
    private final Mysql8Dialect mysql8Dialect;
    private final DataElementService dataElementService;
    private final AuditAndOutboxWriter auditWriter;

    public ModelingService(
            JdbcTemplate jdbcTemplate,
            Mysql8Dialect mysql8Dialect,
            DataElementService dataElementService,
            AuditAndOutboxWriter auditWriter
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.mysql8Dialect = mysql8Dialect;
        this.dataElementService = dataElementService;
        this.auditWriter = auditWriter;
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
            List<ModelColumnInput> columns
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
            List<ModelColumnInput> columns
    ) {}

    public List<LayerView> listLayers(long tenantId, long workspaceId) {
        return jdbcTemplate.query("""
                SELECT id, code, name, enforcement_level, naming_template, require_word_root
                FROM mdl_layer WHERE tenant_id = ? AND workspace_id = ? ORDER BY id ASC
                """, (rs, r) -> new LayerView(
                rs.getLong("id"), rs.getString("code"), rs.getString("name"),
                rs.getString("enforcement_level"), rs.getString("naming_template"), rs.getBoolean("require_word_root")
        ), tenantId, workspaceId);
    }

    public List<SubjectAreaView> listSubjectAreas(long tenantId, long workspaceId) {
        return jdbcTemplate.query("""
                SELECT id, parent_id, code, name, owner_id FROM mdl_subject_area
                WHERE tenant_id = ? AND (workspace_id = ? OR workspace_id IS NULL) ORDER BY id ASC
                """, (rs, r) -> new SubjectAreaView(
                rs.getLong("id"), rs.getObject("parent_id", Long.class),
                rs.getString("code"), rs.getString("name"), rs.getString("owner_id")
        ), tenantId, workspaceId);
    }

    @Transactional
    public SubjectAreaView createSubjectArea(RequestContext ctx, long workspaceId, Long parentId, String code, String name, String ownerId) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO mdl_subject_area (tenant_id, workspace_id, parent_id, code, name, owner_id, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, ctx.tenantId());
            ps.setLong(2, workspaceId);
            setNullableLong(ps, 3, parentId);
            ps.setString(4, code.trim());
            ps.setString(5, name.trim());
            ps.setString(6, ownerId == null || ownerId.isBlank() ? ctx.actorId() : ownerId.trim());
            ps.setString(7, ctx.actorId());
            ps.setString(8, ctx.actorId());
            return ps;
        }, kh);
        long id = kh.getKey().longValue();
        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "CREATE_SUBJECT_AREA", "SUBJECT_AREA", String.valueOf(id), null, code.trim() + " / " + name.trim(), null);
        return listSubjectAreas(ctx.tenantId(), workspaceId).stream().filter(s -> s.id() == id).findFirst().orElseThrow();
    }

    @Transactional
    public SubjectAreaView updateSubjectArea(RequestContext ctx, long workspaceId, long id, Long parentId, String name, String ownerId) {
        if (parentId != null && parentId == id) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "主题域不能将自身设为父级");
        }
        int updated = jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    UPDATE mdl_subject_area SET parent_id = ?, name = ?, owner_id = ?, updated_by = ?
                    WHERE tenant_id = ? AND id = ?
                    """);
            setNullableLong(ps, 1, parentId);
            ps.setString(2, name.trim());
            ps.setString(3, ownerId == null || ownerId.isBlank() ? ctx.actorId() : ownerId.trim());
            ps.setString(4, ctx.actorId());
            ps.setLong(5, ctx.tenantId());
            ps.setLong(6, id);
            return ps;
        });
        if (updated == 0) {
            throw new DomainException(HttpStatus.NOT_FOUND, "主题域不存在: " + id);
        }
        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "UPDATE_SUBJECT_AREA", "SUBJECT_AREA", String.valueOf(id), null, name.trim(), null);
        return listSubjectAreas(ctx.tenantId(), workspaceId).stream().filter(s -> s.id() == id).findFirst().orElseThrow();
    }

    @Transactional
    public void deleteSubjectArea(RequestContext ctx, long id) {
        Integer children = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM mdl_subject_area WHERE tenant_id = ? AND parent_id = ?", Integer.class, ctx.tenantId(), id);
        if (children != null && children > 0) {
            throw new DomainException(HttpStatus.CONFLICT, "该主题域下存在子主题域，请先删除子主题域");
        }
        Integer usedByTables = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM mdl_table WHERE tenant_id = ? AND subject_area_id = ?", Integer.class, ctx.tenantId(), id);
        if (usedByTables != null && usedByTables > 0) {
            throw new DomainException(HttpStatus.CONFLICT, "该主题域已被 " + usedByTables + " 张模型表引用，无法删除");
        }
        jdbcTemplate.update("DELETE FROM mdl_subject_area WHERE tenant_id = ? AND id = ?", ctx.tenantId(), id);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "DELETE_SUBJECT_AREA", "SUBJECT_AREA", String.valueOf(id), null, "DELETED", null);
    }

    @Transactional
    public LayerView createLayer(RequestContext ctx, long workspaceId, String code, String name,
                                 String enforcementLevel, String namingTemplate, boolean requireWordRoot) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO mdl_layer (tenant_id, workspace_id, code, name, enforcement_level, naming_template, require_word_root, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, ctx.tenantId());
            ps.setLong(2, workspaceId);
            ps.setString(3, code.trim().toUpperCase(Locale.ROOT));
            ps.setString(4, name.trim());
            ps.setString(5, enforcementLevel.trim().toUpperCase(Locale.ROOT));
            ps.setString(6, namingTemplate);
            ps.setBoolean(7, requireWordRoot);
            ps.setString(8, ctx.actorId());
            ps.setString(9, ctx.actorId());
            return ps;
        }, kh);
        long id = kh.getKey().longValue();
        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "CREATE_LAYER", "LAYER", String.valueOf(id), null, code.trim(), null);
        return getLayer(ctx.tenantId(), id);
    }

    @Transactional
    public LayerView updateLayer(RequestContext ctx, long id, String name, String enforcementLevel,
                                 String namingTemplate, boolean requireWordRoot) {
        int updated = jdbcTemplate.update("""
                UPDATE mdl_layer SET name = ?, enforcement_level = ?, naming_template = ?, require_word_root = ?, updated_by = ?
                WHERE tenant_id = ? AND id = ?
                """, name.trim(), enforcementLevel.trim().toUpperCase(Locale.ROOT), namingTemplate, requireWordRoot, ctx.actorId(), ctx.tenantId(), id);
        if (updated == 0) {
            throw new DomainException(HttpStatus.NOT_FOUND, "数仓分层不存在: " + id);
        }
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "UPDATE_LAYER", "LAYER", String.valueOf(id), null, name.trim() + " / " + enforcementLevel, null);
        return getLayer(ctx.tenantId(), id);
    }

    public List<ModelTableSummary> listModelTables(long tenantId, long workspaceId) {
        return jdbcTemplate.query("""
                SELECT t.id, t.workspace_id, t.subject_area_id, t.layer_id, l.code AS layer_code,
                       t.engine_type, t.logical_db_name, t.table_name, t.cn_name, t.table_type,
                       t.latest_published_version, t.status
                FROM mdl_table t
                JOIN mdl_layer l ON l.id = t.layer_id
                WHERE t.tenant_id = ? AND t.workspace_id = ?
                ORDER BY t.id DESC
                """, (rs, r) -> {
            long id = rs.getLong("id");
            int latestVer = rs.getInt("latest_published_version");
            boolean dirty = latestVer <= 0 || hasUnpublishedChanges(tenantId, id, latestVer);
            return new ModelTableSummary(
                    id, rs.getLong("workspace_id"), rs.getObject("subject_area_id", Long.class),
                    rs.getLong("layer_id"), rs.getString("layer_code"), rs.getString("engine_type"),
                    rs.getString("logical_db_name"), rs.getString("table_name"), rs.getString("cn_name"),
                    rs.getString("table_type"), latestVer, dirty, rs.getString("status")
            );
        }, tenantId, workspaceId);
    }

    public boolean hasUnpublishedChanges(long tenantId, long modelTableId) {
        Integer latestVer = jdbcTemplate.queryForObject(
                "SELECT latest_published_version FROM mdl_table WHERE tenant_id = ? AND id = ?",
                Integer.class, tenantId, modelTableId);
        int ver = latestVer == null ? 0 : latestVer;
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
        return true;
    }

    public Optional<Long> findTableId(long tenantId, long workspaceId, String engineType, String logicalDbName, String tableName) {
        List<Long> ids = jdbcTemplate.query("""
                SELECT id FROM mdl_table
                WHERE tenant_id = ? AND workspace_id = ? AND engine_type = ? AND logical_db_name = ? AND table_name = ?
                """, (rs, r) -> rs.getLong("id"),
                tenantId, workspaceId, engineType, logicalDbName.trim(), tableName.trim());
        return ids.isEmpty() ? Optional.empty() : Optional.of(ids.get(0));
    }

    @Transactional
    public ModelDraftView createModelTable(RequestContext ctx, long workspaceId, Long subjectAreaId, long layerId,
                                           String logicalDbName, String tableName, String cnName, String tableType,
                                           String bizDescription, String dbComment, List<ModelColumnInput> columns) {
        LayerView layer = getLayer(ctx.tenantId(), layerId);
        validateColumnsAgainstStandards(ctx.tenantId(), layer, columns);

        KeyHolder kh = new GeneratedKeyHolder();
        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO mdl_table
                      (tenant_id, workspace_id, subject_area_id, layer_id, engine_type, logical_db_name,
                       table_name, cn_name, table_type, latest_published_version, status, created_by, updated_by)
                    VALUES (?, ?, ?, ?, 'MYSQL', ?, ?, ?, ?, 0, 'ACTIVE', ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, ctx.tenantId());
            ps.setLong(2, workspaceId);
            setNullableLong(ps, 3, subjectAreaId);
            ps.setLong(4, layerId);
            ps.setString(5, logicalDbName.trim());
            ps.setString(6, tableName.trim());
            ps.setString(7, cnName.trim());
            ps.setString(8, (tableType == null || tableType.isBlank()) ? "NORMAL" : tableType);
            ps.setString(9, ctx.actorId());
            ps.setString(10, ctx.actorId());
            return ps;
        }, kh);

        long tableId = kh.getKey().longValue();
        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO mdl_table_draft
                      (tenant_id, model_table_id, base_version_no, subject_area_id, layer_id, table_name, cn_name,
                       table_type, biz_description, db_comment, draft_source, lock_version, created_by, updated_by)
                    VALUES (?, ?, 0, ?, ?, ?, ?, ?, ?, ?, 'USER_EDIT', 1, ?, ?)
                    """);
            ps.setLong(1, ctx.tenantId());
            ps.setLong(2, tableId);
            setNullableLong(ps, 3, subjectAreaId);
            ps.setLong(4, layerId);
            ps.setString(5, tableName.trim());
            ps.setString(6, cnName.trim());
            ps.setString(7, (tableType == null || tableType.isBlank()) ? "NORMAL" : tableType);
            ps.setString(8, bizDescription);
            ps.setString(9, dbComment);
            ps.setString(10, ctx.actorId());
            ps.setString(11, ctx.actorId());
            return ps;
        });

        replaceDraftColumns(ctx.tenantId(), tableId, columns);
        return getDraft(ctx.tenantId(), tableId);
    }

    public ModelDraftView getDraft(long tenantId, long modelTableId) {
        List<ModelDraftView> list = jdbcTemplate.query("""
                SELECT t.id, t.engine_type, t.logical_db_name, d.base_version_no, d.subject_area_id, d.layer_id,
                       d.table_name, d.cn_name, d.table_type, d.biz_description, d.db_comment, d.lock_version
                FROM mdl_table t
                JOIN mdl_table_draft d ON d.model_table_id = t.id
                WHERE t.tenant_id = ? AND t.id = ?
                """, (rs, r) -> new ModelDraftView(
                rs.getLong("id"), rs.getInt("base_version_no"), rs.getObject("subject_area_id", Long.class),
                rs.getLong("layer_id"), rs.getString("engine_type"), rs.getString("logical_db_name"),
                rs.getString("table_name"), rs.getString("cn_name"), rs.getString("table_type"),
                rs.getString("biz_description"), rs.getString("db_comment"), rs.getInt("lock_version"),
                loadDraftColumns(tenantId, modelTableId)
        ), tenantId, modelTableId);
        if (list.isEmpty()) {
            throw new DomainException(HttpStatus.NOT_FOUND, "Model table draft not found: " + modelTableId);
        }
        return list.get(0);
    }

    @Transactional
    public ModelDraftView saveDraft(RequestContext ctx, long modelTableId, Long subjectAreaId, long layerId,
                                    String tableName, String cnName, String tableType, String bizDescription,
                                    String dbComment, int expectedLockVersion, List<ModelColumnInput> columns) {
        LayerView layer = getLayer(ctx.tenantId(), layerId);
        validateColumnsAgainstStandards(ctx.tenantId(), layer, columns);

        int updated = jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    UPDATE mdl_table_draft
                    SET subject_area_id = ?, layer_id = ?, table_name = ?, cn_name = ?, table_type = ?,
                        biz_description = ?, db_comment = ?, lock_version = lock_version + 1, updated_by = ?
                    WHERE tenant_id = ? AND model_table_id = ? AND lock_version = ?
                    """);
            setNullableLong(ps, 1, subjectAreaId);
            ps.setLong(2, layerId);
            ps.setString(3, tableName.trim());
            ps.setString(4, cnName.trim());
            ps.setString(5, tableType);
            ps.setString(6, bizDescription);
            ps.setString(7, dbComment);
            ps.setString(8, ctx.actorId());
            ps.setLong(9, ctx.tenantId());
            ps.setLong(10, modelTableId);
            ps.setInt(11, expectedLockVersion);
            return ps;
        });
        if (updated == 0) {
            throw new DomainException(HttpStatus.CONFLICT, "Model draft modified concurrently or not found");
        }
        replaceDraftColumns(ctx.tenantId(), modelTableId, columns);
        return getDraft(ctx.tenantId(), modelTableId);
    }

    @Transactional
    public ModelVersionSnapshot publishVersion(RequestContext ctx, long modelTableId) {
        ModelDraftView draft = getDraft(ctx.tenantId(), modelTableId);
        if (draft.columns().isEmpty()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "Cannot publish a model table with 0 columns");
        }

        LayerView layer = getLayer(ctx.tenantId(), draft.layerId());
        validateColumnsAgainstStandards(ctx.tenantId(), layer, draft.columns());

        Integer latestVer = jdbcTemplate.queryForObject(
                "SELECT latest_published_version FROM mdl_table WHERE tenant_id = ? AND id = ? FOR UPDATE",
                Integer.class, ctx.tenantId(), modelTableId);
        int prevVer = latestVer == null ? 0 : latestVer;
        int nextVer = prevVer + 1;

        CanonicalTableSchema canonical = toCanonicalSchema(draft.tableName(), draft.dbComment(), draft.columns());
        String schemaHash = canonical.computeSchemaHash();

        String changeType = "DDL_CHANGE";
        if (prevVer > 0) {
            ModelVersionSnapshot prev = getVersion(ctx.tenantId(), modelTableId, prevVer);
            if (isDraftEqualToVersion(draft, prev)) {
                throw new DomainException(HttpStatus.CONFLICT,
                        "当前草稿与最新定版 v" + prevVer + " 完全一致，无任何变更，无需重复定版");
            }
            if (Objects.equals(prev.canonicalSchemaHash(), schemaHash)
                    && Objects.equals(safe(prev.dbComment()), safe(draft.dbComment()))) {
                changeType = "METADATA_ONLY";
            }
        }

        KeyHolder verKh = new GeneratedKeyHolder();
        String finalChangeType = changeType;
        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO mdl_table_version
                      (tenant_id, model_table_id, version_no, change_type, subject_area_id, layer_id,
                       engine_type, logical_db_name, table_name, cn_name, table_type, biz_description,
                       db_comment, canonical_schema_hash, published_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, ctx.tenantId());
            ps.setLong(2, modelTableId);
            ps.setInt(3, nextVer);
            ps.setString(4, finalChangeType);
            setNullableLong(ps, 5, draft.subjectAreaId());
            ps.setLong(6, draft.layerId());
            ps.setString(7, draft.engineType());
            ps.setString(8, draft.logicalDbName());
            ps.setString(9, draft.tableName());
            ps.setString(10, draft.cnName());
            ps.setString(11, draft.tableType());
            ps.setString(12, draft.bizDescription());
            ps.setString(13, draft.dbComment());
            ps.setString(14, schemaHash);
            ps.setString(15, ctx.actorId());
            return ps;
        }, verKh);

        long versionId = verKh.getKey().longValue();
        for (ModelColumnInput col : draft.columns()) {
            Long pinnedClassId = null;
            if (col.dataElementId() != null && col.dataElementVersion() != null) {
                DataElementVersionSnapshot deVer = dataElementService.getVersion(ctx.tenantId(), col.dataElementId(), col.dataElementVersion());
                pinnedClassId = deVer.classificationId();
            }
            Long finalPinnedClassId = pinnedClassId;
            jdbcTemplate.update(conn -> {
                PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO mdl_column_version
                          (tenant_id, model_table_version_id, col_order, col_name, cn_name, physical_type,
                           length_val, scale_val, unsigned_flag, nullable, is_pk, auto_increment,
                           default_kind, default_value, on_update_current_ts, biz_description, db_comment,
                           data_element_id, data_element_version, pinned_classification_id, local_classification_id, override_reason)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """);
                ps.setLong(1, ctx.tenantId());
                ps.setLong(2, versionId);
                ps.setInt(3, col.colOrder());
                ps.setString(4, col.colName().trim().toLowerCase(Locale.ROOT));
                ps.setString(5, col.cnName());
                ps.setString(6, col.physicalType().trim());
                setNullableInt(ps, 7, col.lengthVal());
                setNullableInt(ps, 8, col.scaleVal());
                ps.setBoolean(9, col.unsignedFlag());
                ps.setBoolean(10, col.isPk() ? false : col.nullable());
                ps.setBoolean(11, col.isPk());
                ps.setBoolean(12, col.autoIncrement());
                ps.setString(13, (col.defaultKind() == null || col.defaultKind().isBlank()) ? "NONE" : col.defaultKind());
                ps.setString(14, col.defaultValue());
                ps.setBoolean(15, col.onUpdateCurrentTs());
                ps.setString(16, col.bizDescription());
                ps.setString(17, col.dbComment());
                setNullableLong(ps, 18, col.dataElementId());
                setNullableInt(ps, 19, col.dataElementVersion());
                setNullableLong(ps, 20, finalPinnedClassId);
                setNullableLong(ps, 21, col.localClassificationId());
                ps.setString(22, col.overrideReason());
                return ps;
            });
        }

        jdbcTemplate.update("""
                UPDATE mdl_table
                SET subject_area_id = ?, layer_id = ?, table_name = ?, cn_name = ?, table_type = ?,
                    latest_published_version = ?, updated_by = ?
                WHERE tenant_id = ? AND id = ?
                """, draft.subjectAreaId(), draft.layerId(), draft.tableName(), draft.cnName(),
                draft.tableType(), nextVer, ctx.actorId(), ctx.tenantId(), modelTableId);

        jdbcTemplate.update("UPDATE mdl_table_draft SET base_version_no = ? WHERE tenant_id = ? AND model_table_id = ?",
                nextVer, ctx.tenantId(), modelTableId);

        ModelVersionSnapshot snapshot = getVersion(ctx.tenantId(), modelTableId, nextVer);
        auditWriter.recordAudit(ctx.tenantId(), 1L, ctx.actorId(), "PUBLISH_MODEL_VERSION", "MODEL_TABLE",
                modelTableId + "@v" + nextVer, null, snapshot, finalChangeType);
        auditWriter.enqueueOutbox(ctx.tenantId(), "MODEL_TABLE", String.valueOf(modelTableId), "MODEL_VERSION_PUBLISHED", snapshot);
        return snapshot;
    }

    public List<ModelVersionSnapshot> listVersions(long tenantId, long modelTableId) {
        return jdbcTemplate.query("""
                SELECT id, model_table_id, version_no, change_type, subject_area_id, layer_id,
                       engine_type, logical_db_name, table_name, cn_name, table_type, biz_description,
                       db_comment, canonical_schema_hash, published_by, published_at
                FROM mdl_table_version
                WHERE tenant_id = ? AND model_table_id = ?
                ORDER BY version_no DESC
                """, (rs, r) -> {
            long verId = rs.getLong("id");
            Timestamp pubTs = rs.getTimestamp("published_at");
            return new ModelVersionSnapshot(
                    verId, rs.getLong("model_table_id"), rs.getInt("version_no"), rs.getString("change_type"),
                    rs.getObject("subject_area_id", Long.class), rs.getLong("layer_id"),
                    rs.getString("engine_type"), rs.getString("logical_db_name"), rs.getString("table_name"),
                    rs.getString("cn_name"), rs.getString("table_type"), rs.getString("biz_description"),
                    rs.getString("db_comment"), rs.getString("canonical_schema_hash"), rs.getString("published_by"),
                    pubTs == null ? null : pubTs.toLocalDateTime(),
                    loadVersionColumns(tenantId, verId)
            );
        }, tenantId, modelTableId);
    }

    public ModelVersionSnapshot getVersion(long tenantId, long modelTableId, int versionNo) {
        return listVersions(tenantId, modelTableId).stream()
                .filter(v -> v.versionNo() == versionNo)
                .findFirst()
                .orElseThrow(() -> new DomainException(HttpStatus.NOT_FOUND, "Model version not found: v" + versionNo));
    }

    public record DdlPreviewView(String sourceLabel, String ddlSql) {}

    public DdlPreviewView previewCreateDdl(long tenantId, long modelTableId, Integer versionNo) {
        String logicalDb;
        String tableName;
        String dbComment;
        List<ModelColumnInput> cols;
        String label;
        if (versionNo != null && versionNo > 0) {
            ModelVersionSnapshot ver = getVersion(tenantId, modelTableId, versionNo);
            logicalDb = ver.logicalDbName();
            tableName = ver.tableName();
            dbComment = ver.dbComment();
            cols = ver.columns();
            label = "已定版 v" + versionNo;
        } else {
            ModelDraftView draft = getDraft(tenantId, modelTableId);
            logicalDb = draft.logicalDbName();
            tableName = draft.tableName();
            dbComment = draft.dbComment();
            cols = draft.columns();
            label = "当前草稿";
        }
        CanonicalTableSchema target = toCanonicalSchema(tableName, dbComment, cols);
        var plan = mysql8Dialect.planDiff(logicalDb, null, target);
        String ddl = plan.statements().stream()
                .map(s -> s.ddlSql())
                .reduce((a, b) -> a + "\n\n" + b)
                .orElse("");
        return new DdlPreviewView(label, ddl);
    }

    public CanonicalTableSchema toCanonicalSchema(String tableName, String dbComment, List<ModelColumnInput> cols) {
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
        return new CanonicalTableSchema(
                tableName, "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", safe(dbComment),
                canonicalCols, pkCols, List.of(), null, null
        );
    }

    private void validateColumnsAgainstStandards(long tenantId, LayerView layer, List<ModelColumnInput> columns) {
        boolean strict = "STRICT".equalsIgnoreCase(layer.enforcementLevel());
        for (ModelColumnInput col : columns) {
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

            // Enforce canonical physical type family match on STRICT layers
            String expectedCanonical = mysql8Dialect.mapLogicalTypeToCanonical(de.logicalType(), de.lengthVal(), de.scaleVal());
            String expectedBase = extractBaseType(expectedCanonical);
            String actualBase = extractBaseType(buildRawMysqlType(col));
            if (!expectedBase.equalsIgnoreCase(actualBase)) {
                throw new DomainException(HttpStatus.BAD_REQUEST,
                        "强约束分层 [" + layer.code() + "] 字段 " + col.colName()
                                + " 物理类型 [" + actualBase + "] 与数据元标准映射类型 [" + expectedBase + "] 不一致");
            }

            // DECIMAL precision/scale AND integer-digit capacity check
            if ("decimal".equalsIgnoreCase(expectedBase)) {
                int deP = de.lengthVal() == null ? 10 : de.lengthVal();
                int deS = de.scaleVal() == null ? 0 : de.scaleVal();
                int colP = col.lengthVal() == null ? 10 : col.lengthVal();
                int colS = col.scaleVal() == null ? 0 : col.scaleVal();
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
            } else if (de.lengthVal() != null && col.lengthVal() != null) {
                if (col.lengthVal() < de.lengthVal()) {
                    throw new DomainException(HttpStatus.BAD_REQUEST,
                            "强约束分层 [" + layer.code() + "] 禁止将字段 " + col.colName()
                                    + " 长度缩窄于数据元标准 (" + col.lengthVal() + " < " + de.lengthVal() + ")");
                }
                if (col.lengthVal() > de.lengthVal()
                        && (col.overrideReason() == null || col.overrideReason().isBlank())) {
                    throw new DomainException(HttpStatus.BAD_REQUEST,
                            "字段 " + col.colName() + " 放宽了数据元长度 (" + de.lengthVal() + " -> " + col.lengthVal() + ")，强约束分层必须填写豁免原因");
                }
            }
        }
    }

    /**
     * Modeling-owned entrypoint for applying a safe Data Element upgrade to a model table draft.
     * Never shrinks an existing widened column length (e.g., 200 -> 150).
     */
    @Transactional
    public boolean applyStandardUpgradeToDraft(RequestContext ctx, long modelTableId, long dataElementId,
                                               int newVersionNo, Integer newLengthVal, Integer newScaleVal) {
        ModelDraftView draft = getDraft(ctx.tenantId(), modelTableId);
        boolean modified = false;
        List<ModelColumnInput> nextCols = new ArrayList<>();
        for (ModelColumnInput col : draft.columns()) {
            if (Objects.equals(col.dataElementId(), dataElementId)
                    && (col.dataElementVersion() == null || col.dataElementVersion() < newVersionNo)) {
                // Never silently shrink a column that already had a wider override (e.g. 200 vs new 150)
                Integer safeLen = col.lengthVal();
                if (newLengthVal != null && (safeLen == null || newLengthVal > safeLen)) {
                    safeLen = newLengthVal;
                }
                Integer safeScale = col.scaleVal();
                if (newScaleVal != null && (safeScale == null || newScaleVal > safeScale)) {
                    safeScale = newScaleVal;
                }
                nextCols.add(new ModelColumnInput(
                        col.colOrder(), col.colName(), col.cnName(), col.physicalType(), safeLen, safeScale,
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
        jdbcTemplate.update("UPDATE mdl_table_draft SET draft_source = 'STD_UPGRADE' WHERE tenant_id = ? AND model_table_id = ?",
                ctx.tenantId(), modelTableId);
        return true;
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
        jdbcTemplate.update("DELETE FROM mdl_column_draft WHERE tenant_id = ? AND model_table_id = ?", tenantId, modelTableId);
        int order = 1;
        for (ModelColumnInput col : columns) {
            int colOrder = col.colOrder() > 0 ? col.colOrder() : order;
            order++;
            jdbcTemplate.update(conn -> {
                PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO mdl_column_draft
                          (tenant_id, model_table_id, col_order, col_name, cn_name, physical_type,
                           length_val, scale_val, unsigned_flag, nullable, is_pk, auto_increment,
                           default_kind, default_value, on_update_current_ts, biz_description, db_comment,
                           data_element_id, data_element_version, local_classification_id, override_reason)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """);
                ps.setLong(1, tenantId);
                ps.setLong(2, modelTableId);
                ps.setInt(3, colOrder);
                ps.setString(4, col.colName().trim().toLowerCase(Locale.ROOT));
                ps.setString(5, col.cnName());
                ps.setString(6, col.physicalType().trim());
                setNullableInt(ps, 7, col.lengthVal());
                setNullableInt(ps, 8, col.scaleVal());
                ps.setBoolean(9, col.unsignedFlag());
                ps.setBoolean(10, col.isPk() ? false : col.nullable());
                ps.setBoolean(11, col.isPk());
                ps.setBoolean(12, col.autoIncrement());
                ps.setString(13, (col.defaultKind() == null || col.defaultKind().isBlank()) ? "NONE" : col.defaultKind());
                ps.setString(14, col.defaultValue());
                ps.setBoolean(15, col.onUpdateCurrentTs());
                ps.setString(16, col.bizDescription());
                ps.setString(17, col.dbComment());
                setNullableLong(ps, 18, col.dataElementId());
                setNullableInt(ps, 19, col.dataElementVersion());
                setNullableLong(ps, 20, col.localClassificationId());
                ps.setString(21, col.overrideReason());
                return ps;
            });
        }
    }

    private List<ModelColumnInput> loadDraftColumns(long tenantId, long modelTableId) {
        return jdbcTemplate.query("""
                SELECT col_order, col_name, cn_name, physical_type, length_val, scale_val, unsigned_flag,
                       nullable, is_pk, auto_increment, default_kind, default_value, on_update_current_ts,
                       biz_description, db_comment, data_element_id, data_element_version,
                       local_classification_id, override_reason
                FROM mdl_column_draft WHERE tenant_id = ? AND model_table_id = ? ORDER BY col_order ASC
                """, this::mapCol, tenantId, modelTableId);
    }

    private List<ModelColumnInput> loadVersionColumns(long tenantId, long versionId) {
        return jdbcTemplate.query("""
                SELECT col_order, col_name, cn_name, physical_type, length_val, scale_val, unsigned_flag,
                       nullable, is_pk, auto_increment, default_kind, default_value, on_update_current_ts,
                       biz_description, db_comment, data_element_id, data_element_version,
                       local_classification_id, override_reason
                FROM mdl_column_version WHERE tenant_id = ? AND model_table_version_id = ? ORDER BY col_order ASC
                """, this::mapCol, tenantId, versionId);
    }

    private ModelColumnInput mapCol(java.sql.ResultSet rs, int r) throws java.sql.SQLException {
        return new ModelColumnInput(
                rs.getInt("col_order"), rs.getString("col_name"), rs.getString("cn_name"),
                rs.getString("physical_type"), rs.getObject("length_val", Integer.class),
                rs.getObject("scale_val", Integer.class), rs.getBoolean("unsigned_flag"),
                rs.getBoolean("nullable"), rs.getBoolean("is_pk"), rs.getBoolean("auto_increment"),
                rs.getString("default_kind"), rs.getString("default_value"), rs.getBoolean("on_update_current_ts"),
                rs.getString("biz_description"), rs.getString("db_comment"),
                rs.getObject("data_element_id", Long.class), rs.getObject("data_element_version", Integer.class),
                rs.getObject("local_classification_id", Long.class), rs.getString("override_reason")
        );
    }

    public LayerView getLayer(long tenantId, long layerId) {
        List<LayerView> list = jdbcTemplate.query("""
                SELECT id, code, name, enforcement_level, naming_template, require_word_root
                FROM mdl_layer WHERE tenant_id = ? AND id = ?
                """, (rs, r) -> new LayerView(
                rs.getLong("id"), rs.getString("code"), rs.getString("name"),
                rs.getString("enforcement_level"), rs.getString("naming_template"), rs.getBoolean("require_word_root")
        ), tenantId, layerId);
        if (list.isEmpty()) throw new DomainException(HttpStatus.NOT_FOUND, "Layer not found: " + layerId);
        return list.get(0);
    }

    private static void setNullableLong(PreparedStatement ps, int idx, Long val) throws java.sql.SQLException {
        if (val == null) ps.setNull(idx, Types.BIGINT); else ps.setLong(idx, val);
    }

    private static void setNullableInt(PreparedStatement ps, int idx, Integer val) throws java.sql.SQLException {
        if (val == null) ps.setNull(idx, Types.INTEGER); else ps.setInt(idx, val);
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
