package com.datamodeling.standards.service;

import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.standards.domain.StandardModels.CodeSetDraftView;
import com.datamodeling.standards.domain.StandardModels.CodeSetItemInput;
import com.datamodeling.standards.domain.StandardModels.CodeSetSummary;
import com.datamodeling.standards.domain.StandardModels.CodeSetVersionSnapshot;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

@Service
public class CodeSetService {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final AuditAndOutboxWriter auditWriter;

    public CodeSetService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper, AuditAndOutboxWriter auditWriter) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.auditWriter = auditWriter;
    }

    public List<CodeSetSummary> listCodeSets(long tenantId) {
        return jdbcTemplate.query("""
                SELECT c.id, c.tenant_id, c.code, c.name, c.latest_version, c.status, c.deprecated_at,
                       d.lock_version AS draft_lock_version
                FROM std_code_set c
                LEFT JOIN std_code_set_draft d ON d.code_set_id = c.id
                WHERE c.tenant_id = ?
                ORDER BY c.id DESC
                """, (rs, rowNum) -> {
            Timestamp depTs = rs.getTimestamp("deprecated_at");
            Integer draftLock = rs.getObject("draft_lock_version", Integer.class);
            return new CodeSetSummary(
                    rs.getLong("id"),
                    rs.getLong("tenant_id"),
                    rs.getString("code"),
                    rs.getString("name"),
                    rs.getInt("latest_version"),
                    rs.getString("status"),
                    depTs == null ? null : depTs.toLocalDateTime(),
                    draftLock != null,
                    draftLock
            );
        }, tenantId);
    }

    public Optional<Long> findIdByCode(long tenantId, String code) {
        List<Long> ids = jdbcTemplate.query(
                "SELECT id FROM std_code_set WHERE tenant_id = ? AND code = ?",
                (rs, rowNum) -> rs.getLong("id"),
                tenantId, code.trim());
        return ids.isEmpty() ? Optional.empty() : Optional.of(ids.get(0));
    }

    @Transactional
    public CodeSetDraftView createCodeSet(RequestContext ctx, String code, String name, List<CodeSetItemInput> items, String changeSummary) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO std_code_set (tenant_id, code, name, latest_version, status, created_by, updated_by)
                    VALUES (?, ?, ?, 0, 'ACTIVE', ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, ctx.tenantId());
            ps.setString(2, code.trim());
            ps.setString(3, name.trim());
            ps.setString(4, ctx.actorId());
            ps.setString(5, ctx.actorId());
            return ps;
        }, kh);

        long codeSetId = kh.getKey().longValue();
        List<CodeSetItemInput> safeItems = items == null ? List.of() : items;
        jdbcTemplate.update("""
                INSERT INTO std_code_set_draft
                  (tenant_id, code_set_id, name, change_summary, items_json, lock_version, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, 1, ?, ?)
                """, ctx.tenantId(), codeSetId, name.trim(), changeSummary, writeItemsJson(safeItems), ctx.actorId(), ctx.actorId());

        return getDraft(ctx.tenantId(), codeSetId);
    }

    public CodeSetDraftView getDraft(long tenantId, long codeSetId) {
        List<CodeSetDraftView> list = jdbcTemplate.query("""
                SELECT c.id, c.code, d.name, d.change_summary, d.items_json, d.lock_version
                FROM std_code_set c
                JOIN std_code_set_draft d ON d.code_set_id = c.id
                WHERE c.tenant_id = ? AND c.id = ?
                """, (rs, rowNum) -> new CodeSetDraftView(
                rs.getLong("id"),
                rs.getString("code"),
                rs.getString("name"),
                rs.getString("change_summary"),
                readItemsJson(rs.getString("items_json")),
                rs.getInt("lock_version")
        ), tenantId, codeSetId);
        if (list.isEmpty()) {
            throw new DomainException(HttpStatus.NOT_FOUND, "CodeSet draft not found for id: " + codeSetId);
        }
        return list.get(0);
    }

    @Transactional
    public CodeSetDraftView saveDraft(RequestContext ctx, long codeSetId, String name, List<CodeSetItemInput> items,
                                      String changeSummary, int expectedLockVersion) {
        List<CodeSetItemInput> safeItems = items == null ? List.of() : items;
        int updated = jdbcTemplate.update("""
                UPDATE std_code_set_draft
                SET name = ?, change_summary = ?, items_json = ?, lock_version = lock_version + 1, updated_by = ?
                WHERE tenant_id = ? AND code_set_id = ? AND lock_version = ?
                """, name.trim(), changeSummary, writeItemsJson(safeItems), ctx.actorId(), ctx.tenantId(), codeSetId, expectedLockVersion);
        if (updated == 0) {
            throw new DomainException(HttpStatus.CONFLICT, "CodeSet draft was modified concurrently or does not exist");
        }
        return getDraft(ctx.tenantId(), codeSetId);
    }

    @Transactional
    public CodeSetVersionSnapshot publish(RequestContext ctx, long codeSetId) {
        // Lock parent row FIRST before reading draft to prevent TOCTOU race
        Integer latestVer = jdbcTemplate.queryForObject(
                "SELECT latest_version FROM std_code_set WHERE tenant_id = ? AND id = ? FOR UPDATE",
                Integer.class, ctx.tenantId(), codeSetId);
        CodeSetDraftView draft = getDraft(ctx.tenantId(), codeSetId);
        int nextVer = (latestVer == null ? 0 : latestVer) + 1;

        KeyHolder verKh = new GeneratedKeyHolder();
        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO std_code_set_version
                      (tenant_id, code_set_id, version_no, code, name, change_summary, published_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, ctx.tenantId());
            ps.setLong(2, codeSetId);
            ps.setInt(3, nextVer);
            ps.setString(4, draft.code());
            ps.setString(5, draft.name());
            ps.setString(6, draft.changeSummary());
            ps.setString(7, ctx.actorId());
            return ps;
        }, verKh);

        long versionId = verKh.getKey().longValue();
        for (CodeSetItemInput item : draft.items()) {
            jdbcTemplate.update("""
                    INSERT INTO std_code_set_item (tenant_id, code_set_version_id, item_code, item_label, sort_order)
                    VALUES (?, ?, ?, ?, ?)
                    """, ctx.tenantId(), versionId, item.itemCode().trim(), item.itemLabel().trim(), item.sortOrder());
        }

        jdbcTemplate.update("""
                UPDATE std_code_set SET name = ?, latest_version = ?, updated_by = ?
                WHERE tenant_id = ? AND id = ?
                """, draft.name(), nextVer, ctx.actorId(), ctx.tenantId(), codeSetId);

        CodeSetVersionSnapshot snapshot = getVersion(ctx.tenantId(), codeSetId, nextVer);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "PUBLISH_CODE_SET", "CODE_SET",
                codeSetId + "@v" + nextVer, null, snapshot, draft.changeSummary());
        auditWriter.enqueueOutbox(ctx.tenantId(), "CODE_SET", String.valueOf(codeSetId), "CODE_SET_PUBLISHED", snapshot);
        return snapshot;
    }

    public List<CodeSetVersionSnapshot> listVersions(long tenantId, long codeSetId) {
        return jdbcTemplate.query("""
                SELECT id, code_set_id, version_no, code, name, change_summary, published_by, published_at
                FROM std_code_set_version
                WHERE tenant_id = ? AND code_set_id = ?
                ORDER BY version_no DESC
                """, (rs, rowNum) -> {
            long versionId = rs.getLong("id");
            List<CodeSetItemInput> items = jdbcTemplate.query("""
                    SELECT item_code, item_label, sort_order
                    FROM std_code_set_item
                    WHERE tenant_id = ? AND code_set_version_id = ?
                    ORDER BY sort_order ASC, id ASC
                    """, (irs, iRow) -> new CodeSetItemInput(
                    irs.getString("item_code"),
                    irs.getString("item_label"),
                    irs.getInt("sort_order")
            ), tenantId, versionId);
            Timestamp pubTs = rs.getTimestamp("published_at");
            return new CodeSetVersionSnapshot(
                    versionId,
                    rs.getLong("code_set_id"),
                    rs.getInt("version_no"),
                    rs.getString("code"),
                    rs.getString("name"),
                    rs.getString("change_summary"),
                    rs.getString("published_by"),
                    pubTs == null ? null : pubTs.toLocalDateTime(),
                    items
            );
        }, tenantId, codeSetId);
    }

    public CodeSetVersionSnapshot getVersion(long tenantId, long codeSetId, int versionNo) {
        return listVersions(tenantId, codeSetId).stream()
                .filter(v -> v.versionNo() == versionNo)
                .findFirst()
                .orElseThrow(() -> new DomainException(HttpStatus.NOT_FOUND, "CodeSet version not found"));
    }

    @Transactional
    public void deprecate(RequestContext ctx, long codeSetId, String reason) {
        int updated = jdbcTemplate.update("""
                UPDATE std_code_set SET status = 'DEPRECATED', deprecated_at = CURRENT_TIMESTAMP(3), updated_by = ?
                WHERE tenant_id = ? AND id = ?
                """, ctx.actorId(), ctx.tenantId(), codeSetId);
        if (updated == 0) {
            throw new DomainException(HttpStatus.NOT_FOUND, "CodeSet not found: " + codeSetId);
        }
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "DEPRECATE_CODE_SET", "CODE_SET",
                String.valueOf(codeSetId), null, "DEPRECATED", reason);
    }

    private String writeItemsJson(List<CodeSetItemInput> items) {
        try {
            return objectMapper.writeValueAsString(items);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize code set items", e);
        }
    }

    private List<CodeSetItemInput> readItemsJson(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            throw new IllegalStateException("Failed to deserialize code set items", e);
        }
    }
}
