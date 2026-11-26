package com.datamodeling.standards.service;

import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.standards.domain.StandardModels.DataElementDraftView;
import com.datamodeling.standards.domain.StandardModels.DataElementSummary;
import com.datamodeling.standards.domain.StandardModels.DataElementVersionSnapshot;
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
import java.util.List;
import java.util.Locale;
import java.util.Optional;

@Service
public class DataElementService {

    private final JdbcTemplate jdbcTemplate;
    private final AuditAndOutboxWriter auditWriter;

    public DataElementService(JdbcTemplate jdbcTemplate, AuditAndOutboxWriter auditWriter) {
        this.jdbcTemplate = jdbcTemplate;
        this.auditWriter = auditWriter;
    }

    public record DataElementDraftCommand(
            Long subjectAreaId,
            String cnName,
            String enName,
            String logicalType,
            Integer lengthVal,
            Integer scaleVal,
            boolean nullableDefault,
            String defaultValue,
            Long codeSetId,
            Integer codeSetVersion,
            Long classificationId,
            String changeSummary
    ) {}

    public List<DataElementSummary> listDataElements(long tenantId, String keyword) {
        String baseSql = """
                SELECT e.id, e.tenant_id, e.subject_area_id, e.code, e.cn_name, e.en_name,
                       e.latest_version, e.current_classification_id, e.status,
                       d.lock_version AS draft_lock_version,
                       CASE
                         WHEN e.latest_version = 0 THEN 1
                         WHEN d.id IS NULL THEN 0
                         WHEN NOT (
                           d.cn_name <=> v.cn_name
                           AND d.en_name <=> v.en_name
                           AND d.logical_type <=> v.logical_type
                           AND d.length_val <=> v.length_val
                           AND d.scale_val <=> v.scale_val
                           AND d.nullable_default <=> v.nullable_default
                           AND d.default_value <=> v.default_value
                           AND d.code_set_id <=> v.code_set_id
                           AND d.classification_id <=> v.classification_id
                           AND d.subject_area_id <=> v.subject_area_id
                         ) THEN 1
                         ELSE 0
                       END AS draft_modified
                FROM std_data_element e
                LEFT JOIN std_data_element_draft d ON d.data_element_id = e.id
                LEFT JOIN std_data_element_version v ON v.data_element_id = e.id AND v.version_no = e.latest_version
                WHERE e.tenant_id = ?
                """;
        if (keyword != null && !keyword.isBlank()) {
            String like = "%" + keyword.trim() + "%";
            return jdbcTemplate.query(
                    baseSql + " AND (e.code LIKE ? OR e.cn_name LIKE ? OR e.en_name LIKE ?) ORDER BY e.id DESC",
                    this::mapSummary, tenantId, like, like, like);
        }
        return jdbcTemplate.query(baseSql + " ORDER BY e.id DESC", this::mapSummary, tenantId);
    }

    public Optional<Long> findIdByCode(long tenantId, String code) {
        List<Long> ids = jdbcTemplate.query(
                "SELECT id FROM std_data_element WHERE tenant_id = ? AND code = ?",
                (rs, rowNum) -> rs.getLong("id"),
                tenantId, code.trim());
        return ids.isEmpty() ? Optional.empty() : Optional.of(ids.get(0));
    }

    @Transactional
    public DataElementDraftView createDataElement(RequestContext ctx, String code, DataElementDraftCommand cmd) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO std_data_element
                      (tenant_id, subject_area_id, code, cn_name, en_name, latest_version, current_classification_id, status, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, 0, ?, 'ACTIVE', ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, ctx.tenantId());
            setNullableLong(ps, 2, cmd.subjectAreaId());
            ps.setString(3, code.trim());
            ps.setString(4, cmd.cnName().trim());
            ps.setString(5, cmd.enName().trim().toLowerCase(Locale.ROOT));
            setNullableLong(ps, 6, cmd.classificationId());
            ps.setString(7, ctx.actorId());
            ps.setString(8, ctx.actorId());
            return ps;
        }, kh);

        long deId = kh.getKey().longValue();
        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO std_data_element_draft
                      (tenant_id, data_element_id, subject_area_id, cn_name, en_name, logical_type,
                       length_val, scale_val, nullable_default, default_value, code_set_id, code_set_version,
                       classification_id, change_summary, lock_version, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?)
                    """);
            ps.setLong(1, ctx.tenantId());
            ps.setLong(2, deId);
            setNullableLong(ps, 3, cmd.subjectAreaId());
            ps.setString(4, cmd.cnName().trim());
            ps.setString(5, cmd.enName().trim().toLowerCase(Locale.ROOT));
            ps.setString(6, cmd.logicalType().trim().toUpperCase(Locale.ROOT));
            setNullableInt(ps, 7, cmd.lengthVal());
            setNullableInt(ps, 8, cmd.scaleVal());
            ps.setBoolean(9, cmd.nullableDefault());
            ps.setString(10, cmd.defaultValue());
            setNullableLong(ps, 11, cmd.codeSetId());
            setNullableInt(ps, 12, cmd.codeSetVersion());
            setNullableLong(ps, 13, cmd.classificationId());
            ps.setString(14, cmd.changeSummary());
            ps.setString(15, ctx.actorId());
            ps.setString(16, ctx.actorId());
            return ps;
        });

        return getDraft(ctx.tenantId(), deId);
    }

    public DataElementDraftView getDraft(long tenantId, long dataElementId) {
        List<DataElementDraftView> list = jdbcTemplate.query("""
                SELECT e.id, e.code, d.subject_area_id, d.cn_name, d.en_name, d.logical_type,
                       d.length_val, d.scale_val, d.nullable_default, d.default_value,
                       d.code_set_id, d.code_set_version, d.classification_id, d.change_summary, d.lock_version
                FROM std_data_element e
                JOIN std_data_element_draft d ON d.data_element_id = e.id
                WHERE e.tenant_id = ? AND e.id = ?
                """, (rs, rowNum) -> new DataElementDraftView(
                rs.getLong("id"),
                rs.getString("code"),
                rs.getObject("subject_area_id", Long.class),
                rs.getString("cn_name"),
                rs.getString("en_name"),
                rs.getString("logical_type"),
                rs.getObject("length_val", Integer.class),
                rs.getObject("scale_val", Integer.class),
                rs.getBoolean("nullable_default"),
                rs.getString("default_value"),
                rs.getObject("code_set_id", Long.class),
                rs.getObject("code_set_version", Integer.class),
                rs.getObject("classification_id", Long.class),
                rs.getString("change_summary"),
                rs.getInt("lock_version")
        ), tenantId, dataElementId);
        if (list.isEmpty()) {
            throw new DomainException(HttpStatus.NOT_FOUND, "DataElement draft not found: " + dataElementId);
        }
        return list.get(0);
    }

    @Transactional
    public DataElementDraftView saveDraft(RequestContext ctx, long dataElementId, DataElementDraftCommand cmd, int expectedLockVersion) {
        int updated = jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    UPDATE std_data_element_draft
                    SET subject_area_id = ?, cn_name = ?, en_name = ?, logical_type = ?,
                        length_val = ?, scale_val = ?, nullable_default = ?, default_value = ?,
                        code_set_id = ?, code_set_version = ?, classification_id = ?, change_summary = ?,
                        lock_version = lock_version + 1, updated_by = ?
                    WHERE tenant_id = ? AND data_element_id = ? AND lock_version = ?
                    """);
            setNullableLong(ps, 1, cmd.subjectAreaId());
            ps.setString(2, cmd.cnName().trim());
            ps.setString(3, cmd.enName().trim().toLowerCase(Locale.ROOT));
            ps.setString(4, cmd.logicalType().trim().toUpperCase(Locale.ROOT));
            setNullableInt(ps, 5, cmd.lengthVal());
            setNullableInt(ps, 6, cmd.scaleVal());
            ps.setBoolean(7, cmd.nullableDefault());
            ps.setString(8, cmd.defaultValue());
            setNullableLong(ps, 9, cmd.codeSetId());
            setNullableInt(ps, 10, cmd.codeSetVersion());
            setNullableLong(ps, 11, cmd.classificationId());
            ps.setString(12, cmd.changeSummary());
            ps.setString(13, ctx.actorId());
            ps.setLong(14, ctx.tenantId());
            ps.setLong(15, dataElementId);
            ps.setInt(16, expectedLockVersion);
            return ps;
        });
        if (updated == 0) {
            throw new DomainException(HttpStatus.CONFLICT, "DataElement draft was modified concurrently or does not exist");
        }
        return getDraft(ctx.tenantId(), dataElementId);
    }

    /**
     * Publishes an immutable full snapshot of the Data Element (including code, cn_name, en_name, subject_area_id)
     * so future renames on the header never corrupt historical versions.
     */
    @Transactional
    public DataElementVersionSnapshot publish(RequestContext ctx, long dataElementId) {
        // Lock parent row FIRST before reading draft to prevent TOCTOU race with concurrent saveDraft
        Integer latestVer = jdbcTemplate.queryForObject(
                "SELECT latest_version FROM std_data_element WHERE tenant_id = ? AND id = ? FOR UPDATE",
                Integer.class, ctx.tenantId(), dataElementId);
        DataElementDraftView draft = getDraft(ctx.tenantId(), dataElementId);

        // Validate tenant ownership & reference integrity before publishing immutable snapshot
        validateDraftReferences(ctx.tenantId(), draft);

        int nextVer = (latestVer == null ? 0 : latestVer) + 1;

        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO std_data_element_version
                      (tenant_id, data_element_id, version_no, code, cn_name, en_name, subject_area_id,
                       logical_type, length_val, scale_val, nullable_default, default_value,
                       code_set_id, code_set_version, classification_id, change_summary, published_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """);
            ps.setLong(1, ctx.tenantId());
            ps.setLong(2, dataElementId);
            ps.setInt(3, nextVer);
            ps.setString(4, draft.code());
            ps.setString(5, draft.cnName());
            ps.setString(6, draft.enName());
            setNullableLong(ps, 7, draft.subjectAreaId());
            ps.setString(8, draft.logicalType());
            setNullableInt(ps, 9, draft.lengthVal());
            setNullableInt(ps, 10, draft.scaleVal());
            ps.setBoolean(11, draft.nullableDefault());
            ps.setString(12, draft.defaultValue());
            setNullableLong(ps, 13, draft.codeSetId());
            setNullableInt(ps, 14, draft.codeSetVersion());
            setNullableLong(ps, 15, draft.classificationId());
            ps.setString(16, draft.changeSummary());
            ps.setString(17, ctx.actorId());
            return ps;
        });

        // Update header latest pointers & current effective classification
        jdbcTemplate.update("""
                UPDATE std_data_element
                SET subject_area_id = ?, cn_name = ?, en_name = ?, latest_version = ?,
                    current_classification_id = ?, updated_by = ?
                WHERE tenant_id = ? AND id = ?
                """, draft.subjectAreaId(), draft.cnName(), draft.enName(), nextVer,
                draft.classificationId(), ctx.actorId(), ctx.tenantId(), dataElementId);

        DataElementVersionSnapshot snapshot = getVersion(ctx.tenantId(), dataElementId, nextVer);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "PUBLISH_DATA_ELEMENT", "DATA_ELEMENT",
                dataElementId + "@v" + nextVer, null, snapshot, draft.changeSummary());
        auditWriter.enqueueOutbox(ctx.tenantId(), "DATA_ELEMENT", String.valueOf(dataElementId), "DATA_ELEMENT_PUBLISHED", snapshot);
        return snapshot;
    }

    public List<DataElementVersionSnapshot> listVersions(long tenantId, long dataElementId) {
        return jdbcTemplate.query("""
                SELECT id, data_element_id, version_no, code, cn_name, en_name, subject_area_id,
                       logical_type, length_val, scale_val, nullable_default, default_value,
                       code_set_id, code_set_version, classification_id, change_summary, published_by, published_at
                FROM std_data_element_version
                WHERE tenant_id = ? AND data_element_id = ?
                ORDER BY version_no DESC
                """, (rs, rowNum) -> {
            Timestamp pubTs = rs.getTimestamp("published_at");
            return new DataElementVersionSnapshot(
                    rs.getLong("id"),
                    rs.getLong("data_element_id"),
                    rs.getInt("version_no"),
                    rs.getString("code"),
                    rs.getString("cn_name"),
                    rs.getString("en_name"),
                    rs.getObject("subject_area_id", Long.class),
                    rs.getString("logical_type"),
                    rs.getObject("length_val", Integer.class),
                    rs.getObject("scale_val", Integer.class),
                    rs.getBoolean("nullable_default"),
                    rs.getString("default_value"),
                    rs.getObject("code_set_id", Long.class),
                    rs.getObject("code_set_version", Integer.class),
                    rs.getObject("classification_id", Long.class),
                    rs.getString("change_summary"),
                    rs.getString("published_by"),
                    pubTs == null ? null : pubTs.toLocalDateTime()
            );
        }, tenantId, dataElementId);
    }

    public DataElementVersionSnapshot getVersion(long tenantId, long dataElementId, int versionNo) {
        return listVersions(tenantId, dataElementId).stream()
                .filter(v -> v.versionNo() == versionNo)
                .findFirst()
                .orElseThrow(() -> new DomainException(HttpStatus.NOT_FOUND, "DataElement version not found"));
    }

    @Transactional
    public void deprecate(RequestContext ctx, long dataElementId, String reason) {
        int updated = jdbcTemplate.update("""
                UPDATE std_data_element SET status = 'DEPRECATED', deprecated_at = CURRENT_TIMESTAMP(3), updated_by = ?
                WHERE tenant_id = ? AND id = ?
                """, ctx.actorId(), ctx.tenantId(), dataElementId);
        if (updated == 0) {
            throw new DomainException(HttpStatus.NOT_FOUND, "DataElement not found: " + dataElementId);
        }
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "DEPRECATE_DATA_ELEMENT", "DATA_ELEMENT",
                String.valueOf(dataElementId), null, "DEPRECATED", reason);
    }

    private void validateDraftReferences(long tenantId, DataElementDraftView draft) {
        if (draft.lengthVal() != null && draft.lengthVal() < 0) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "数据元长度/精度不能为负数");
        }
        if ("DECIMAL".equalsIgnoreCase(draft.logicalType()) || "NUMERIC".equalsIgnoreCase(draft.logicalType())) {
            int p = draft.lengthVal() == null ? 10 : draft.lengthVal();
            int s = draft.scaleVal() == null ? 0 : draft.scaleVal();
            if (p <= 0 || s < 0 || s > p) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "DECIMAL 精度/标度无效：(" + p + "," + s + ")");
            }
        }
        if (draft.codeSetId() != null) {
            if (draft.codeSetVersion() == null || draft.codeSetVersion() <= 0) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "关联码表必须指定已发布的码表版本号");
            }
            Integer cnt = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM std_code_set_version WHERE tenant_id = ? AND code_set_id = ? AND version_no = ?",
                    Integer.class, tenantId, draft.codeSetId(), draft.codeSetVersion());
            if (cnt == null || cnt == 0) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "引用的码表或版本不存在或不属于当前租户");
            }
        }
        if (draft.classificationId() != null) {
            Integer cnt = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM std_classification WHERE tenant_id = ? AND id = ?",
                    Integer.class, tenantId, draft.classificationId());
            if (cnt == null || cnt == 0) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "引用的分类分级不存在或不属于当前租户");
            }
        }
        if (draft.subjectAreaId() != null) {
            Integer cnt = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM mdl_subject_area WHERE tenant_id = ? AND id = ?",
                    Integer.class, tenantId, draft.subjectAreaId());
            if (cnt == null || cnt == 0) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "引用的主题域不存在或不属于当前租户");
            }
        }
    }

    private DataElementSummary mapSummary(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        Integer draftLock = rs.getObject("draft_lock_version", Integer.class);
        return new DataElementSummary(
                rs.getLong("id"),
                rs.getLong("tenant_id"),
                rs.getObject("subject_area_id", Long.class),
                rs.getString("code"),
                rs.getString("cn_name"),
                rs.getString("en_name"),
                rs.getInt("latest_version"),
                rs.getObject("current_classification_id", Long.class),
                rs.getString("status"),
                draftLock != null,
                draftLock,
                rs.getInt("draft_modified") == 1
        );
    }

    private static void setNullableLong(PreparedStatement ps, int idx, Long val) throws java.sql.SQLException {
        if (val == null) ps.setNull(idx, Types.BIGINT); else ps.setLong(idx, val);
    }

    private static void setNullableInt(PreparedStatement ps, int idx, Integer val) throws java.sql.SQLException {
        if (val == null) ps.setNull(idx, Types.INTEGER); else ps.setInt(idx, val);
    }
}
