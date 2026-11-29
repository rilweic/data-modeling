package com.datamodeling.standards.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.QueryBounds;
import com.datamodeling.common.RequestContext;
import com.datamodeling.standards.domain.StandardModels.BatchStandardActionItem;
import com.datamodeling.standards.domain.StandardModels.BatchStandardPublishResult;
import com.datamodeling.standards.domain.StandardModels.Classification;
import com.datamodeling.standards.domain.StandardModels.CodeSetCategory;
import com.datamodeling.standards.domain.StandardModels.TranslationResult;
import com.datamodeling.standards.domain.StandardModels.WordRoot;
import com.datamodeling.standards.domain.StandardModels.WordRootCategory;
import com.datamodeling.standards.domain.StandardModels.WordRootPageResult;
import com.datamodeling.standards.domain.WordRootTranslator;
import com.datamodeling.standards.mapper.StdClassificationMapper;
import com.datamodeling.standards.mapper.StdCodeSetCategoryMapper;
import com.datamodeling.standards.mapper.StdCodeSetMapper;
import com.datamodeling.standards.mapper.StdWordRootMapper;
import com.datamodeling.standards.mapper.StdWordRootMapper.CategoryCountRow;
import com.datamodeling.standards.model.entity.StdClassificationEntity;
import com.datamodeling.standards.model.entity.StdCodeSetCategoryEntity;
import com.datamodeling.standards.model.entity.StdCodeSetEntity;
import com.datamodeling.standards.model.entity.StdWordRootEntity;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;
import java.util.regex.Pattern;

@Slf4j
@Service
public class WordRootAndClassificationService {

    private static final Set<String> VALID_WORD_ROOT_STATUSES = Set.of("DRAFT", "PUBLISHED", "DEPRECATED");
    private static final Pattern EN_ABBR_PATTERN = Pattern.compile("^[a-z][a-z0-9_]{0,63}$");

    private final StdWordRootMapper wordRootMapper;
    private final WordRootCategoryService wordRootCategoryService;
    private final StdClassificationMapper classificationMapper;
    private final StdCodeSetCategoryMapper codeSetCategoryMapper;
    private final StdCodeSetMapper codeSetMapper;
    private final AuditAndOutboxWriter auditWriter;
    private final TransactionTemplate itemTransaction;
    private final WordRootTranslator translator = new WordRootTranslator();

    public WordRootAndClassificationService(
            StdWordRootMapper wordRootMapper,
            WordRootCategoryService wordRootCategoryService,
            StdClassificationMapper classificationMapper,
            StdCodeSetCategoryMapper codeSetCategoryMapper,
            StdCodeSetMapper codeSetMapper,
            AuditAndOutboxWriter auditWriter,
            PlatformTransactionManager transactionManager
    ) {
        this.wordRootMapper = wordRootMapper;
        this.wordRootCategoryService = wordRootCategoryService;
        this.classificationMapper = classificationMapper;
        this.codeSetCategoryMapper = codeSetCategoryMapper;
        this.codeSetMapper = codeSetMapper;
        this.auditWriter = auditWriter;
        this.itemTransaction = BatchPublishSupport.nestedTransactionTemplate(transactionManager);
    }

    public List<WordRoot> listWordRoots(long tenantId, String keyword) {
        return listWordRoots(tenantId, keyword, null, null);
    }

    public List<WordRoot> listWordRoots(long tenantId, String keyword, String category) {
        return listWordRoots(tenantId, keyword, category, null);
    }

    public List<WordRoot> listWordRoots(long tenantId, String keyword, String category, String status) {
        LambdaQueryWrapper<StdWordRootEntity> qw = buildWordRootQuery(tenantId, keyword, category, status);
        return wordRootMapper.selectList(qw).stream()
                .map(this::toWordRoot)
                .toList();
    }

    public WordRootPageResult pageWordRoots(long tenantId, String keyword, String category, String status,
                                            Integer page, Integer size) {
        int safePage = QueryBounds.clampPage(page);
        int safeSize = QueryBounds.clampSize(size, 20, QueryBounds.MAX_PAGE_SIZE);
        String normalizedStatus = (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status.trim()))
                ? validateWordRootStatus(status) : null;
        String trimmedKeyword = (keyword != null && !keyword.isBlank()) ? keyword.trim() : null;
        String likeKeyword = trimmedKeyword != null ? "%" + trimmedKeyword + "%" : null;

        LambdaQueryWrapper<StdWordRootEntity> qw = buildWordRootQuery(tenantId, trimmedKeyword, category, normalizedStatus);
        Page<StdWordRootEntity> mpPage = wordRootMapper.selectPage(new Page<>(safePage, safeSize), qw);
        List<WordRoot> items = mpPage.getRecords().stream()
                .map(this::toWordRoot)
                .toList();

        Map<String, Long> totalCategoryCounts = toCategoryCountMap(
                wordRootMapper.countGroupByCategory(tenantId, null, null));
        Map<String, Long> filteredCategoryCounts = (normalizedStatus == null && likeKeyword == null)
                ? totalCategoryCounts
                : toCategoryCountMap(wordRootMapper.countGroupByCategory(tenantId, normalizedStatus, likeKeyword));
        long filteredTotal = filteredCategoryCounts.values().stream().mapToLong(Long::longValue).sum();

        return new WordRootPageResult(
                items, mpPage.getTotal(), safePage, safeSize,
                filteredTotal, filteredCategoryCounts, totalCategoryCounts
        );
    }

    private LambdaQueryWrapper<StdWordRootEntity> buildWordRootQuery(long tenantId, String keyword, String category, String status) {
        LambdaQueryWrapper<StdWordRootEntity> qw = Wrappers.<StdWordRootEntity>lambdaQuery()
                .eq(StdWordRootEntity::getTenantId, tenantId)
                .orderByDesc(StdWordRootEntity::getId);
        if (category != null && !category.isBlank() && !WordRootCategoryService.ALL_CATEGORY_CODE.equalsIgnoreCase(category.trim())) {
            qw.eq(StdWordRootEntity::getCategory, category.trim().toUpperCase(Locale.ROOT));
        }
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status.trim())) {
            qw.eq(StdWordRootEntity::getStatus, validateWordRootStatus(status));
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            qw.and(w -> w.like(StdWordRootEntity::getCnName, kw)
                    .or().like(StdWordRootEntity::getEnAbbr, kw)
                    .or().like(StdWordRootEntity::getEnFull, kw));
        }
        return qw;
    }

    private static Map<String, Long> toCategoryCountMap(List<CategoryCountRow> rows) {
        Map<String, Long> map = new LinkedHashMap<>();
        for (CategoryCountRow r : rows) {
            if (r.getCategory() != null) {
                map.put(r.getCategory(), r.getCnt() == null ? 0L : r.getCnt());
            }
        }
        return map;
    }

    @Transactional
    public WordRoot createWordRoot(RequestContext ctx, String cnName, String enAbbr, String enFull, String status) {
        return createWordRoot(ctx, cnName, enAbbr, enFull, null, status);
    }

    @Transactional
    public WordRoot createWordRoot(RequestContext ctx, String cnName, String enAbbr, String enFull, String category, String status) {
        String cleanCnName = cnName.trim();
        String normalizedAbbr = normalizeAndValidateEnAbbr(enAbbr);
        String cleanEnFull = enFull.trim();
        String finalStatus = (status == null || status.isBlank()) ? "PUBLISHED" : validateWordRootStatus(status);
        String finalCategory = resolveAndValidateWordRootCategory(ctx, category);
        wordRootCategoryService.lockForShare(ctx.tenantId(), finalCategory);
        ensureWordRootUnique(ctx.tenantId(), null, cleanCnName, normalizedAbbr, cleanEnFull);

        StdWordRootEntity entity = new StdWordRootEntity();
        entity.setTenantId(ctx.tenantId());
        entity.setCnName(cleanCnName);
        entity.setEnAbbr(normalizedAbbr);
        entity.setEnFull(cleanEnFull);
        entity.setCategory(finalCategory);
        entity.setStatus(finalStatus);
        entity.setCreatedBy(ctx.actorId());
        entity.setUpdatedBy(ctx.actorId());
        try {
            wordRootMapper.insert(entity);
        } catch (DuplicateKeyException ex) {
            throw translateWordRootDuplicate(ex, cleanCnName, normalizedAbbr, cleanEnFull);
        }

        long id = entity.getId();
        WordRoot created = getWordRoot(ctx.tenantId(), id);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "CREATE_WORD_ROOT", "WORD_ROOT", String.valueOf(id), null, created, null);
        auditWriter.enqueueOutbox(ctx.tenantId(), "WORD_ROOT", String.valueOf(id), "WORD_ROOT_UPSERTED", created);
        return created;
    }

    @Transactional
    public WordRoot updateWordRootStatus(RequestContext ctx, long id, String status) {
        WordRoot before = getWordRoot(ctx.tenantId(), id);
        String nextStatus = validateWordRootStatus(status);
        String currentStatus = before.status() == null ? "DRAFT" : before.status().toUpperCase(Locale.ROOT);
        if (currentStatus.equals(nextStatus)) {
            return before;
        }
        if ("DRAFT".equals(currentStatus) && "DEPRECATED".equals(nextStatus)) {
            throw new DomainException(HttpStatus.CONFLICT, "草稿词根尚未发布，请直接删除而非废弃");
        }
        if ("PUBLISHED".equals(currentStatus) && "DRAFT".equals(nextStatus)) {
            throw new DomainException(HttpStatus.CONFLICT, "已发布词根不允许退回草稿，如需停用请执行「废弃」");
        }
        wordRootMapper.update(null, Wrappers.<StdWordRootEntity>lambdaUpdate()
                .set(StdWordRootEntity::getStatus, nextStatus)
                .set(StdWordRootEntity::getUpdatedBy, ctx.actorId())
                .eq(StdWordRootEntity::getTenantId, ctx.tenantId())
                .eq(StdWordRootEntity::getId, id));
        WordRoot after = getWordRoot(ctx.tenantId(), id);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "UPDATE_WORD_ROOT_STATUS", "WORD_ROOT", String.valueOf(id), before, after, null);
        auditWriter.enqueueOutbox(ctx.tenantId(), "WORD_ROOT", String.valueOf(id), "WORD_ROOT_UPSERTED", after);
        return after;
    }

    @Transactional
    public WordRoot updateWordRootCategoryAssignment(RequestContext ctx, long id, String category) {
        WordRoot before = getWordRoot(ctx.tenantId(), id);
        if ("DEPRECATED".equalsIgnoreCase(before.status())) {
            throw new DomainException(HttpStatus.CONFLICT, "已废弃词根禁止修改分类，请先恢复启用");
        }
        String nextCategory = resolveAndValidateWordRootCategory(ctx, category);
        wordRootCategoryService.lockForShare(ctx.tenantId(), nextCategory);
        wordRootMapper.update(null, Wrappers.<StdWordRootEntity>lambdaUpdate()
                .set(StdWordRootEntity::getCategory, nextCategory)
                .set(StdWordRootEntity::getUpdatedBy, ctx.actorId())
                .eq(StdWordRootEntity::getTenantId, ctx.tenantId())
                .eq(StdWordRootEntity::getId, id));
        WordRoot after = getWordRoot(ctx.tenantId(), id);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "UPDATE_WORD_ROOT_CATEGORY_ASSIGNMENT",
                "WORD_ROOT", String.valueOf(id), before.category(), after.category(), null);
        auditWriter.enqueueOutbox(ctx.tenantId(), "WORD_ROOT", String.valueOf(id), "WORD_ROOT_UPSERTED", after);
        return after;
    }

    @Transactional
    public void deleteWordRoot(RequestContext ctx, long id) {
        WordRoot before = getWordRoot(ctx.tenantId(), id);
        if ("PUBLISHED".equalsIgnoreCase(before.status())) {
            throw new DomainException(HttpStatus.CONFLICT, "已发布词根不允许直接删除，请改为「废弃」");
        }
        if ("DEPRECATED".equalsIgnoreCase(before.status())) {
            throw new DomainException(HttpStatus.CONFLICT, "已废弃词根需保留审计追踪记录，不允许物理删除");
        }
        int deleted = wordRootMapper.delete(Wrappers.<StdWordRootEntity>lambdaQuery()
                .eq(StdWordRootEntity::getTenantId, ctx.tenantId())
                .eq(StdWordRootEntity::getId, id)
                .eq(StdWordRootEntity::getStatus, "DRAFT"));
        if (deleted == 0) {
            throw new DomainException(HttpStatus.CONFLICT, "词根状态已变更，仅草稿状态允许删除");
        }
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "DELETE_WORD_ROOT",
                "WORD_ROOT", String.valueOf(id), before, "DELETED", null);
        auditWriter.enqueueOutbox(ctx.tenantId(), "WORD_ROOT", String.valueOf(id), "WORD_ROOT_DELETED", before);
    }

    public BatchStandardPublishResult batchPublishWordRoots(RequestContext ctx, List<Long> ids) {
        List<Long> uniqueIds = BatchPublishSupport.validateAndDeduplicateIds(ids, "词根");
        return BatchPublishSupport.publishEach(uniqueIds, "词根",
                id -> describeBatchTarget(ctx.tenantId(), id),
                id -> itemTransaction.execute(tx -> publishSingleWordRootInTx(ctx, id)),
                (target, ex) -> log.error("Batch publish word root failed: tenantId={}, wordRootId={}",
                        ctx.tenantId(), target.id(), ex));
    }

    private BatchPublishSupport.BatchTarget describeBatchTarget(long tenantId, long id) {
        StdWordRootEntity snapshot = wordRootMapper.selectOne(Wrappers.<StdWordRootEntity>lambdaQuery()
                .select(StdWordRootEntity::getId, StdWordRootEntity::getEnAbbr, StdWordRootEntity::getCnName)
                .eq(StdWordRootEntity::getTenantId, tenantId)
                .eq(StdWordRootEntity::getId, id)
                .last("LIMIT 1"));
        return snapshot == null
                ? new BatchPublishSupport.BatchTarget(id, "#" + id, "-")
                : new BatchPublishSupport.BatchTarget(id, snapshot.getEnAbbr(), snapshot.getCnName());
    }

    private BatchStandardActionItem publishSingleWordRootInTx(RequestContext ctx, long id) {
        StdWordRootEntity e = wordRootMapper.selectOne(Wrappers.<StdWordRootEntity>lambdaQuery()
                .eq(StdWordRootEntity::getTenantId, ctx.tenantId())
                .eq(StdWordRootEntity::getId, id)
                .last("LIMIT 1"));
        if (e == null) {
            return new BatchStandardActionItem(id, "#" + id, "-", "FAILED", "词根不存在");
        }
        if ("PUBLISHED".equalsIgnoreCase(e.getStatus())) {
            return new BatchStandardActionItem(id, e.getEnAbbr(), e.getCnName(), "SKIPPED", "已处于发布状态");
        }
        if ("DEPRECATED".equalsIgnoreCase(e.getStatus())) {
            return new BatchStandardActionItem(id, e.getEnAbbr(), e.getCnName(), "FAILED", "已废弃词根禁止发布");
        }
        WordRoot before = toWordRoot(e);
        wordRootMapper.update(null, Wrappers.<StdWordRootEntity>lambdaUpdate()
                .set(StdWordRootEntity::getStatus, "PUBLISHED")
                .set(StdWordRootEntity::getUpdatedBy, ctx.actorId())
                .eq(StdWordRootEntity::getTenantId, ctx.tenantId())
                .eq(StdWordRootEntity::getId, id));
        WordRoot after = getWordRoot(ctx.tenantId(), id);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "UPDATE_WORD_ROOT_STATUS",
                "WORD_ROOT", String.valueOf(id), before, after, null);
        auditWriter.enqueueOutbox(ctx.tenantId(), "WORD_ROOT", String.valueOf(id), "WORD_ROOT_UPSERTED", after);
        return new BatchStandardActionItem(id, e.getEnAbbr(), e.getCnName(), "SUCCEEDED", "已发布");
    }

    public Optional<WordRoot> findWordRootByAbbr(long tenantId, String enAbbr) {
        String normalizedAbbr = enAbbr.trim().toLowerCase(Locale.ROOT);
        StdWordRootEntity entity = wordRootMapper.selectOne(Wrappers.<StdWordRootEntity>lambdaQuery()
                .eq(StdWordRootEntity::getTenantId, tenantId)
                .eq(StdWordRootEntity::getEnAbbr, normalizedAbbr)
                .last("LIMIT 1"));
        return entity == null ? Optional.empty() : Optional.of(toWordRoot(entity));
    }

    @Transactional
    public WordRoot updateWordRoot(RequestContext ctx, long id, String cnName, String enFull, String status) {
        return updateWordRoot(ctx, id, cnName, null, enFull, null, status);
    }

    @Transactional
    public WordRoot updateWordRoot(RequestContext ctx, long id, String cnName, String enFull, String category, String status) {
        return updateWordRoot(ctx, id, cnName, null, enFull, category, status);
    }

    @Transactional
    public WordRoot updateWordRoot(RequestContext ctx, long id, String cnName, String enAbbr, String enFull,
                                   String category, String status) {
        WordRoot before = getWordRoot(ctx.tenantId(), id);
        if ("DEPRECATED".equalsIgnoreCase(before.status())) {
            throw new DomainException(HttpStatus.CONFLICT, "已废弃词根禁止编辑，请先恢复启用");
        }
        String finalAbbr = before.enAbbr();
        if (enAbbr != null && !enAbbr.isBlank()) {
            String normalized = normalizeAndValidateEnAbbr(enAbbr);
            if (!normalized.equals(before.enAbbr())) {
                if ("PUBLISHED".equalsIgnoreCase(before.status())) {
                    throw new DomainException(HttpStatus.CONFLICT, "已发布词根不允许修改英文简称");
                }
                finalAbbr = normalized;
            }
        }
        String cleanCnName = cnName.trim();
        String cleanEnFull = enFull.trim();
        String finalStatus = (status == null || status.isBlank()) ? before.status() : validateWordRootStatus(status);
        String finalCategory = (category == null || category.isBlank())
                ? before.category()
                : resolveAndValidateWordRootCategory(ctx, category);
        wordRootCategoryService.lockForShare(ctx.tenantId(), finalCategory);
        ensureWordRootUnique(ctx.tenantId(), id, cleanCnName, finalAbbr, cleanEnFull);
        try {
            wordRootMapper.update(null, Wrappers.<StdWordRootEntity>lambdaUpdate()
                    .set(StdWordRootEntity::getCnName, cleanCnName)
                    .set(StdWordRootEntity::getEnAbbr, finalAbbr)
                    .set(StdWordRootEntity::getEnFull, cleanEnFull)
                    .set(StdWordRootEntity::getCategory, finalCategory)
                    .set(StdWordRootEntity::getStatus, finalStatus)
                    .set(StdWordRootEntity::getUpdatedBy, ctx.actorId())
                    .eq(StdWordRootEntity::getTenantId, ctx.tenantId())
                    .eq(StdWordRootEntity::getId, id));
        } catch (DuplicateKeyException ex) {
            throw translateWordRootDuplicate(ex, cleanCnName, finalAbbr, cleanEnFull);
        }
        WordRoot after = getWordRoot(ctx.tenantId(), id);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "UPDATE_WORD_ROOT", "WORD_ROOT", String.valueOf(id), before, after, null);
        auditWriter.enqueueOutbox(ctx.tenantId(), "WORD_ROOT", String.valueOf(id), "WORD_ROOT_UPSERTED", after);
        return after;
    }

    public TranslationResult translatePhrase(long tenantId, String chinesePhrase) {
        List<WordRoot> publishedRoots = listWordRoots(tenantId, null, null, "PUBLISHED");
        return translator.translate(chinesePhrase, publishedRoots);
    }

    // ==================== Code Set Categories (Tenant-Level Tree Directory) ====================

    public List<CodeSetCategory> listCodeSetCategories(long tenantId) {
        return codeSetCategoryMapper.selectList(Wrappers.<StdCodeSetCategoryEntity>lambdaQuery()
                        .eq(StdCodeSetCategoryEntity::getTenantId, tenantId)
                        .orderByAsc(StdCodeSetCategoryEntity::getSortOrder)
                        .orderByAsc(StdCodeSetCategoryEntity::getId))
                .stream()
                .map(c -> new CodeSetCategory(
                        c.getId(), c.getTenantId(), c.getParentId(), c.getCode(), c.getName(),
                        c.getSortOrder() == null ? 10 : c.getSortOrder()))
                .toList();
    }

    @Transactional
    public CodeSetCategory createCodeSetCategory(RequestContext ctx, Long parentId, String code, String name, Integer sortOrder) {
        String normCode = code.trim().toUpperCase(Locale.ROOT);
        if (!normCode.matches("^[A-Z][A-Z0-9_]{1,62}$")) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "目录编码须以大写字母开头，仅含大写字母/数字/下划线");
        }
        Map<Long, StdCodeSetCategoryEntity> byId = lockCodeSetCategoryTree(ctx.tenantId());
        if (parentId != null && !byId.containsKey(parentId)) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "父级码表目录不存在: " + parentId);
        }
        StdCodeSetCategoryEntity entity = new StdCodeSetCategoryEntity();
        entity.setTenantId(ctx.tenantId());
        entity.setParentId(parentId);
        entity.setCode(normCode);
        entity.setName(name.trim());
        entity.setSortOrder(sortOrder == null ? 10 : sortOrder);
        entity.setCreatedBy(ctx.actorId());
        entity.setUpdatedBy(ctx.actorId());
        try {
            codeSetCategoryMapper.insert(entity);
        } catch (DuplicateKeyException ex) {
            throw new DomainException(HttpStatus.CONFLICT, "码表目录编码已存在: " + normCode);
        }
        CodeSetCategory created = new CodeSetCategory(
                entity.getId(), ctx.tenantId(), parentId, normCode, name.trim(), entity.getSortOrder());
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "CREATE_CODE_SET_CATEGORY",
                "CODE_SET_CATEGORY", String.valueOf(entity.getId()), null, created, null);
        return created;
    }

    @Transactional
    public CodeSetCategory updateCodeSetCategory(RequestContext ctx, long id, Long parentId, String name, Integer sortOrder) {
        // Lock the tenant's category tree in deterministic ID order so concurrent A->B and B->A moves serialize cleanly
        Map<Long, StdCodeSetCategoryEntity> byId = lockCodeSetCategoryTree(ctx.tenantId());
        StdCodeSetCategoryEntity existing = byId.get(id);
        if (existing == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "码表目录不存在: " + id);
        }
        if (parentId != null) {
            if (parentId == id) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "目录不能选择自身作为父目录");
            }
            if (!byId.containsKey(parentId)) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "父级码表目录不存在: " + parentId);
            }
            Long cursor = parentId;
            Set<Long> visited = new HashSet<>();
            while (cursor != null && visited.add(cursor)) {
                if (cursor == id) {
                    throw new DomainException(HttpStatus.BAD_REQUEST, "父目录不能选择当前目录的子节点");
                }
                StdCodeSetCategoryEntity p = byId.get(cursor);
                cursor = p != null ? p.getParentId() : null;
            }
        }
        int nextOrder = sortOrder != null ? sortOrder : (existing.getSortOrder() == null ? 10 : existing.getSortOrder());
        codeSetCategoryMapper.update(null, Wrappers.<StdCodeSetCategoryEntity>lambdaUpdate()
                .set(StdCodeSetCategoryEntity::getParentId, parentId)
                .set(StdCodeSetCategoryEntity::getName, name.trim())
                .set(StdCodeSetCategoryEntity::getSortOrder, nextOrder)
                .set(StdCodeSetCategoryEntity::getUpdatedBy, ctx.actorId())
                .eq(StdCodeSetCategoryEntity::getTenantId, ctx.tenantId())
                .eq(StdCodeSetCategoryEntity::getId, id));
        CodeSetCategory updated = new CodeSetCategory(id, ctx.tenantId(), parentId, existing.getCode(), name.trim(), nextOrder);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "UPDATE_CODE_SET_CATEGORY",
                "CODE_SET_CATEGORY", String.valueOf(id), existing.getName(), updated, null);
        return updated;
    }

    @Transactional
    public void deleteCodeSetCategory(RequestContext ctx, long id) {
        // Lock category tree first (same lock order: category -> code_set) to serialize against concurrent moves/assignments
        Map<Long, StdCodeSetCategoryEntity> byId = lockCodeSetCategoryTree(ctx.tenantId());
        if (!byId.containsKey(id)) {
            throw new DomainException(HttpStatus.NOT_FOUND, "码表目录不存在: " + id);
        }
        boolean hasChildren = byId.values().stream().anyMatch(c -> c.getParentId() != null && c.getParentId() == id);
        if (hasChildren) {
            throw new DomainException(HttpStatus.CONFLICT, "该目录下存在子目录，请先删除子目录");
        }
        long used = codeSetMapper.countByCategoryId(ctx.tenantId(), id);
        if (used > 0L) {
            throw new DomainException(HttpStatus.CONFLICT, "该目录下还有 " + used + " 个码表，请先移出后再删除目录");
        }
        codeSetCategoryMapper.delete(Wrappers.<StdCodeSetCategoryEntity>lambdaQuery()
                .eq(StdCodeSetCategoryEntity::getTenantId, ctx.tenantId())
                .eq(StdCodeSetCategoryEntity::getId, id));
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "DELETE_CODE_SET_CATEGORY",
                "CODE_SET_CATEGORY", String.valueOf(id), null, "DELETED", null);
    }

    private Map<Long, StdCodeSetCategoryEntity> lockCodeSetCategoryTree(long tenantId) {
        List<StdCodeSetCategoryEntity> locked = codeSetCategoryMapper.selectAllForUpdate(tenantId);
        Map<Long, StdCodeSetCategoryEntity> byId = new HashMap<>(locked.size());
        for (StdCodeSetCategoryEntity c : locked) {
            byId.put(c.getId(), c);
        }
        return byId;
    }

    // ==================== Classifications ====================

    public List<Classification> listClassifications(long tenantId) {
        return classificationMapper.selectList(Wrappers.<StdClassificationEntity>lambdaQuery()
                .eq(StdClassificationEntity::getTenantId, tenantId)
                .orderByAsc(StdClassificationEntity::getSecurityLevel)
                .orderByAsc(StdClassificationEntity::getId))
                .stream()
                .map(c -> new Classification(
                        c.getId(), c.getTenantId(), c.getParentId(), c.getCode(), c.getName(),
                        c.getSecurityLevel() == null ? 0 : c.getSecurityLevel()))
                .toList();
    }

    public boolean existsClassification(long tenantId, long classificationId) {
        Long cnt = classificationMapper.selectCount(Wrappers.<StdClassificationEntity>lambdaQuery()
                .eq(StdClassificationEntity::getTenantId, tenantId)
                .eq(StdClassificationEntity::getId, classificationId));
        return cnt != null && cnt > 0L;
    }

    public int findSecurityLevel(long tenantId, Long classificationId) {
        if (classificationId == null) {
            return 0;
        }
        StdClassificationEntity entity = classificationMapper.selectOne(Wrappers.<StdClassificationEntity>lambdaQuery()
                .select(StdClassificationEntity::getSecurityLevel)
                .eq(StdClassificationEntity::getTenantId, tenantId)
                .eq(StdClassificationEntity::getId, classificationId)
                .last("LIMIT 1"));
        return (entity == null || entity.getSecurityLevel() == null) ? 0 : entity.getSecurityLevel();
    }

    public Map<Long, Integer> findSecurityLevels(long tenantId, Collection<Long> classificationIds) {
        if (classificationIds == null || classificationIds.isEmpty()) {
            return Map.of();
        }
        Set<Long> uniqueIds = new HashSet<>();
        for (Long id : classificationIds) {
            if (id != null) {
                uniqueIds.add(id);
            }
        }
        if (uniqueIds.isEmpty()) {
            return Map.of();
        }
        List<StdClassificationEntity> list = classificationMapper.selectList(Wrappers.<StdClassificationEntity>lambdaQuery()
                .select(StdClassificationEntity::getId, StdClassificationEntity::getSecurityLevel)
                .eq(StdClassificationEntity::getTenantId, tenantId)
                .in(StdClassificationEntity::getId, uniqueIds));
        Map<Long, Integer> result = new HashMap<>(list.size());
        for (StdClassificationEntity e : list) {
            result.put(e.getId(), e.getSecurityLevel() == null ? 0 : e.getSecurityLevel());
        }
        return result;
    }

    @Transactional
    public Classification createClassification(RequestContext ctx, Long parentId, String code, String name, int securityLevel) {
        if (securityLevel < 1 || securityLevel > 4) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "securityLevel must be between 1 and 4");
        }
        StdClassificationEntity entity = new StdClassificationEntity();
        entity.setTenantId(ctx.tenantId());
        entity.setParentId(parentId);
        entity.setCode(code.trim());
        entity.setName(name.trim());
        entity.setSecurityLevel(securityLevel);
        entity.setCreatedBy(ctx.actorId());
        entity.setUpdatedBy(ctx.actorId());
        classificationMapper.insert(entity);

        long id = entity.getId();
        Classification created = new Classification(id, ctx.tenantId(), parentId, code.trim(), name.trim(), securityLevel);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "CREATE_CLASSIFICATION", "CLASSIFICATION", String.valueOf(id), null, created, null);
        return created;
    }

    private String resolveAndValidateWordRootCategory(RequestContext ctx, String category) {
        List<WordRootCategory> configured = wordRootCategoryService.list(ctx.tenantId());
        if (category == null || category.isBlank()) {
            if (configured.isEmpty()) {
                wordRootCategoryService.ensureDefaults(ctx.tenantId(), ctx.actorId());
                return "COMMON";
            }
            boolean hasCommon = configured.stream().anyMatch(c -> "COMMON".equals(c.code()));
            return hasCommon ? "COMMON" : configured.get(0).code();
        }
        String norm = category.trim().toUpperCase(Locale.ROOT);
        if (configured.stream().anyMatch(c -> norm.equals(c.code()))) {
            return norm;
        }
        if (configured.isEmpty() && wordRootCategoryService.isDefaultCode(norm)) {
            wordRootCategoryService.ensureDefaults(ctx.tenantId(), ctx.actorId());
            return norm;
        }
        throw new DomainException(HttpStatus.BAD_REQUEST, "词根分类不存在：" + category);
    }

    private void ensureWordRootUnique(long tenantId, Long excludeId, String cnName, String enAbbr, String enFull) {
        LambdaQueryWrapper<StdWordRootEntity> qw = Wrappers.<StdWordRootEntity>lambdaQuery()
                .select(StdWordRootEntity::getId, StdWordRootEntity::getCnName, StdWordRootEntity::getEnAbbr, StdWordRootEntity::getEnFull)
                .eq(StdWordRootEntity::getTenantId, tenantId)
                .and(w -> w.eq(StdWordRootEntity::getCnName, cnName)
                        .or().eq(StdWordRootEntity::getEnAbbr, enAbbr)
                        .or().eq(StdWordRootEntity::getEnFull, enFull));
        if (excludeId != null) {
            qw.ne(StdWordRootEntity::getId, excludeId);
        }
        List<StdWordRootEntity> conflicts = wordRootMapper.selectList(qw);
        for (StdWordRootEntity c : conflicts) {
            if (cnName.equalsIgnoreCase(c.getCnName())) {
                throw new DomainException(HttpStatus.CONFLICT, "中文词根「" + cnName + "」已存在（简称：" + c.getEnAbbr() + "）");
            }
            if (enAbbr.equalsIgnoreCase(c.getEnAbbr())) {
                throw new DomainException(HttpStatus.CONFLICT, "英文简称「" + enAbbr + "」已被词根「" + c.getCnName() + "」使用");
            }
            if (enFull.equalsIgnoreCase(c.getEnFull())) {
                throw new DomainException(HttpStatus.CONFLICT, "英文全称「" + enFull + "」已被词根「" + c.getCnName() + "」使用");
            }
        }
    }

    private static DomainException translateWordRootDuplicate(DuplicateKeyException ex, String cnName, String enAbbr, String enFull) {
        String msg = ex.getMessage() != null ? ex.getMessage() : "";
        if (msg.contains("uk_word_root_cn")) {
            return new DomainException(HttpStatus.CONFLICT, "中文词根已存在：" + cnName);
        }
        if (msg.contains("uk_word_root_en_full")) {
            return new DomainException(HttpStatus.CONFLICT, "英文全称已存在：" + enFull);
        }
        if (msg.contains("uk_word_root")) {
            return new DomainException(HttpStatus.CONFLICT, "英文简称已存在：" + enAbbr);
        }
        return new DomainException(HttpStatus.CONFLICT, "词根中英文名称或简称在当前租户内已存在");
    }

    private static String validateWordRootStatus(String status) {
        if (status == null || status.isBlank()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "词根状态不能为空");
        }
        String norm = status.trim().toUpperCase(Locale.ROOT);
        if (!VALID_WORD_ROOT_STATUSES.contains(norm)) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "不支持的词根状态：" + status);
        }
        return norm;
    }

    private static String normalizeAndValidateEnAbbr(String enAbbr) {
        if (enAbbr == null || enAbbr.isBlank()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "英文简称不能为空");
        }
        String normalized = enAbbr.trim().toLowerCase(Locale.ROOT);
        if (!EN_ABBR_PATTERN.matcher(normalized).matches()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "英文简称须以字母开头，仅含字母/数字/下划线，长度 1~64");
        }
        return normalized;
    }

    private WordRoot getWordRoot(long tenantId, long id) {
        StdWordRootEntity entity = wordRootMapper.selectOne(Wrappers.<StdWordRootEntity>lambdaQuery()
                .eq(StdWordRootEntity::getTenantId, tenantId)
                .eq(StdWordRootEntity::getId, id)
                .last("LIMIT 1"));
        if (entity == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "Word root not found: " + id);
        }
        return toWordRoot(entity);
    }

    private WordRoot toWordRoot(StdWordRootEntity e) {
        return new WordRoot(
                e.getId(), e.getTenantId(), e.getCnName(), e.getEnAbbr(),
                e.getEnFull(), e.getCategory() == null ? "COMMON" : e.getCategory(),
                e.getStatus(), e.getUpdatedAt()
        );
    }
}
