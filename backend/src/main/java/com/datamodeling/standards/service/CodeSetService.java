package com.datamodeling.standards.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.iam.service.EnvironmentService;
import com.datamodeling.iam.service.GovernanceAndUserService;
import com.datamodeling.standards.domain.StandardModels.BatchStandardActionItem;
import com.datamodeling.standards.domain.StandardModels.BatchStandardPublishResult;
import com.datamodeling.standards.domain.StandardModels.CodeSetDraftView;
import com.datamodeling.standards.domain.StandardModels.CodeSetItemInput;
import com.datamodeling.standards.domain.StandardModels.CodeSetReferenceView;
import com.datamodeling.standards.domain.StandardModels.CodeSetSummary;
import com.datamodeling.standards.domain.StandardModels.CodeSetVersionSnapshot;
import com.datamodeling.standards.mapper.StdCodeSetCategoryMapper;
import com.datamodeling.standards.mapper.StdCodeSetDraftMapper;
import com.datamodeling.standards.mapper.StdCodeSetDraftMapper.CodeSetDraftJoinRow;
import com.datamodeling.standards.mapper.StdCodeSetItemMapper;
import com.datamodeling.standards.mapper.StdCodeSetMapper;
import com.datamodeling.standards.mapper.StdCodeSetVersionMapper;
import com.datamodeling.standards.mapper.StdDataElementDraftMapper;
import com.datamodeling.standards.mapper.StdDataElementMapper;
import com.datamodeling.standards.model.entity.StdCodeSetCategoryEntity;
import com.datamodeling.standards.model.entity.StdCodeSetDraftEntity;
import com.datamodeling.standards.model.entity.StdCodeSetEntity;
import com.datamodeling.standards.model.entity.StdCodeSetItemEntity;
import com.datamodeling.standards.model.entity.StdCodeSetVersionEntity;
import com.datamodeling.standards.model.entity.StdDataElementDraftEntity;
import com.datamodeling.standards.model.entity.StdDataElementEntity;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;
import java.util.stream.Collectors;

@Service
public class CodeSetService {

    private final StdCodeSetMapper codeSetMapper;
    private final StdCodeSetDraftMapper codeSetDraftMapper;
    private final StdCodeSetVersionMapper codeSetVersionMapper;
    private final StdCodeSetItemMapper codeSetItemMapper;
    private final StdCodeSetCategoryMapper codeSetCategoryMapper;
    private final StdDataElementDraftMapper dataElementDraftMapper;
    private final StdDataElementMapper dataElementMapper;
    private final EnvironmentService environmentService;
    private final GovernanceAndUserService governanceService;
    private final ObjectMapper objectMapper;
    private final AuditAndOutboxWriter auditWriter;
    private final TransactionTemplate itemTx;

    public CodeSetService(
            StdCodeSetMapper codeSetMapper,
            StdCodeSetDraftMapper codeSetDraftMapper,
            StdCodeSetVersionMapper codeSetVersionMapper,
            StdCodeSetItemMapper codeSetItemMapper,
            StdCodeSetCategoryMapper codeSetCategoryMapper,
            StdDataElementDraftMapper dataElementDraftMapper,
            StdDataElementMapper dataElementMapper,
            EnvironmentService environmentService,
            GovernanceAndUserService governanceService,
            ObjectMapper objectMapper,
            AuditAndOutboxWriter auditWriter,
            PlatformTransactionManager transactionManager
    ) {
        this.codeSetMapper = codeSetMapper;
        this.codeSetDraftMapper = codeSetDraftMapper;
        this.codeSetVersionMapper = codeSetVersionMapper;
        this.codeSetItemMapper = codeSetItemMapper;
        this.codeSetCategoryMapper = codeSetCategoryMapper;
        this.dataElementDraftMapper = dataElementDraftMapper;
        this.dataElementMapper = dataElementMapper;
        this.environmentService = environmentService;
        this.governanceService = governanceService;
        this.objectMapper = objectMapper;
        this.auditWriter = auditWriter;
        this.itemTx = new TransactionTemplate(transactionManager);
        this.itemTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    public List<CodeSetSummary> listCodeSets(long tenantId) {
        return codeSetMapper.listCodeSetSummaries(tenantId).stream()
                .map(r -> new CodeSetSummary(
                        r.getId(),
                        r.getTenantId(),
                        r.getCategoryId(),
                        r.getCode(),
                        r.getName(),
                        r.getLatestVersion() == null ? 0 : r.getLatestVersion(),
                        r.getStatus(),
                        r.getDeprecatedAt(),
                        r.getDraftLockVersion() != null,
                        r.getDraftLockVersion()
                ))
                .toList();
    }

    public Optional<Long> findIdByCode(long tenantId, String code) {
        StdCodeSetEntity entity = codeSetMapper.selectOne(Wrappers.<StdCodeSetEntity>lambdaQuery()
                .select(StdCodeSetEntity::getId)
                .eq(StdCodeSetEntity::getTenantId, tenantId)
                .eq(StdCodeSetEntity::getCode, code.trim())
                .last("LIMIT 1"));
        return entity == null ? Optional.empty() : Optional.of(entity.getId());
    }

    public boolean existsVersion(long tenantId, long codeSetId, int versionNo) {
        Long cnt = codeSetVersionMapper.selectCount(Wrappers.<StdCodeSetVersionEntity>lambdaQuery()
                .eq(StdCodeSetVersionEntity::getTenantId, tenantId)
                .eq(StdCodeSetVersionEntity::getCodeSetId, codeSetId)
                .eq(StdCodeSetVersionEntity::getVersionNo, versionNo));
        return cnt != null && cnt > 0L;
    }

    @Transactional
    public CodeSetDraftView createCodeSet(RequestContext ctx, String code, String name, List<CodeSetItemInput> items, String changeSummary) {
        return createCodeSet(ctx, null, code, name, items, changeSummary);
    }

    @Transactional
    public CodeSetDraftView createCodeSet(RequestContext ctx, Long categoryId, String code, String name,
                                          List<CodeSetItemInput> items, String changeSummary) {
        validateCategoryIfPresent(ctx.tenantId(), categoryId);
        StdCodeSetEntity cs = new StdCodeSetEntity();
        cs.setTenantId(ctx.tenantId());
        cs.setCategoryId(categoryId);
        cs.setCode(code.trim());
        cs.setName(name.trim());
        cs.setLatestVersion(0);
        cs.setStatus("ACTIVE");
        cs.setCreatedBy(ctx.actorId());
        cs.setUpdatedBy(ctx.actorId());
        codeSetMapper.insert(cs);

        long codeSetId = cs.getId();
        List<CodeSetItemInput> safeItems = items == null ? List.of() : items;
        StdCodeSetDraftEntity draft = new StdCodeSetDraftEntity();
        draft.setTenantId(ctx.tenantId());
        draft.setCodeSetId(codeSetId);
        draft.setName(name.trim());
        draft.setChangeSummary(changeSummary);
        draft.setItemsJson(writeItemsJson(safeItems));
        draft.setLockVersion(1);
        draft.setCreatedBy(ctx.actorId());
        draft.setUpdatedBy(ctx.actorId());
        codeSetDraftMapper.insert(draft);

        return getDraft(ctx.tenantId(), codeSetId);
    }

    public CodeSetDraftView getDraft(long tenantId, long codeSetId) {
        CodeSetDraftJoinRow r = codeSetDraftMapper.selectDraftWithCode(tenantId, codeSetId);
        if (r == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "CodeSet draft not found for id: " + codeSetId);
        }
        return new CodeSetDraftView(
                r.getId(), r.getCategoryId(), r.getCode(), r.getName(), r.getChangeSummary(),
                readItemsJson(r.getItemsJson()), r.getLockVersion() == null ? 1 : r.getLockVersion()
        );
    }

    @Transactional
    public CodeSetDraftView saveDraft(RequestContext ctx, long codeSetId, String name, List<CodeSetItemInput> items,
                                      String changeSummary, int expectedLockVersion) {
        return saveDraft(ctx, codeSetId, null, false, name, items, changeSummary, expectedLockVersion);
    }

    @Transactional
    public CodeSetDraftView saveDraft(RequestContext ctx, long codeSetId, Long categoryId, boolean updateCategory,
                                      String name, List<CodeSetItemInput> items,
                                      String changeSummary, int expectedLockVersion) {
        // Coordinate on parent header row lock (same lock order as createApproval and publish)
        StdCodeSetEntity header = codeSetMapper.selectHeaderForUpdate(ctx.tenantId(), codeSetId);
        if (header == null) {
            throw new DomainException(HttpStatus.CONFLICT, "CodeSet draft was modified concurrently or does not exist");
        }
        if ("DEPRECATED".equalsIgnoreCase(header.getStatus())) {
            throw new DomainException(HttpStatus.CONFLICT, "码表 #" + codeSetId + " 已废弃，禁止修改草稿");
        }
        if (updateCategory) {
            validateCategoryIfPresent(ctx.tenantId(), categoryId);
            codeSetMapper.update(null, Wrappers.<StdCodeSetEntity>lambdaUpdate()
                    .set(StdCodeSetEntity::getCategoryId, categoryId)
                    .set(StdCodeSetEntity::getUpdatedBy, ctx.actorId())
                    .eq(StdCodeSetEntity::getTenantId, ctx.tenantId())
                    .eq(StdCodeSetEntity::getId, codeSetId));
        }
        List<CodeSetItemInput> safeItems = items == null ? List.of() : items;
        int updated = codeSetDraftMapper.updateDraftOptimistic(
                ctx.tenantId(), codeSetId, name.trim(), changeSummary,
                writeItemsJson(safeItems), ctx.actorId(), expectedLockVersion);
        if (updated == 0) {
            throw new DomainException(HttpStatus.CONFLICT, "CodeSet draft was modified concurrently or does not exist");
        }
        return getDraft(ctx.tenantId(), codeSetId);
    }

    @Transactional
    public CodeSetVersionSnapshot publish(RequestContext ctx, long codeSetId) {
        return publishInternal(ctx, codeSetId);
    }

    public BatchStandardPublishResult batchPublish(RequestContext ctx, List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "请至少选择一个码表");
        }
        Set<Long> uniqueIds = new LinkedHashSet<>(ids);
        List<BatchStandardActionItem> items = new ArrayList<>();
        int ok = 0, skip = 0, fail = 0;

        for (Long id : uniqueIds) {
            StdCodeSetEntity header = codeSetMapper.selectOne(Wrappers.<StdCodeSetEntity>lambdaQuery()
                    .select(StdCodeSetEntity::getId, StdCodeSetEntity::getCode, StdCodeSetEntity::getName)
                    .eq(StdCodeSetEntity::getTenantId, ctx.tenantId())
                    .eq(StdCodeSetEntity::getId, id)
                    .last("LIMIT 1"));
            String code = header != null ? header.getCode() : ("#" + id);
            String name = header != null ? header.getName() : "-";
            try {
                CodeSetVersionSnapshot ver = itemTx.execute(tx -> publishInternal(ctx, id));
                ok++;
                items.add(new BatchStandardActionItem(id, code, name, "SUCCEEDED",
                        "已发布不可变版本 v" + (ver != null ? ver.versionNo() : "")));
            } catch (Exception ex) {
                fail++;
                items.add(new BatchStandardActionItem(id, code, name, "FAILED",
                        ex.getMessage() != null ? ex.getMessage() : "发布失败"));
            }
        }
        return new BatchStandardPublishResult(uniqueIds.size(), ok, skip, fail, items);
    }

    private CodeSetVersionSnapshot publishInternal(RequestContext ctx, long codeSetId) {
        // Lock parent row FIRST before reading draft & approval to prevent TOCTOU race with saveDraft/createApproval
        StdCodeSetEntity header = codeSetMapper.selectHeaderForUpdate(ctx.tenantId(), codeSetId);
        if (header == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "CodeSet not found: " + codeSetId);
        }
        if ("DEPRECATED".equalsIgnoreCase(header.getStatus())) {
            throw new DomainException(HttpStatus.CONFLICT, "码表 #" + codeSetId + " 已废弃，禁止继续发布新版本");
        }
        CodeSetDraftJoinRow draftRow = codeSetDraftMapper.selectDraftWithCode(ctx.tenantId(), codeSetId);
        if (draftRow == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "CodeSet draft not found for id: " + codeSetId);
        }
        String frozenDraftKey = StandardApprovalBinder.freezeCodeSetDraftKey(codeSetId, draftRow);
        boolean policyRequired = environmentService.getApprovalConfig(ctx.tenantId(), ctx.workspaceId())
                .requireStandardApproval();
        governanceService.verifyAndConsumeStandardApproval(
                ctx.tenantId(), "CODE_SET", codeSetId, frozenDraftKey, policyRequired);

        CodeSetDraftView draft = new CodeSetDraftView(
                draftRow.getId(), draftRow.getCategoryId(), draftRow.getCode(), draftRow.getName(), draftRow.getChangeSummary(),
                readItemsJson(draftRow.getItemsJson()), draftRow.getLockVersion() == null ? 1 : draftRow.getLockVersion()
        );
        int nextVer = (header.getLatestVersion() == null ? 0 : header.getLatestVersion()) + 1;

        StdCodeSetVersionEntity ver = new StdCodeSetVersionEntity();
        ver.setTenantId(ctx.tenantId());
        ver.setCodeSetId(codeSetId);
        ver.setVersionNo(nextVer);
        ver.setCode(draft.code());
        ver.setName(draft.name());
        ver.setChangeSummary(draft.changeSummary());
        ver.setPublishedBy(ctx.actorId());
        codeSetVersionMapper.insert(ver);

        long versionId = ver.getId();
        for (CodeSetItemInput item : draft.items()) {
            StdCodeSetItemEntity itemEntity = new StdCodeSetItemEntity();
            itemEntity.setTenantId(ctx.tenantId());
            itemEntity.setCodeSetVersionId(versionId);
            itemEntity.setItemCode(item.itemCode().trim());
            itemEntity.setItemLabel(item.itemLabel().trim());
            itemEntity.setSortOrder(item.sortOrder());
            codeSetItemMapper.insert(itemEntity);
        }

        codeSetMapper.update(null, Wrappers.<StdCodeSetEntity>lambdaUpdate()
                .set(StdCodeSetEntity::getName, draft.name())
                .set(StdCodeSetEntity::getLatestVersion, nextVer)
                .set(StdCodeSetEntity::getUpdatedBy, ctx.actorId())
                .eq(StdCodeSetEntity::getTenantId, ctx.tenantId())
                .eq(StdCodeSetEntity::getId, codeSetId));

        CodeSetVersionSnapshot snapshot = getVersion(ctx.tenantId(), codeSetId, nextVer);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "PUBLISH_CODE_SET", "CODE_SET",
                codeSetId + "@v" + nextVer, null, snapshot, draft.changeSummary());
        auditWriter.enqueueOutbox(ctx.tenantId(), "CODE_SET", String.valueOf(codeSetId), "CODE_SET_PUBLISHED", snapshot);
        return snapshot;
    }

    public List<CodeSetVersionSnapshot> listVersions(long tenantId, long codeSetId) {
        List<StdCodeSetVersionEntity> versions = codeSetVersionMapper.selectList(Wrappers.<StdCodeSetVersionEntity>lambdaQuery()
                .eq(StdCodeSetVersionEntity::getTenantId, tenantId)
                .eq(StdCodeSetVersionEntity::getCodeSetId, codeSetId)
                .orderByDesc(StdCodeSetVersionEntity::getVersionNo));
        if (versions.isEmpty()) {
            return List.of();
        }
        List<Long> versionIds = versions.stream().map(StdCodeSetVersionEntity::getId).toList();
        Map<Long, List<CodeSetItemInput>> itemsByVersion = new HashMap<>();
        for (StdCodeSetItemEntity item : codeSetItemMapper.selectList(Wrappers.<StdCodeSetItemEntity>lambdaQuery()
                .eq(StdCodeSetItemEntity::getTenantId, tenantId)
                .in(StdCodeSetItemEntity::getCodeSetVersionId, versionIds)
                .orderByAsc(StdCodeSetItemEntity::getSortOrder)
                .orderByAsc(StdCodeSetItemEntity::getId))) {
            itemsByVersion.computeIfAbsent(item.getCodeSetVersionId(), k -> new ArrayList<>())
                    .add(new CodeSetItemInput(item.getItemCode(), item.getItemLabel(),
                            item.getSortOrder() == null ? 0 : item.getSortOrder()));
        }
        return versions.stream().map(v -> new CodeSetVersionSnapshot(
                v.getId(), v.getCodeSetId(), v.getVersionNo(), v.getCode(), v.getName(),
                v.getChangeSummary(), v.getPublishedBy(), v.getPublishedAt(),
                itemsByVersion.getOrDefault(v.getId(), List.of())
        )).toList();
    }

    public List<CodeSetReferenceView> listReferencingDataElements(long tenantId, long codeSetId) {
        List<StdDataElementDraftEntity> drafts = dataElementDraftMapper.selectList(Wrappers.<StdDataElementDraftEntity>lambdaQuery()
                .eq(StdDataElementDraftEntity::getTenantId, tenantId)
                .eq(StdDataElementDraftEntity::getCodeSetId, codeSetId));
        if (drafts.isEmpty()) {
            return List.of();
        }
        Set<Long> deIds = drafts.stream().map(StdDataElementDraftEntity::getDataElementId).collect(Collectors.toSet());
        Map<Long, StdDataElementEntity> headerMap = dataElementMapper.selectList(Wrappers.<StdDataElementEntity>lambdaQuery()
                        .eq(StdDataElementEntity::getTenantId, tenantId)
                        .in(StdDataElementEntity::getId, deIds))
                .stream()
                .collect(Collectors.toMap(StdDataElementEntity::getId, e -> e));

        List<CodeSetReferenceView> out = new ArrayList<>();
        for (StdDataElementDraftEntity d : drafts) {
            StdDataElementEntity h = headerMap.get(d.getDataElementId());
            if (h == null) continue;
            out.add(new CodeSetReferenceView(
                    h.getId(),
                    h.getCode(),
                    h.getCnName(),
                    h.getEnName(),
                    h.getLatestVersion() == null ? 0 : h.getLatestVersion(),
                    d.getCodeSetVersion(),
                    h.getStatus()
            ));
        }
        out.sort(Comparator.comparing(CodeSetReferenceView::code));
        return out;
    }

    public CodeSetVersionSnapshot getVersion(long tenantId, long codeSetId, int versionNo) {
        StdCodeSetVersionEntity v = codeSetVersionMapper.selectOne(Wrappers.<StdCodeSetVersionEntity>lambdaQuery()
                .eq(StdCodeSetVersionEntity::getTenantId, tenantId)
                .eq(StdCodeSetVersionEntity::getCodeSetId, codeSetId)
                .eq(StdCodeSetVersionEntity::getVersionNo, versionNo)
                .last("LIMIT 1"));
        if (v == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "CodeSet version not found");
        }
        List<CodeSetItemInput> items = codeSetItemMapper.selectList(Wrappers.<StdCodeSetItemEntity>lambdaQuery()
                .eq(StdCodeSetItemEntity::getTenantId, tenantId)
                .eq(StdCodeSetItemEntity::getCodeSetVersionId, v.getId())
                .orderByAsc(StdCodeSetItemEntity::getSortOrder)
                .orderByAsc(StdCodeSetItemEntity::getId))
                .stream()
                .map(i -> new CodeSetItemInput(i.getItemCode(), i.getItemLabel(),
                        i.getSortOrder() == null ? 0 : i.getSortOrder()))
                .toList();
        return new CodeSetVersionSnapshot(
                v.getId(), v.getCodeSetId(), v.getVersionNo(), v.getCode(), v.getName(),
                v.getChangeSummary(), v.getPublishedBy(), v.getPublishedAt(), items
        );
    }

    @Transactional
    public void deprecate(RequestContext ctx, long codeSetId, String reason) {
        int updated = codeSetMapper.deprecateCodeSet(ctx.tenantId(), codeSetId, ctx.actorId());
        if (updated == 0) {
            throw new DomainException(HttpStatus.NOT_FOUND, "CodeSet not found: " + codeSetId);
        }
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "DEPRECATE_CODE_SET", "CODE_SET",
                String.valueOf(codeSetId), null, "DEPRECATED", reason);
    }

    private void validateCategoryIfPresent(long tenantId, Long categoryId) {
        if (categoryId == null) {
            return;
        }
        Long cnt = codeSetCategoryMapper.selectCount(Wrappers.<StdCodeSetCategoryEntity>lambdaQuery()
                .eq(StdCodeSetCategoryEntity::getTenantId, tenantId)
                .eq(StdCodeSetCategoryEntity::getId, categoryId));
        if (cnt == null || cnt == 0L) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "所属码表目录不存在: " + categoryId);
        }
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
