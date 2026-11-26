package com.datamodeling.standards.service;

import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.modeling.service.ModelingService;
import com.datamodeling.standards.domain.StandardModels.DataElementVersionSnapshot;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Phase 3 Data Element impact analysis, risk-tiered batch upgrade wizard,
 * and high-water effective security classification computation.
 */
@Service
public class StandardUpgradeService {

    public enum UpgradeTier {
        METADATA_LOSSLESS,
        COMPATIBLE_WIDEN,
        BREAKING_MANUAL_ONLY
    }

    public record ImpactedModelColumn(
            long modelTableId,
            String tableName,
            String colName,
            int pinnedVersion,
            int latestVersion,
            UpgradeTier upgradeTier,
            int effectiveSecurityLevel,
            String diffSummary
    ) {}

    public record BatchUpgradeResult(
            int upgradedTables,
            List<String> skippedBreakingTables
    ) {}

    private final JdbcTemplate jdbcTemplate;
    private final DataElementService dataElementService;
    private final ModelingService modelingService;
    private final AuditAndOutboxWriter auditWriter;

    public StandardUpgradeService(
            JdbcTemplate jdbcTemplate,
            DataElementService dataElementService,
            ModelingService modelingService,
            AuditAndOutboxWriter auditWriter
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.dataElementService = dataElementService;
        this.modelingService = modelingService;
        this.auditWriter = auditWriter;
    }

    public List<ImpactedModelColumn> analyzeImpact(long tenantId, long dataElementId) {
        List<DataElementVersionSnapshot> versions = dataElementService.listVersions(tenantId, dataElementId);
        if (versions.isEmpty()) {
            return List.of();
        }
        DataElementVersionSnapshot latest = versions.get(0);
        Map<Integer, DataElementVersionSnapshot> byVer = new HashMap<>();
        for (DataElementVersionSnapshot v : versions) byVer.put(v.versionNo(), v);

        int currentDeSecLevel = lookupSecurityLevel(tenantId, latest.classificationId());

        return jdbcTemplate.query("""
                SELECT c.model_table_id, t.table_name, c.col_name, c.data_element_version, c.local_classification_id
                FROM mdl_column_draft c
                JOIN mdl_table t ON t.id = c.model_table_id
                WHERE c.tenant_id = ? AND c.data_element_id = ?
                ORDER BY t.table_name ASC, c.col_name ASC
                """, (rs, r) -> {
            int pinnedVer = rs.getInt("data_element_version");
            Long localClassId = rs.getObject("local_classification_id", Long.class);
            int localLevel = lookupSecurityLevel(tenantId, localClassId);
            int effectiveLevel = Math.max(currentDeSecLevel, localLevel);

            DataElementVersionSnapshot pinned = byVer.get(pinnedVer);
            UpgradeTier tier = classifyUpgradeTier(pinned, latest);
            String summary = (pinnedVer == latest.versionNo())
                    ? "已是最新版本 v" + latest.versionNo()
                    : describeDiff(pinned, latest);

            return new ImpactedModelColumn(
                    rs.getLong("model_table_id"),
                    rs.getString("table_name"),
                    rs.getString("col_name"),
                    pinnedVer,
                    latest.versionNo(),
                    tier,
                    effectiveLevel,
                    summary
            );
        }, tenantId, dataElementId);
    }

    @Transactional
    public BatchUpgradeResult batchUpgrade(RequestContext ctx, long dataElementId, List<Long> modelTableIds) {
        if (modelTableIds == null || modelTableIds.isEmpty()) {
            return new BatchUpgradeResult(0, List.of());
        }
        List<DataElementVersionSnapshot> versions = dataElementService.listVersions(ctx.tenantId(), dataElementId);
        if (versions.isEmpty()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "该数据元尚未发布任何版本");
        }
        DataElementVersionSnapshot latest = versions.get(0);
        List<ImpactedModelColumn> impacts = analyzeImpact(ctx.tenantId(), dataElementId);

        Set<Long> targetSet = new HashSet<>(modelTableIds);
        int upgraded = 0;
        List<String> skippedBreaking = new ArrayList<>();

        for (ImpactedModelColumn imp : impacts) {
            if (!targetSet.contains(imp.modelTableId()) || imp.pinnedVersion() >= latest.versionNo()) {
                continue;
            }
            if (imp.upgradeTier() == UpgradeTier.BREAKING_MANUAL_ONLY) {
                skippedBreaking.add(imp.tableName() + "." + imp.colName() + " (" + imp.diffSummary() + ")");
                continue;
            }
            // Delegate to ModelingService so validation, optimistic lock, and non-shrinking rules are enforced!
            if (modelingService.applyStandardUpgradeToDraft(
                    ctx, imp.modelTableId(), dataElementId, latest.versionNo(), latest.lengthVal(), latest.scaleVal())) {
                upgraded++;
            }
        }

        BatchUpgradeResult result = new BatchUpgradeResult(upgraded, skippedBreaking);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "BATCH_UPGRADE_DATA_ELEMENT",
                "DATA_ELEMENT", dataElementId + "@v" + latest.versionNo(), null, result, null);
        return result;
    }

    public UpgradeTier classifyUpgradeTier(DataElementVersionSnapshot from, DataElementVersionSnapshot to) {
        if (from == null || from.versionNo() == to.versionNo()) {
            return UpgradeTier.METADATA_LOSSLESS;
        }
        if (!Objects.equals(from.logicalType(), to.logicalType())) {
            return UpgradeTier.BREAKING_MANUAL_ONLY;
        }
        if ("DECIMAL".equalsIgnoreCase(from.logicalType()) || "NUMERIC".equalsIgnoreCase(from.logicalType())) {
            int fp = from.lengthVal() == null ? 10 : from.lengthVal();
            int fs = from.scaleVal() == null ? 0 : from.scaleVal();
            int tp = to.lengthVal() == null ? 10 : to.lengthVal();
            int ts = to.scaleVal() == null ? 0 : to.scaleVal();
            // Integer digits capacity MUST NOT shrink (e.g., DECIMAL(10,2) -> DECIMAL(10,4) shrinks int digits 8 -> 6!)
            if (tp < fp || ts < fs || (tp - ts) < (fp - fs)) {
                return UpgradeTier.BREAKING_MANUAL_ONLY;
            }
            if (tp > fp || ts > fs) {
                return UpgradeTier.COMPATIBLE_WIDEN;
            }
            return UpgradeTier.METADATA_LOSSLESS;
        }
        if (from.lengthVal() != null && to.lengthVal() != null && to.lengthVal() < from.lengthVal()) {
            return UpgradeTier.BREAKING_MANUAL_ONLY;
        }
        if (from.scaleVal() != null && to.scaleVal() != null && to.scaleVal() < from.scaleVal()) {
            return UpgradeTier.BREAKING_MANUAL_ONLY;
        }
        if (!Objects.equals(from.lengthVal(), to.lengthVal()) || !Objects.equals(from.scaleVal(), to.scaleVal())) {
            return UpgradeTier.COMPATIBLE_WIDEN;
        }
        return UpgradeTier.METADATA_LOSSLESS;
    }

    private String describeDiff(DataElementVersionSnapshot from, DataElementVersionSnapshot to) {
        if (from == null) return "v? -> v" + to.versionNo();
        List<String> diffs = new ArrayList<>();
        if (!Objects.equals(from.logicalType(), to.logicalType())) {
            diffs.add("类型 " + from.logicalType() + " → " + to.logicalType());
        }
        if (!Objects.equals(from.lengthVal(), to.lengthVal()) || !Objects.equals(from.scaleVal(), to.scaleVal())) {
            diffs.add("长度/精度 (" + from.lengthVal() + "," + from.scaleVal() + ") → (" + to.lengthVal() + "," + to.scaleVal() + ")");
        }
        if (!Objects.equals(from.classificationId(), to.classificationId())) {
            diffs.add("分类分级变更");
        }
        if (diffs.isEmpty()) {
            diffs.add("仅元数据/名称/说明更新");
        }
        return String.join("；", diffs);
    }

    private int lookupSecurityLevel(long tenantId, Long classificationId) {
        if (classificationId == null) return 0;
        List<Integer> list = jdbcTemplate.queryForList(
                "SELECT security_level FROM std_classification WHERE tenant_id = ? AND id = ?",
                Integer.class, tenantId, classificationId);
        return list.isEmpty() ? 0 : list.get(0);
    }
}
