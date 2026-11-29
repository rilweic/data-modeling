package com.datamodeling.standards.domain;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Domain DTOs & Snapshots for the Data Standards module.
 */
public final class StandardModels {

    private StandardModels() {}

    public record WordRoot(
            long id,
            long tenantId,
            String cnName,
            String enAbbr,
            String enFull,
            String category,
            String status,
            LocalDateTime updatedAt
    ) {
        public WordRoot(long id, long tenantId, String cnName, String enAbbr, String enFull, String status, LocalDateTime updatedAt) {
            this(id, tenantId, cnName, enAbbr, enFull, "COMMON", status, updatedAt);
        }
    }

    public record WordRootPageResult(
            List<WordRoot> items,
            long total,
            int page,
            int size,
            long filteredTotal,
            Map<String, Long> filteredCategoryCounts,
            Map<String, Long> totalCategoryCounts
    ) {}

    public record WordRootCategory(
            long id,
            long tenantId,
            String code,
            String name,
            int sortOrder
    ) {}

    public record CodeSetCategory(
            long id,
            long tenantId,
            Long parentId,
            String code,
            String name,
            int sortOrder
    ) {}

    public record TranslationSegment(
            String text,
            boolean matched,
            String enAbbr,
            String enFull,
            Long wordRootId
    ) {}

    public record TranslationResult(
            String enName,
            String enFullName,
            List<WordRoot> matchedRoots,
            List<String> unmatchedSegments,
            List<TranslationSegment> segments
    ) {
        public TranslationResult(String enName, List<WordRoot> matchedRoots, List<String> unmatchedSegments) {
            this(enName, enName, matchedRoots, unmatchedSegments, List.of());
        }
    }

    public record Classification(
            long id,
            long tenantId,
            Long parentId,
            String code,
            String name,
            int securityLevel
    ) {}

    public record CodeSetItemInput(
            String itemCode,
            String itemLabel,
            int sortOrder
    ) {}

    public record CodeSetSummary(
            long id,
            long tenantId,
            Long categoryId,
            String code,
            String name,
            int latestVersion,
            String status,
            LocalDateTime deprecatedAt,
            boolean hasDraft,
            Integer draftLockVersion
    ) {}

    public record CodeSetDraftView(
            long codeSetId,
            Long categoryId,
            String code,
            String name,
            String changeSummary,
            List<CodeSetItemInput> items,
            int lockVersion
    ) {}

    public record CodeSetReferenceView(
            long dataElementId,
            String code,
            String cnName,
            String enName,
            int latestVersion,
            boolean referencedInDraft,
            Integer draftCodeSetVersion,
            boolean referencedInPublished,
            Integer publishedCodeSetVersion,
            // 兼容字段：等同 draftCodeSetVersion，保持旧客户端序列化字段不变（§3）
            @Deprecated
            Integer boundCodeSetVersion,
            String status
    ) {}

    public record BatchStandardActionItem(
            long id,
            String code,
            String name,
            String outcome,
            String message
    ) {}

    public record BatchStandardPublishResult(
            int totalRequested,
            int succeededCount,
            int skippedCount,
            int failedCount,
            List<BatchStandardActionItem> items
    ) {}

    public record CodeSetVersionSnapshot(
            long id,
            long codeSetId,
            int versionNo,
            String code,
            String name,
            String changeSummary,
            String publishedBy,
            LocalDateTime publishedAt,
            List<CodeSetItemInput> items
    ) {}

    public record DataElementSummary(
            long id,
            long tenantId,
            Long subjectAreaId,
            String code,
            String cnName,
            String enName,
            int latestVersion,
            Long currentClassificationId,
            String status,
            boolean hasDraft,
            Integer draftLockVersion,
            boolean draftModified,
            String logicalType,
            Integer lengthVal,
            Integer scaleVal,
            Boolean nullableDefault
    ) {}

    public record DataElementDraftView(
            long dataElementId,
            String code,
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
            String changeSummary,
            int lockVersion
    ) {}

    public record DataElementVersionSnapshot(
            long id,
            long dataElementId,
            int versionNo,
            String code,
            String cnName,
            String enName,
            Long subjectAreaId,
            String logicalType,
            Integer lengthVal,
            Integer scaleVal,
            boolean nullableDefault,
            String defaultValue,
            Long codeSetId,
            Integer codeSetVersion,
            Long classificationId,
            String changeSummary,
            String publishedBy,
            LocalDateTime publishedAt
    ) {}

    public record ExcelImportError(
            int rowNo,
            String identifier,
            String message
    ) {}

    public record ExcelImportResult(
            int totalRows,
            int createdCount,
            int updatedCount,
            int skippedCount,
            int failedCount,
            List<ExcelImportError> errors
    ) {}
}
