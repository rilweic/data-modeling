package com.datamodeling.standards.service;

import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.standards.domain.StandardModels.Classification;
import com.datamodeling.standards.domain.StandardModels.TranslationResult;
import com.datamodeling.standards.domain.StandardModels.WordRoot;
import com.datamodeling.standards.domain.WordRootTranslator;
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
import java.util.Locale;
import java.util.Optional;

@Service
public class WordRootAndClassificationService {

    private final JdbcTemplate jdbcTemplate;
    private final AuditAndOutboxWriter auditWriter;
    private final WordRootTranslator translator = new WordRootTranslator();

    public WordRootAndClassificationService(JdbcTemplate jdbcTemplate, AuditAndOutboxWriter auditWriter) {
        this.jdbcTemplate = jdbcTemplate;
        this.auditWriter = auditWriter;
    }

    public List<WordRoot> listWordRoots(long tenantId, String keyword) {
        if (keyword != null && !keyword.isBlank()) {
            String like = "%" + keyword.trim() + "%";
            return jdbcTemplate.query("""
                    SELECT id, tenant_id, cn_name, en_abbr, en_full, status, updated_at
                    FROM std_word_root
                    WHERE tenant_id = ? AND (cn_name LIKE ? OR en_abbr LIKE ? OR en_full LIKE ?)
                    ORDER BY id DESC
                    """, this::mapWordRoot, tenantId, like, like, like);
        }
        return jdbcTemplate.query("""
                SELECT id, tenant_id, cn_name, en_abbr, en_full, status, updated_at
                FROM std_word_root
                WHERE tenant_id = ?
                ORDER BY id DESC
                """, this::mapWordRoot, tenantId);
    }

    @Transactional
    public WordRoot createWordRoot(RequestContext ctx, String cnName, String enAbbr, String enFull, String status) {
        String normalizedAbbr = enAbbr.trim().toLowerCase(Locale.ROOT);
        String finalStatus = (status == null || status.isBlank()) ? "PUBLISHED" : status.trim().toUpperCase(Locale.ROOT);

        KeyHolder kh = new GeneratedKeyHolder();
        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO std_word_root (tenant_id, cn_name, en_abbr, en_full, status, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, ctx.tenantId());
            ps.setString(2, cnName.trim());
            ps.setString(3, normalizedAbbr);
            ps.setString(4, enFull.trim());
            ps.setString(5, finalStatus);
            ps.setString(6, ctx.actorId());
            ps.setString(7, ctx.actorId());
            return ps;
        }, kh);

        long id = kh.getKey().longValue();
        WordRoot created = getWordRoot(ctx.tenantId(), id);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "CREATE_WORD_ROOT", "WORD_ROOT", String.valueOf(id), null, created, null);
        auditWriter.enqueueOutbox(ctx.tenantId(), "WORD_ROOT", String.valueOf(id), "WORD_ROOT_UPSERTED", created);
        return created;
    }

    @Transactional
    public WordRoot updateWordRootStatus(RequestContext ctx, long id, String status) {
        WordRoot before = getWordRoot(ctx.tenantId(), id);
        String nextStatus = status.trim().toUpperCase(Locale.ROOT);
        jdbcTemplate.update("""
                UPDATE std_word_root SET status = ?, updated_by = ?
                WHERE tenant_id = ? AND id = ?
                """, nextStatus, ctx.actorId(), ctx.tenantId(), id);
        WordRoot after = getWordRoot(ctx.tenantId(), id);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "UPDATE_WORD_ROOT_STATUS", "WORD_ROOT", String.valueOf(id), before, after, null);
        auditWriter.enqueueOutbox(ctx.tenantId(), "WORD_ROOT", String.valueOf(id), "WORD_ROOT_UPSERTED", after);
        return after;
    }

    public Optional<WordRoot> findWordRootByAbbr(long tenantId, String enAbbr) {
        String normalizedAbbr = enAbbr.trim().toLowerCase(Locale.ROOT);
        List<WordRoot> list = jdbcTemplate.query("""
                SELECT id, tenant_id, cn_name, en_abbr, en_full, status, updated_at
                FROM std_word_root
                WHERE tenant_id = ? AND en_abbr = ?
                """, this::mapWordRoot, tenantId, normalizedAbbr);
        return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }

    @Transactional
    public WordRoot updateWordRoot(RequestContext ctx, long id, String cnName, String enFull, String status) {
        WordRoot before = getWordRoot(ctx.tenantId(), id);
        String finalStatus = (status == null || status.isBlank()) ? before.status() : status.trim().toUpperCase(Locale.ROOT);
        jdbcTemplate.update("""
                UPDATE std_word_root
                SET cn_name = ?, en_full = ?, status = ?, updated_by = ?
                WHERE tenant_id = ? AND id = ?
                """, cnName.trim(), enFull.trim(), finalStatus, ctx.actorId(), ctx.tenantId(), id);
        WordRoot after = getWordRoot(ctx.tenantId(), id);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "UPDATE_WORD_ROOT", "WORD_ROOT", String.valueOf(id), before, after, null);
        auditWriter.enqueueOutbox(ctx.tenantId(), "WORD_ROOT", String.valueOf(id), "WORD_ROOT_UPSERTED", after);
        return after;
    }

    public TranslationResult translatePhrase(long tenantId, String chinesePhrase) {
        List<WordRoot> roots = listWordRoots(tenantId, null);
        return translator.translate(chinesePhrase, roots);
    }

    public List<Classification> listClassifications(long tenantId) {
        return jdbcTemplate.query("""
                SELECT id, tenant_id, parent_id, code, name, security_level
                FROM std_classification
                WHERE tenant_id = ?
                ORDER BY security_level ASC, id ASC
                """, (rs, rowNum) -> new Classification(
                rs.getLong("id"),
                rs.getLong("tenant_id"),
                rs.getObject("parent_id", Long.class),
                rs.getString("code"),
                rs.getString("name"),
                rs.getInt("security_level")
        ), tenantId);
    }

    @Transactional
    public Classification createClassification(RequestContext ctx, Long parentId, String code, String name, int securityLevel) {
        if (securityLevel < 1 || securityLevel > 4) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "securityLevel must be between 1 and 4");
        }
        KeyHolder kh = new GeneratedKeyHolder();
        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO std_classification (tenant_id, parent_id, code, name, security_level, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, ctx.tenantId());
            if (parentId == null) ps.setNull(2, java.sql.Types.BIGINT); else ps.setLong(2, parentId);
            ps.setString(3, code.trim());
            ps.setString(4, name.trim());
            ps.setInt(5, securityLevel);
            ps.setString(6, ctx.actorId());
            ps.setString(7, ctx.actorId());
            return ps;
        }, kh);

        long id = kh.getKey().longValue();
        Classification created = new Classification(id, ctx.tenantId(), parentId, code.trim(), name.trim(), securityLevel);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "CREATE_CLASSIFICATION", "CLASSIFICATION", String.valueOf(id), null, created, null);
        return created;
    }

    private WordRoot getWordRoot(long tenantId, long id) {
        List<WordRoot> list = jdbcTemplate.query("""
                SELECT id, tenant_id, cn_name, en_abbr, en_full, status, updated_at
                FROM std_word_root WHERE tenant_id = ? AND id = ?
                """, this::mapWordRoot, tenantId, id);
        if (list.isEmpty()) {
            throw new DomainException(HttpStatus.NOT_FOUND, "Word root not found: " + id);
        }
        return list.get(0);
    }

    private WordRoot mapWordRoot(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        Timestamp ts = rs.getTimestamp("updated_at");
        return new WordRoot(
                rs.getLong("id"),
                rs.getLong("tenant_id"),
                rs.getString("cn_name"),
                rs.getString("en_abbr"),
                rs.getString("en_full"),
                rs.getString("status"),
                ts == null ? null : ts.toLocalDateTime()
        );
    }
}
