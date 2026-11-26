package com.datamodeling.standards.domain;

import java.time.LocalDateTime;
import java.util.List;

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
            String status,
            LocalDateTime updatedAt
    ) {}

    public record TranslationResult(
            String enName,
            List<WordRoot> matchedRoots,
            List<String> unmatchedSegments
    ) {}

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
            String code,
            String name,
            String changeSummary,
            List<CodeSetItemInput> items,
            int lockVersion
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
            boolean draftModified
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
