package com.datamodeling.standards.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.iam.service.EnvironmentService;
import com.datamodeling.iam.service.GovernanceAndUserService;
import com.datamodeling.modeling.service.SubjectAreaQueryService;
import com.datamodeling.standards.domain.StandardModels.BatchStandardActionItem;
import com.datamodeling.standards.domain.StandardModels.BatchStandardPublishResult;
import com.datamodeling.standards.domain.StandardModels.DataElementDraftView;
import com.datamodeling.standards.domain.StandardModels.DataElementSummary;
import com.datamodeling.standards.domain.StandardModels.DataElementVersionSnapshot;
import com.datamodeling.standards.mapper.StdDataElementDraftMapper;
import com.datamodeling.standards.mapper.StdDataElementDraftMapper.DataElementDraftJoinRow;
import com.datamodeling.standards.mapper.StdDataElementMapper;
import com.datamodeling.standards.mapper.StdDataElementVersionMapper;
import com.datamodeling.standards.model.entity.StdDataElementDraftEntity;
import com.datamodeling.standards.model.entity.StdDataElementEntity;
import com.datamodeling.standards.model.entity.StdDataElementVersionEntity;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;

@Slf4j
@Service
public class DataElementService {

    private final StdDataElementMapper dataElementMapper;
    private final StdDataElementDraftMapper dataElementDraftMapper;
    private final StdDataElementVersionMapper dataElementVersionMapper;
    private final CodeSetService codeSetService;
    private final WordRootAndClassificationService wordRootService;
    private final SubjectAreaQueryService subjectAreaQueryService;
    private final EnvironmentService environmentService;
    private final GovernanceAndUserService governanceService;
    private final AuditAndOutboxWriter auditWriter;
    private final TransactionTemplate itemTransaction;

    public DataElementService(
            StdDataElementMapper dataElementMapper,
            StdDataElementDraftMapper dataElementDraftMapper,
            StdDataElementVersionMapper dataElementVersionMapper,
            CodeSetService codeSetService,
            WordRootAndClassificationService wordRootService,
            SubjectAreaQueryService subjectAreaQueryService,
            EnvironmentService environmentService,
            GovernanceAndUserService governanceService,
            AuditAndOutboxWriter auditWriter,
            PlatformTransactionManager transactionManager
    ) {
        this.dataElementMapper = dataElementMapper;
        this.dataElementDraftMapper = dataElementDraftMapper;
        this.dataElementVersionMapper = dataElementVersionMapper;
        this.codeSetService = codeSetService;
        this.wordRootService = wordRootService;
        this.subjectAreaQueryService = subjectAreaQueryService;
        this.environmentService = environmentService;
        this.governanceService = governanceService;
        this.auditWriter = auditWriter;
        this.itemTransaction = BatchPublishSupport.nestedTransactionTemplate(transactionManager);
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
        String like = (keyword != null && !keyword.isBlank()) ? "%" + keyword.trim() + "%" : null;
        return dataElementMapper.listDataElementSummaries(tenantId, like).stream()
                .map(r -> new DataElementSummary(
                        r.getId(),
                        r.getTenantId(),
                        r.getSubjectAreaId(),
                        r.getCode(),
                        r.getCnName(),
                        r.getEnName(),
                        r.getLatestVersion() == null ? 0 : r.getLatestVersion(),
                        r.getCurrentClassificationId(),
                        r.getStatus(),
                        r.getDraftLockVersion() != null,
                        r.getDraftLockVersion(),
                        r.getDraftModified() != null && r.getDraftModified() == 1,
                        r.getLogicalType(),
                        r.getLengthVal(),
                        r.getScaleVal(),
                        r.getNullableDefault()
                ))
                .toList();
    }

    public Optional<Long> findIdByCode(long tenantId, String code) {
        StdDataElementEntity entity = dataElementMapper.selectOne(Wrappers.<StdDataElementEntity>lambdaQuery()
                .select(StdDataElementEntity::getId)
                .eq(StdDataElementEntity::getTenantId, tenantId)
                .eq(StdDataElementEntity::getCode, code.trim())
                .last("LIMIT 1"));
        return entity == null ? Optional.empty() : Optional.of(entity.getId());
    }

    public Integer findLatestVersion(long tenantId, long dataElementId) {
        StdDataElementEntity entity = dataElementMapper.selectOne(Wrappers.<StdDataElementEntity>lambdaQuery()
                .select(StdDataElementEntity::getLatestVersion)
                .eq(StdDataElementEntity::getTenantId, tenantId)
                .eq(StdDataElementEntity::getId, dataElementId)
                .last("LIMIT 1"));
        return entity == null ? null : entity.getLatestVersion();
    }

    public Map<Long, Integer> findLatestVersions(long tenantId, Collection<Long> dataElementIds) {
        if (dataElementIds == null || dataElementIds.isEmpty()) {
            return Map.of();
        }
        Set<Long> uniqueIds = new HashSet<>(dataElementIds);
        List<StdDataElementEntity> list = dataElementMapper.selectList(Wrappers.<StdDataElementEntity>lambdaQuery()
                .select(StdDataElementEntity::getId, StdDataElementEntity::getLatestVersion)
                .eq(StdDataElementEntity::getTenantId, tenantId)
                .in(StdDataElementEntity::getId, uniqueIds));
        Map<Long, Integer> result = new HashMap<>(list.size());
        for (StdDataElementEntity e : list) {
            if (e.getLatestVersion() != null) {
                result.put(e.getId(), e.getLatestVersion());
            }
        }
        return result;
    }

    @Transactional
    public DataElementDraftView createDataElement(RequestContext ctx, String code, DataElementDraftCommand cmd) {
        String cleanCode = code.trim();
        String cleanCnName = cmd.cnName().trim();
        String cleanEnName = cmd.enName().trim().toLowerCase(Locale.ROOT);
        ensureDataElementUnique(ctx.tenantId(), null, cleanCode, cleanCnName, cleanEnName);

        StdDataElementEntity de = new StdDataElementEntity();
        de.setTenantId(ctx.tenantId());
        de.setSubjectAreaId(cmd.subjectAreaId());
        de.setCode(cleanCode);
        de.setCnName(cleanCnName);
        de.setEnName(cleanEnName);
        de.setLatestVersion(0);
        de.setCurrentClassificationId(cmd.classificationId());
        de.setStatus("ACTIVE");
        de.setCreatedBy(ctx.actorId());
        de.setUpdatedBy(ctx.actorId());
        try {
            dataElementMapper.insert(de);

            long deId = de.getId();
            StdDataElementDraftEntity draft = new StdDataElementDraftEntity();
            draft.setTenantId(ctx.tenantId());
            draft.setDataElementId(deId);
            draft.setSubjectAreaId(cmd.subjectAreaId());
            draft.setCnName(cleanCnName);
            draft.setEnName(cleanEnName);
            draft.setLogicalType(cmd.logicalType().trim().toUpperCase(Locale.ROOT));
            draft.setLengthVal(cmd.lengthVal());
            draft.setScaleVal(cmd.scaleVal());
            draft.setNullableDefault(cmd.nullableDefault());
            draft.setDefaultValue(cmd.defaultValue());
            draft.setCodeSetId(cmd.codeSetId());
            draft.setCodeSetVersion(cmd.codeSetVersion());
            draft.setClassificationId(cmd.classificationId());
            draft.setChangeSummary(cmd.changeSummary());
            draft.setLockVersion(1);
            draft.setCreatedBy(ctx.actorId());
            draft.setUpdatedBy(ctx.actorId());
            dataElementDraftMapper.insert(draft);

            return getDraft(ctx.tenantId(), deId);
        } catch (DuplicateKeyException ex) {
            throw translateDataElementDuplicate(ex, cleanCode, cleanCnName, cleanEnName);
        }
    }

    public DataElementDraftView getDraft(long tenantId, long dataElementId) {
        DataElementDraftJoinRow r = dataElementDraftMapper.selectDraftWithCode(tenantId, dataElementId);
        if (r == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "DataElement draft not found: " + dataElementId);
        }
        return new DataElementDraftView(
                r.getId(), r.getCode(), r.getSubjectAreaId(), r.getCnName(), r.getEnName(),
                r.getLogicalType(), r.getLengthVal(), r.getScaleVal(),
                Boolean.TRUE.equals(r.getNullableDefault()), r.getDefaultValue(),
                r.getCodeSetId(), r.getCodeSetVersion(), r.getClassificationId(),
                r.getChangeSummary(), r.getLockVersion() == null ? 1 : r.getLockVersion()
        );
    }

    @Transactional
    public DataElementDraftView saveDraft(RequestContext ctx, long dataElementId, DataElementDraftCommand cmd, int expectedLockVersion) {
        // Coordinate on parent header row lock (same lock order as createApproval and publish)
        StdDataElementEntity header = dataElementMapper.selectHeaderForUpdate(ctx.tenantId(), dataElementId);
        if (header == null) {
            throw new DomainException(HttpStatus.CONFLICT, "DataElement draft was modified concurrently or does not exist");
        }
        if ("DEPRECATED".equalsIgnoreCase(header.getStatus())) {
            throw new DomainException(HttpStatus.CONFLICT, "数据元 #" + dataElementId + " 已废弃，禁止修改草稿");
        }
        String cleanCnName = cmd.cnName().trim();
        String cleanEnName = cmd.enName().trim().toLowerCase(Locale.ROOT);
        ensureDataElementUnique(ctx.tenantId(), dataElementId, null, cleanCnName, cleanEnName);
        int updated;
        try {
            updated = dataElementDraftMapper.updateDraftOptimistic(
                    ctx.tenantId(), dataElementId, cmd.subjectAreaId(),
                    cleanCnName, cleanEnName,
                    cmd.logicalType().trim().toUpperCase(Locale.ROOT),
                    cmd.lengthVal(), cmd.scaleVal(), cmd.nullableDefault(), cmd.defaultValue(),
                    cmd.codeSetId(), cmd.codeSetVersion(), cmd.classificationId(),
                    cmd.changeSummary(), ctx.actorId(), expectedLockVersion);
        } catch (DuplicateKeyException ex) {
            throw translateDataElementDuplicate(ex, null, cleanCnName, cleanEnName);
        }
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
        return publishInternal(ctx, dataElementId);
    }

    public BatchStandardPublishResult batchPublish(RequestContext ctx, List<Long> ids) {
        List<Long> uniqueIds = BatchPublishSupport.validateAndDeduplicateIds(ids, "数据元");
        return BatchPublishSupport.publishEach(uniqueIds, "数据元",
                id -> describeBatchTarget(ctx.tenantId(), id),
                id -> {
                    DataElementVersionSnapshot ver = itemTransaction.execute(tx -> publishInternal(ctx, id));
                    return new BatchStandardActionItem(id,
                            ver != null ? ver.code() : null,
                            ver != null ? ver.cnName() : null,
                            "SUCCEEDED",
                            "已发布不可变版本 v" + (ver != null ? ver.versionNo() : ""));
                },
                (target, ex) -> log.error("Batch publish data element failed: tenantId={}, dataElementId={}",
                        ctx.tenantId(), target.id(), ex));
    }

    private BatchPublishSupport.BatchTarget describeBatchTarget(long tenantId, long id) {
        StdDataElementEntity header = dataElementMapper.selectOne(Wrappers.<StdDataElementEntity>lambdaQuery()
                .select(StdDataElementEntity::getId, StdDataElementEntity::getCode, StdDataElementEntity::getCnName)
                .eq(StdDataElementEntity::getTenantId, tenantId)
                .eq(StdDataElementEntity::getId, id)
                .last("LIMIT 1"));
        return header == null
                ? new BatchPublishSupport.BatchTarget(id, "#" + id, "-")
                : new BatchPublishSupport.BatchTarget(id, header.getCode(), header.getCnName());
    }

    private DataElementVersionSnapshot publishInternal(RequestContext ctx, long dataElementId) {
        // Lock parent row FIRST before reading draft & approval to prevent TOCTOU race with saveDraft/createApproval
        StdDataElementEntity header = dataElementMapper.selectHeaderForUpdate(ctx.tenantId(), dataElementId);
        if (header == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "DataElement not found: " + dataElementId);
        }
        if ("DEPRECATED".equalsIgnoreCase(header.getStatus())) {
            throw new DomainException(HttpStatus.CONFLICT, "数据元 #" + dataElementId + " 已废弃，禁止继续发布新版本");
        }
        DataElementDraftJoinRow draftRow = dataElementDraftMapper.selectDraftWithCode(ctx.tenantId(), dataElementId);
        if (draftRow == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "DataElement draft not found: " + dataElementId);
        }
        String frozenDraftKey = StandardApprovalBinder.freezeDataElementDraftKey(dataElementId, draftRow);
        boolean policyRequired = environmentService.getApprovalConfig(ctx.tenantId(), ctx.workspaceId())
                .requireStandardApproval();
        governanceService.verifyAndConsumeStandardApproval(
                ctx.tenantId(), "DATA_ELEMENT", dataElementId, frozenDraftKey, policyRequired);

        DataElementDraftView draft = new DataElementDraftView(
                draftRow.getId(), draftRow.getCode(), draftRow.getSubjectAreaId(), draftRow.getCnName(), draftRow.getEnName(),
                draftRow.getLogicalType(), draftRow.getLengthVal(), draftRow.getScaleVal(),
                Boolean.TRUE.equals(draftRow.getNullableDefault()), draftRow.getDefaultValue(),
                draftRow.getCodeSetId(), draftRow.getCodeSetVersion(), draftRow.getClassificationId(),
                draftRow.getChangeSummary(), draftRow.getLockVersion() == null ? 1 : draftRow.getLockVersion()
        );

        // Validate tenant ownership & reference integrity before publishing immutable snapshot
        validateDraftReferences(ctx.tenantId(), draft);

        int nextVer = (header.getLatestVersion() == null ? 0 : header.getLatestVersion()) + 1;

        StdDataElementVersionEntity ver = new StdDataElementVersionEntity();
        ver.setTenantId(ctx.tenantId());
        ver.setDataElementId(dataElementId);
        ver.setVersionNo(nextVer);
        ver.setCode(draft.code());
        ver.setCnName(draft.cnName());
        ver.setEnName(draft.enName());
        ver.setSubjectAreaId(draft.subjectAreaId());
        ver.setLogicalType(draft.logicalType());
        ver.setLengthVal(draft.lengthVal());
        ver.setScaleVal(draft.scaleVal());
        ver.setNullableDefault(draft.nullableDefault());
        ver.setDefaultValue(draft.defaultValue());
        ver.setCodeSetId(draft.codeSetId());
        ver.setCodeSetVersion(draft.codeSetVersion());
        ver.setClassificationId(draft.classificationId());
        ver.setChangeSummary(draft.changeSummary());
        ver.setPublishedBy(ctx.actorId());
        dataElementVersionMapper.insert(ver);

        // Update header latest pointers & current effective classification (explicit .set to allow nullable clears)
        ensureDataElementUnique(ctx.tenantId(), dataElementId, null, draft.cnName(), draft.enName());
        try {
            dataElementMapper.update(null, Wrappers.<StdDataElementEntity>lambdaUpdate()
                    .set(StdDataElementEntity::getSubjectAreaId, draft.subjectAreaId())
                    .set(StdDataElementEntity::getCnName, draft.cnName())
                    .set(StdDataElementEntity::getEnName, draft.enName())
                    .set(StdDataElementEntity::getLatestVersion, nextVer)
                    .set(StdDataElementEntity::getCurrentClassificationId, draft.classificationId())
                    .set(StdDataElementEntity::getUpdatedBy, ctx.actorId())
                    .eq(StdDataElementEntity::getTenantId, ctx.tenantId())
                    .eq(StdDataElementEntity::getId, dataElementId));
        } catch (DuplicateKeyException ex) {
            throw translateDataElementDuplicate(ex, null, draft.cnName(), draft.enName());
        }

        DataElementVersionSnapshot snapshot = getVersion(ctx.tenantId(), dataElementId, nextVer);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "PUBLISH_DATA_ELEMENT", "DATA_ELEMENT",
                dataElementId + "@v" + nextVer, null, snapshot, draft.changeSummary());
        auditWriter.enqueueOutbox(ctx.tenantId(), "DATA_ELEMENT", String.valueOf(dataElementId), "DATA_ELEMENT_PUBLISHED", snapshot);
        return snapshot;
    }

    public List<DataElementVersionSnapshot> listVersions(long tenantId, long dataElementId) {
        return dataElementVersionMapper.selectList(Wrappers.<StdDataElementVersionEntity>lambdaQuery()
                .eq(StdDataElementVersionEntity::getTenantId, tenantId)
                .eq(StdDataElementVersionEntity::getDataElementId, dataElementId)
                .orderByDesc(StdDataElementVersionEntity::getVersionNo))
                .stream()
                .map(v -> new DataElementVersionSnapshot(
                        v.getId(), v.getDataElementId(), v.getVersionNo(), v.getCode(), v.getCnName(), v.getEnName(),
                        v.getSubjectAreaId(), v.getLogicalType(), v.getLengthVal(), v.getScaleVal(),
                        Boolean.TRUE.equals(v.getNullableDefault()), v.getDefaultValue(),
                        v.getCodeSetId(), v.getCodeSetVersion(), v.getClassificationId(),
                        v.getChangeSummary(), v.getPublishedBy(), v.getPublishedAt()))
                .toList();
    }

    public DataElementVersionSnapshot getVersion(long tenantId, long dataElementId, int versionNo) {
        return listVersions(tenantId, dataElementId).stream()
                .filter(v -> v.versionNo() == versionNo)
                .findFirst()
                .orElseThrow(() -> new DomainException(HttpStatus.NOT_FOUND, "DataElement version not found"));
    }

    @Transactional
    public void deprecate(RequestContext ctx, long dataElementId, String reason) {
        int updated = dataElementMapper.deprecateDataElement(ctx.tenantId(), dataElementId, ctx.actorId());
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
            if (!codeSetService.existsVersion(tenantId, draft.codeSetId(), draft.codeSetVersion())) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "引用的码表或版本不存在或不属于当前租户");
            }
        }
        if (draft.classificationId() != null) {
            if (!wordRootService.existsClassification(tenantId, draft.classificationId())) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "引用的分类分级不存在或不属于当前租户");
            }
        }
        if (draft.subjectAreaId() != null) {
            if (!subjectAreaQueryService.existsInTenant(tenantId, draft.subjectAreaId())) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "引用的主题域不存在或不属于当前租户");
            }
        }
    }

    private void ensureDataElementUnique(long tenantId, Long excludeId, String code, String cnName, String enName) {
        var headerQw = Wrappers.<StdDataElementEntity>lambdaQuery()
                .select(StdDataElementEntity::getId, StdDataElementEntity::getCode,
                        StdDataElementEntity::getCnName, StdDataElementEntity::getEnName)
                .eq(StdDataElementEntity::getTenantId, tenantId)
                .and(w -> {
                    w.eq(StdDataElementEntity::getCnName, cnName)
                            .or().eq(StdDataElementEntity::getEnName, enName);
                    if (code != null && !code.isBlank()) {
                        w.or().eq(StdDataElementEntity::getCode, code);
                    }
                });
        if (excludeId != null) {
            headerQw.ne(StdDataElementEntity::getId, excludeId);
        }
        for (StdDataElementEntity h : dataElementMapper.selectList(headerQw)) {
            if (code != null && code.equalsIgnoreCase(h.getCode())) {
                throw new DomainException(HttpStatus.CONFLICT, "标准编码已存在：" + code);
            }
            if (cnName.equalsIgnoreCase(h.getCnName())) {
                throw new DomainException(HttpStatus.CONFLICT, "中文名「" + cnName + "」已被数据元 " + h.getCode() + " 使用");
            }
            if (enName.equalsIgnoreCase(h.getEnName())) {
                throw new DomainException(HttpStatus.CONFLICT, "标准英文名「" + enName + "」已被数据元 " + h.getCode() + " 使用");
            }
        }

        var draftQw = Wrappers.<StdDataElementDraftEntity>lambdaQuery()
                .select(StdDataElementDraftEntity::getDataElementId,
                        StdDataElementDraftEntity::getCnName, StdDataElementDraftEntity::getEnName)
                .eq(StdDataElementDraftEntity::getTenantId, tenantId)
                .and(w -> w.eq(StdDataElementDraftEntity::getCnName, cnName)
                        .or().eq(StdDataElementDraftEntity::getEnName, enName));
        if (excludeId != null) {
            draftQw.ne(StdDataElementDraftEntity::getDataElementId, excludeId);
        }
        for (StdDataElementDraftEntity d : dataElementDraftMapper.selectList(draftQw)) {
            StdDataElementEntity owner = dataElementMapper.selectOne(Wrappers.<StdDataElementEntity>lambdaQuery()
                    .select(StdDataElementEntity::getCode)
                    .eq(StdDataElementEntity::getTenantId, tenantId)
                    .eq(StdDataElementEntity::getId, d.getDataElementId())
                    .last("LIMIT 1"));
            String ownerLabel = owner != null ? owner.getCode() : ("#" + d.getDataElementId());
            if (cnName.equalsIgnoreCase(d.getCnName())) {
                throw new DomainException(HttpStatus.CONFLICT, "中文名「" + cnName + "」已被数据元 " + ownerLabel + "（草稿）使用");
            }
            if (enName.equalsIgnoreCase(d.getEnName())) {
                throw new DomainException(HttpStatus.CONFLICT, "标准英文名「" + enName + "」已被数据元 " + ownerLabel + "（草稿）使用");
            }
        }
    }

    private static DomainException translateDataElementDuplicate(DuplicateKeyException ex, String code, String cnName, String enName) {
        String msg = ex.getMessage() != null ? ex.getMessage() : "";
        if (msg.contains("uk_data_element_cn") || msg.contains("uk_de_draft_cn")) {
            return new DomainException(HttpStatus.CONFLICT, "中文名在当前租户内已存在：" + cnName);
        }
        if (msg.contains("uk_data_element_en") || msg.contains("uk_de_draft_en")) {
            return new DomainException(HttpStatus.CONFLICT, "标准英文名在当前租户内已存在：" + enName);
        }
        if (msg.contains("uk_data_element") && code != null) {
            return new DomainException(HttpStatus.CONFLICT, "标准编码在当前租户内已存在：" + code);
        }
        return new DomainException(HttpStatus.CONFLICT, "数据元编码、中文名或标准英文名在当前租户内已存在");
    }
}
