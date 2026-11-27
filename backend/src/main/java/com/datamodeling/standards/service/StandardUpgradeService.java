package com.datamodeling.standards.service;

import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.modeling.service.ModelingService;
import com.datamodeling.modeling.service.ModelingService.DataElementColumnUsage;
import com.datamodeling.standards.domain.StandardModels.CodeSetItemInput;
import com.datamodeling.standards.domain.StandardModels.CodeSetVersionSnapshot;
import com.datamodeling.standards.domain.StandardModels.DataElementVersionSnapshot;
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

        int currentDeSecLevel = lookupSecurityLevel(tenantId, latest.classificationId());

        List<DataElementColumnUsage> usages = modelingService.listDraftColumnsByDataElement(tenantId, dataElementId);
        return usages.stream().map(u -> {
            int pinnedVer = u.pinnedVersion();
            int localLevel = lookupSecurityLevel(tenantId, u.localClassificationId());
            int effectiveLevel = Math.max(currentDeSecLevel, localLevel);

            DataElementVersionSnapshot pinned = byVer.get(pinnedVer);
            UpgradeTier tier = classifyUpgradeTier(tenantId, pinned, latest);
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
        Map<Long, Set<String>> safeColsByTable = new LinkedHashMap<>();

        for (ImpactedModelColumn imp : impacts) {
            if (!targetSet.contains(imp.modelTableId()) || imp.pinnedVersion() >= latest.versionNo()) {
                continue;
            }
            if (imp.upgradeTier() == UpgradeTier.BREAKING_MANUAL_ONLY) {
                skippedBreaking.add(imp.tableName() + "." + imp.colName() + " (" + imp.diffSummary() + ")");
                continue;
            }
            safeColsByTable.computeIfAbsent(imp.modelTableId(), k -> new LinkedHashSet<>()).add(imp.colName());
        }

        for (Map.Entry<Long, Set<String>> entry : safeColsByTable.entrySet()) {
            // Delegate to ModelingService with ONLY the verified non-breaking columns for this table!
            if (modelingService.applyStandardUpgradeToDraft(
                    ctx, entry.getKey(), dataElementId, entry.getValue(),
                    latest.versionNo(), latest.lengthVal(), latest.scaleVal())) {
                upgraded++;
            }
        }

        BatchUpgradeResult result = new BatchUpgradeResult(upgraded, skippedBreaking);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "BATCH_UPGRADE_DATA_ELEMENT",
                "DATA_ELEMENT", dataElementId + "@v" + latest.versionNo(), null, result, null);
        return result;
    }

    public UpgradeTier classifyUpgradeTier(DataElementVersionSnapshot from, DataElementVersionSnapshot to) {
        return classifyUpgradeTier(0L, from, to);
    }

    public UpgradeTier classifyUpgradeTier(long tenantId, DataElementVersionSnapshot from, DataElementVersionSnapshot to) {
        if (from == null || from.versionNo() == to.versionNo()) {
            return UpgradeTier.METADATA_LOSSLESS;
        }

        boolean widenedByCodeSet = false;
        if (!Objects.equals(from.codeSetId(), to.codeSetId())
                || !Objects.equals(from.codeSetVersion(), to.codeSetVersion())) {
            UpgradeTier csTier = classifyCodeSetTransition(tenantId, from.codeSetId(), from.codeSetVersion(),
                    to.codeSetId(), to.codeSetVersion());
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
            long tenantId, Long fromId, Integer fromVer, Long toId, Integer toVer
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
            CodeSetVersionSnapshot oldCs = codeSetService.getVersion(tenantId, fromId, fromVer);
            CodeSetVersionSnapshot newCs = codeSetService.getVersion(tenantId, toId, toVer);
            Set<String> oldCodes = oldCs.items().stream().map(CodeSetItemInput::itemCode).collect(Collectors.toSet());
            Set<String> newCodes = newCs.items().stream().map(CodeSetItemInput::itemCode).collect(Collectors.toSet());
            if (!newCodes.containsAll(oldCodes)) {
                return UpgradeTier.BREAKING_MANUAL_ONLY;
            }
            return newCodes.size() > oldCodes.size()
                    ? UpgradeTier.COMPATIBLE_WIDEN
                    : UpgradeTier.METADATA_LOSSLESS;
        } catch (Exception ex) {
            return UpgradeTier.BREAKING_MANUAL_ONLY;
        }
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
        if (classificationId == null || wordRootService == null) return 0;
        return wordRootService.findSecurityLevel(tenantId, classificationId);
    }
}
