package com.datamodeling.standards.service;

import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.iam.service.ApprovalTargetBinder;
import com.datamodeling.standards.mapper.StdCodeSetDraftMapper;
import com.datamodeling.standards.mapper.StdCodeSetDraftMapper.CodeSetDraftJoinRow;
import com.datamodeling.standards.mapper.StdCodeSetMapper;
import com.datamodeling.standards.mapper.StdDataElementDraftMapper;
import com.datamodeling.standards.mapper.StdDataElementDraftMapper.DataElementDraftJoinRow;
import com.datamodeling.standards.mapper.StdDataElementMapper;
import com.datamodeling.standards.model.entity.StdCodeSetEntity;
import com.datamodeling.standards.model.entity.StdDataElementEntity;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * Standards-module implementation of {@link ApprovalTargetBinder}:
 * 1. Acquires the SAME parent header row lock (FOR UPDATE) used by saveDraft/publish to eliminate concurrent races.
 * 2. Validates existence and blocks DEPRECATED standards.
 * 3. Freezes the exact draft lockVersion + SHA-256 content fingerprint into resourceId ("<id>@d<ver>:<hash16>").
 */
@Component
public class StandardApprovalBinder implements ApprovalTargetBinder {

    private final StdDataElementMapper dataElementMapper;
    private final StdDataElementDraftMapper dataElementDraftMapper;
    private final StdCodeSetMapper codeSetMapper;
    private final StdCodeSetDraftMapper codeSetDraftMapper;

    public StandardApprovalBinder(
            StdDataElementMapper dataElementMapper,
            StdDataElementDraftMapper dataElementDraftMapper,
            StdCodeSetMapper codeSetMapper,
            StdCodeSetDraftMapper codeSetDraftMapper
    ) {
        this.dataElementMapper = dataElementMapper;
        this.dataElementDraftMapper = dataElementDraftMapper;
        this.codeSetMapper = codeSetMapper;
        this.codeSetDraftMapper = codeSetDraftMapper;
    }

    @Override
    public boolean supports(String resourceType) {
        return "DATA_ELEMENT".equalsIgnoreCase(resourceType) || "CODE_SET".equalsIgnoreCase(resourceType);
    }

    @Override
    public String prepareBeforeCreate(long tenantId, long workspaceId, String resourceType, String resourceId) {
        if (resourceId == null || !resourceId.trim().matches("^\\d+$")) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "无效的标准资源 ID: " + resourceId);
        }
        long id = Long.parseLong(resourceId.trim());
        if ("DATA_ELEMENT".equalsIgnoreCase(resourceType)) {
            StdDataElementEntity de = dataElementMapper.selectHeaderForUpdate(tenantId, id);
            if (de == null) {
                throw new DomainException(HttpStatus.NOT_FOUND, "数据元不存在: #" + id);
            }
            if ("DEPRECATED".equalsIgnoreCase(de.getStatus())) {
                throw new DomainException(HttpStatus.CONFLICT, "数据元 #" + id + " 已废弃，禁止发起发布审批");
            }
            DataElementDraftJoinRow draft = dataElementDraftMapper.selectDraftWithCode(tenantId, id);
            if (draft == null) {
                throw new DomainException(HttpStatus.NOT_FOUND, "数据元草稿不存在: #" + id);
            }
            return freezeDataElementDraftKey(id, draft);
        }
        if ("CODE_SET".equalsIgnoreCase(resourceType)) {
            StdCodeSetEntity cs = codeSetMapper.selectHeaderForUpdate(tenantId, id);
            if (cs == null) {
                throw new DomainException(HttpStatus.NOT_FOUND, "码表不存在: #" + id);
            }
            if ("DEPRECATED".equalsIgnoreCase(cs.getStatus())) {
                throw new DomainException(HttpStatus.CONFLICT, "码表 #" + id + " 已废弃，禁止发起发布审批");
            }
            CodeSetDraftJoinRow draft = codeSetDraftMapper.selectDraftWithCode(tenantId, id);
            if (draft == null) {
                throw new DomainException(HttpStatus.NOT_FOUND, "码表草稿不存在: #" + id);
            }
            return freezeCodeSetDraftKey(id, draft);
        }
        return null;
    }

    @Override
    public void bindOnCreate(long tenantId, long workspaceId, String resourceType, String resourceId, long approvalId, String actorId) {
        // Locking, validation, and draft freezing are already completed atomically in prepareBeforeCreate.
    }

    @Override
    public void onDecided(long tenantId, long workspaceId, long approvalId, boolean approved, String actorId) {
        // Decision state & frozen draft fingerprint are verified and atomically consumed during publish().
    }

    public static String freezeDataElementDraftKey(long dataElementId, DataElementDraftJoinRow d) {
        int lockVer = d.getLockVersion() == null ? 1 : d.getLockVersion();
        String canonical = String.join("|",
                String.valueOf(d.getSubjectAreaId()),
                safe(d.getCnName()),
                safe(d.getEnName()),
                safe(d.getLogicalType()),
                String.valueOf(d.getLengthVal()),
                String.valueOf(d.getScaleVal()),
                String.valueOf(Boolean.TRUE.equals(d.getNullableDefault())),
                safe(d.getDefaultValue()),
                String.valueOf(d.getCodeSetId()),
                String.valueOf(d.getCodeSetVersion()),
                String.valueOf(d.getClassificationId()),
                safe(d.getChangeSummary())
        );
        return dataElementId + "@d" + lockVer + ":" + sha256Prefix16(canonical);
    }

    public static String freezeCodeSetDraftKey(long codeSetId, CodeSetDraftJoinRow d) {
        int lockVer = d.getLockVersion() == null ? 1 : d.getLockVersion();
        String canonical = String.join("|",
                safe(d.getName()),
                safe(d.getChangeSummary()),
                safe(d.getItemsJson())
        );
        return codeSetId + "@d" + lockVer + ":" + sha256Prefix16(canonical);
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static String sha256Prefix16(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 16);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
