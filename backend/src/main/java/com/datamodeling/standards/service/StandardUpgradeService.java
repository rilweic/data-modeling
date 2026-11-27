package com.datamodeling.standards.service;

import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.modeling.service.ModelingService;
import com.datamodeling.modeling.service.ModelingService.DataElementColumnUsage;
import com.datamodeling.standards.domain.StandardModels.CodeSetItemInput;
import com.datamodeling.standards.domain.StandardModels.CodeSetVersionSnapshot;
import com.datamodeling.standards.domain.StandardModels.DataElementVersionSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Phase 3 Data Element impact analysis, risk-tiered batch upgrade wizard,
 * and high-water effective security classification computation.
 */
@Service
public class StandardUpgradeService {

    private static final Logger log = LoggerFactory.getLogger(StandardUpgradeService.class);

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

    private final DataElementService dataElementService;
    private final CodeSetService codeSetService;
    private final WordRootAndClassificationService wordRootService;
    private final ModelingService modelingService;
    private final AuditAndOutboxWriter auditWriter;

    @Autowired
    public StandardUpgradeService(
            DataElementService dataElementService,
            CodeSetService codeSetService,
            WordRootAndClassificationService wordRootService,
            ModelingService modelingService,
            AuditAndOutboxWriter auditWriter
    ) {
        this.dataElementService = dataElementService;
        this.codeSetService = codeSetService;
        this.wordRootService = wordRootService;
        this.modelingService = modelingService;
        this.auditWriter = auditWriter;
    }

    public StandardUpgradeService(
            DataElementService dataElementService,
            WordRootAndClassificationService wordRootService,
            ModelingService modelingService,
            AuditAndOutboxWriter auditWriter
    ) {
        this(dataElementService, null, wordRootService, modelingService, auditWriter);
    }

    public List<ImpactedModelColumn> analyzeImpact(long tenantId, long dataElementId) {
        List<DataElementVersionSnapshot> versions = dataElementService.listVersions(tenantId, dataElementId);
        if (versions.isEmpty()) {
            return List.of();
        }
        DataElementVersionSnapshot latest = versions.get(0);
        Map<Integer, DataElementVersionSnapshot> byVer = new HashMap<>();
        for (DataElementVersionSnapshot v : versions) byVer.put(v.versionNo(), v);

        List<DataElementColumnUsage> usages = modelingService.listDraftColumnsByDataElement(tenantId, dataElementId);

        // Batch-load all referenced classification security levels in one query (avoid N+1)
        Set<Long> classIds = new HashSet<>();
        if (latest.classificationId() != null) classIds.add(latest.classificationId());
        for (DataElementColumnUsage u : usages) {
            if (u.localClassificationId() != null) classIds.add(u.localClassificationId());
        }
        Map<Long, Integer> secLevels = (wordRootService == null || classIds.isEmpty())
                ? Map.of()
                : wordRootService.findSecurityLevels(tenantId, classIds);
        int currentDeSecLevel = latest.classificationId() == null ? 0 : secLevels.getOrDefault(latest.classificationId(), 0);

        // Cache code set version snapshots across columns in this analysis pass
        Map<String, CodeSetVersionSnapshot> csCache = new HashMap<>();
        Map<Integer, UpgradeTier> tierByPinnedVer = new HashMap<>();

        return usages.stream().map(u -> {
            int pinnedVer = u.pinnedVersion();
            int localLevel = u.localClassificationId() == null ? 0 : secLevels.getOrDefault(u.localClassificationId(), 0);
            int effectiveLevel = Math.max(currentDeSecLevel, localLevel);

            DataElementVersionSnapshot pinned = byVer.get(pinnedVer);
            UpgradeTier tier = tierByPinnedVer.computeIfAbsent(
                    pinnedVer, pv -> classifyUpgradeTier(tenantId, pinned, latest, csCache));
            String summary = (pinnedVer == latest.versionNo())
                    ? "已是最新版本 v" + latest.versionNo()
                    : describeDiff(pinned, latest);

            return new ImpactedModelColumn(
                    u.modelTableId(),
                    u.tableName(),
                    u.colName(),
                    pinnedVer,
                    latest.versionNo(),
                    tier,
                    effectiveLevel,
                    summary
            );
        }).toList();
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
        Map<Long, Map<String, Boolean>> safeColsByTable = new LinkedHashMap<>();
        Set<Long> tablesWithNonLosslessOrBreaking = new HashSet<>();

        for (ImpactedModelColumn imp : impacts) {
            if (!targetSet.contains(imp.modelTableId()) || imp.pinnedVersion() >= latest.versionNo()) {
                continue;
            }
            if (imp.upgradeTier() == UpgradeTier.BREAKING_MANUAL_ONLY) {
                skippedBreaking.add(imp.tableName() + "." + imp.colName() + " (" + imp.diffSummary() + ")");
                tablesWithNonLosslessOrBreaking.add(imp.modelTableId());
                continue;
            }
            boolean isLossless = imp.upgradeTier() == UpgradeTier.METADATA_LOSSLESS;
            if (!isLossless) {
                tablesWithNonLosslessOrBreaking.add(imp.modelTableId());
            }
            safeColsByTable.computeIfAbsent(imp.modelTableId(), k -> new LinkedHashMap<>())
                    .put(imp.colName(), isLossless);
        }

        // Auto-publishing a model version requires the SAME RBAC as ModelingController.publishVersion
        // (STANDARD_ADMIN may upgrade drafts, leaving publication to a model owner)
        boolean canPublishModel = RoleGuard.TENANT_ADMIN.equalsIgnoreCase(ctx.roleCode())
                || RoleGuard.WORKSPACE_ADMIN.equalsIgnoreCase(ctx.roleCode())
                || RoleGuard.DW_DEVELOPER.equalsIgnoreCase(ctx.roleCode());

        for (Map.Entry<Long, Map<String, Boolean>> entry : safeColsByTable.entrySet()) {
            long tableId = entry.getKey();
            boolean pureLosslessTable = !tablesWithNonLosslessOrBreaking.contains(tableId);
            boolean wasCleanPublished = pureLosslessTable
                    && !modelingService.hasUnpublishedChanges(ctx.tenantId(), tableId);

            // Delegate to ModelingService with per-column lossless flag so lossless upgrades NEVER mutate physical lengths
            if (modelingService.applyStandardUpgradeToDraft(
                    ctx, tableId, dataElementId, entry.getValue(),
                    latest.versionNo(), latest.lengthVal(), latest.scaleVal())) {
                upgraded++;
                // Spec (architecture-and-mvp.md:191): lossless metadata upgrade auto-publishes a verified METADATA_ONLY
                // version ONLY when the table was clean AND the caller holds model-publish permission.
                if (wasCleanPublished && canPublishModel) {
                    modelingService.publishMetadataOnlyVersion(ctx, tableId);
                }
            }
        }

        BatchUpgradeResult result = new BatchUpgradeResult(upgraded, skippedBreaking);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "BATCH_UPGRADE_DATA_ELEMENT",
                "DATA_ELEMENT", dataElementId + "@v" + latest.versionNo(), null, result, null);
        return result;
    }

    public UpgradeTier classifyUpgradeTier(DataElementVersionSnapshot from, DataElementVersionSnapshot to) {
        return classifyUpgradeTier(0L, from, to, null);
    }

    public UpgradeTier classifyUpgradeTier(long tenantId, DataElementVersionSnapshot from, DataElementVersionSnapshot to) {
        return classifyUpgradeTier(tenantId, from, to, null);
    }

    private UpgradeTier classifyUpgradeTier(
            long tenantId, DataElementVersionSnapshot from, DataElementVersionSnapshot to,
            Map<String, CodeSetVersionSnapshot> csCache
    ) {
        if (from == null || from.versionNo() == to.versionNo()) {
            return UpgradeTier.METADATA_LOSSLESS;
        }

        boolean widenedByCodeSet = false;
        if (!Objects.equals(from.codeSetId(), to.codeSetId())
                || !Objects.equals(from.codeSetVersion(), to.codeSetVersion())) {
            UpgradeTier csTier = classifyCodeSetTransition(tenantId, from.codeSetId(), from.codeSetVersion(),
                    to.codeSetId(), to.codeSetVersion(), csCache);
            if (csTier == UpgradeTier.BREAKING_MANUAL_ONLY) {
                return UpgradeTier.BREAKING_MANUAL_ONLY;
            }
            if (csTier == UpgradeTier.COMPATIBLE_WIDEN) {
                widenedByCodeSet = true;
            }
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
            if (tp > fp || ts > fs || widenedByCodeSet) {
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
        if (!Objects.equals(from.lengthVal(), to.lengthVal()) || !Objects.equals(from.scaleVal(), to.scaleVal()) || widenedByCodeSet) {
            return UpgradeTier.COMPATIBLE_WIDEN;
        }
        return UpgradeTier.METADATA_LOSSLESS;
    }

    private UpgradeTier classifyCodeSetTransition(
            long tenantId, Long fromId, Integer fromVer, Long toId, Integer toVer,
            Map<String, CodeSetVersionSnapshot> csCache
    ) {
        // Removing a code set restriction relaxes allowed values
        if (fromId != null && toId == null) {
            return UpgradeTier.COMPATIBLE_WIDEN;
        }
        // Adding a new code set restriction or switching to a different code set can invalidate existing rows
        if (fromId == null || !Objects.equals(fromId, toId)) {
            return UpgradeTier.BREAKING_MANUAL_ONLY;
        }
        if (codeSetService == null || tenantId <= 0 || fromVer == null || toVer == null) {
            return UpgradeTier.BREAKING_MANUAL_ONLY;
        }
        try {
            CodeSetVersionSnapshot oldCs = loadCodeSetVersion(tenantId, fromId, fromVer, csCache);
            CodeSetVersionSnapshot newCs = loadCodeSetVersion(tenantId, toId, toVer, csCache);
            Set<String> oldCodes = oldCs.items().stream().map(CodeSetItemInput::itemCode).collect(Collectors.toSet());
            Set<String> newCodes = newCs.items().stream().map(CodeSetItemInput::itemCode).collect(Collectors.toSet());
            if (!newCodes.containsAll(oldCodes)) {
                return UpgradeTier.BREAKING_MANUAL_ONLY;
            }
            return newCodes.size() > oldCodes.size()
                    ? UpgradeTier.COMPATIBLE_WIDEN
                    : UpgradeTier.METADATA_LOSSLESS;
        } catch (Exception ex) {
            log.warn("Failed to inspect code set transition {}@v{} -> {}@v{}, treating as BREAKING_MANUAL_ONLY",
                    fromId, fromVer, toId, toVer, ex);
            return UpgradeTier.BREAKING_MANUAL_ONLY;
        }
    }

    private CodeSetVersionSnapshot loadCodeSetVersion(
            long tenantId, long codeSetId, int versionNo, Map<String, CodeSetVersionSnapshot> csCache
    ) {
        if (csCache == null) {
            return codeSetService.getVersion(tenantId, codeSetId, versionNo);
        }
        return csCache.computeIfAbsent(codeSetId + ":" + versionNo,
                k -> codeSetService.getVersion(tenantId, codeSetId, versionNo));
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
}
