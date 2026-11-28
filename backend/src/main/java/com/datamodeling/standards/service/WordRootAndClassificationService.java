package com.datamodeling.standards.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.standards.domain.StandardModels.BatchStandardActionItem;
import com.datamodeling.standards.domain.StandardModels.BatchStandardPublishResult;
import com.datamodeling.standards.domain.StandardModels.Classification;
import com.datamodeling.standards.domain.StandardModels.CodeSetCategory;
import com.datamodeling.standards.domain.StandardModels.TranslationResult;
import com.datamodeling.standards.domain.StandardModels.WordRoot;
import com.datamodeling.standards.domain.StandardModels.WordRootCategory;
import com.datamodeling.standards.domain.WordRootTranslator;
import com.datamodeling.standards.mapper.StdClassificationMapper;
import com.datamodeling.standards.mapper.StdCodeSetCategoryMapper;
import com.datamodeling.standards.mapper.StdCodeSetMapper;
import com.datamodeling.standards.mapper.StdWordRootCategoryMapper;
import com.datamodeling.standards.mapper.StdWordRootMapper;
import com.datamodeling.standards.model.entity.StdClassificationEntity;
import com.datamodeling.standards.model.entity.StdCodeSetCategoryEntity;
import com.datamodeling.standards.model.entity.StdCodeSetEntity;
import com.datamodeling.standards.model.entity.StdWordRootCategoryEntity;
import com.datamodeling.standards.model.entity.StdWordRootEntity;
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
public class WordRootAndClassificationService {

    private record DefaultCategorySeed(String code, String name, int sortOrder) {}

    /** 审计操作人：系统自动初始化数据时使用，避免散落字面量（§12.2）。 */
    private static final String SYSTEM_ACTOR = "system";

    /** 分类编码保留字：新建分类禁止使用，查询时表示"全部分类"。 */
    private static final String ALL_CATEGORY_CODE = "ALL";

    private static final List<DefaultCategorySeed> DEFAULT_WORD_ROOT_CATEGORIES = List.of(
            new DefaultCategorySeed("COMMON", "通用基础", 10),
            new DefaultCategorySeed("ENTITY", "业务实体", 20),
            new DefaultCategorySeed("TIME_METRIC", "时间与度量", 30),
            new DefaultCategorySeed("STATUS_TYPE", "状态与类型", 40),
            new DefaultCategorySeed("BIZ_DOMAIN", "业务专用", 50)
    );

    private final StdWordRootMapper wordRootMapper;
    private final StdWordRootCategoryMapper wordRootCategoryMapper;
    private final StdClassificationMapper classificationMapper;
    private final StdCodeSetCategoryMapper codeSetCategoryMapper;
    private final StdCodeSetMapper codeSetMapper;
    private final AuditAndOutboxWriter auditWriter;
    private final TransactionTemplate itemTransaction;
    private final WordRootTranslator translator = new WordRootTranslator();

    public WordRootAndClassificationService(
            StdWordRootMapper wordRootMapper,
            StdWordRootCategoryMapper wordRootCategoryMapper,
            StdClassificationMapper classificationMapper,
            StdCodeSetCategoryMapper codeSetCategoryMapper,
            StdCodeSetMapper codeSetMapper,
            AuditAndOutboxWriter auditWriter,
            PlatformTransactionManager transactionManager
    ) {
        this.wordRootMapper = wordRootMapper;
        this.wordRootCategoryMapper = wordRootCategoryMapper;
        this.classificationMapper = classificationMapper;
        this.codeSetCategoryMapper = codeSetCategoryMapper;
        this.codeSetMapper = codeSetMapper;
        this.auditWriter = auditWriter;
        this.itemTransaction = BatchPublishSupport.nestedTransactionTemplate(transactionManager);
    }

    /**
     * 历史租户可能还没有任何词根分类，首个读取请求负责补齐默认分类；种子写入与查询同事务，
     * 避免返回空列表导致前端无法选择分类。
     */
    @Transactional
    public List<WordRootCategory> listWordRootCategories(long tenantId) {
        List<StdWordRootCategoryEntity> rows = wordRootCategoryMapper.selectList(Wrappers.<StdWordRootCategoryEntity>lambdaQuery()
                .eq(StdWordRootCategoryEntity::getTenantId, tenantId)
                .orderByAsc(StdWordRootCategoryEntity::getSortOrder)
                .orderByAsc(StdWordRootCategoryEntity::getId));
        if (rows.isEmpty()) {
            seedDefaultWordRootCategories(tenantId, SYSTEM_ACTOR);
            rows = wordRootCategoryMapper.selectList(Wrappers.<StdWordRootCategoryEntity>lambdaQuery()
                    .eq(StdWordRootCategoryEntity::getTenantId, tenantId)
                    .orderByAsc(StdWordRootCategoryEntity::getSortOrder)
                    .orderByAsc(StdWordRootCategoryEntity::getId));
        }
        return rows.stream()
                .map(c -> new WordRootCategory(
                        c.getId(), c.getTenantId(), c.getCode(), c.getName(),
                        c.getSortOrder() == null ? 10 : c.getSortOrder()))
                .toList();
    }

    @Transactional
    public WordRootCategory createWordRootCategory(RequestContext ctx, String code, String name, Integer sortOrder) {
        String normCode = code.trim().toUpperCase(Locale.ROOT);
        if (ALL_CATEGORY_CODE.equals(normCode)) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "编码 ALL 为系统保留字，请使用其他编码");
        }
        if (!normCode.matches("^[A-Z][A-Z0-9_]{1,31}$")) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "分类编码须以大写字母开头，仅含大写字母/数字/下划线，长度 2~32");
        }
        Long existingCount = wordRootCategoryMapper.selectCount(Wrappers.<StdWordRootCategoryEntity>lambdaQuery()
                .eq(StdWordRootCategoryEntity::getTenantId, ctx.tenantId()));
        if (existingCount == null || existingCount == 0L) {
            seedDefaultWordRootCategories(ctx.tenantId(), ctx.actorId());
        }
        StdWordRootCategoryEntity entity = new StdWordRootCategoryEntity();
        entity.setTenantId(ctx.tenantId());
        entity.setCode(normCode);
        entity.setName(name.trim());
        entity.setSortOrder(sortOrder == null ? 60 : sortOrder);
        entity.setCreatedBy(ctx.actorId());
        entity.setUpdatedBy(ctx.actorId());
        try {
            wordRootCategoryMapper.insert(entity);
        } catch (DuplicateKeyException ex) {
            throw new DomainException(HttpStatus.CONFLICT, "词根分类编码已存在: " + normCode);
        }
        WordRootCategory created = new WordRootCategory(
                entity.getId(), ctx.tenantId(), normCode, name.trim(), entity.getSortOrder());
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "CREATE_WORD_ROOT_CATEGORY",
                "WORD_ROOT_CATEGORY", String.valueOf(entity.getId()), null, created, null);
        return created;
    }

    @Transactional
    public WordRootCategory updateWordRootCategory(RequestContext ctx, long id, String name, Integer sortOrder) {
        StdWordRootCategoryEntity existing = wordRootCategoryMapper.selectOne(Wrappers.<StdWordRootCategoryEntity>lambdaQuery()
                .eq(StdWordRootCategoryEntity::getTenantId, ctx.tenantId())
                .eq(StdWordRootCategoryEntity::getId, id)
                .last("LIMIT 1"));
        if (existing == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "词根分类不存在: " + id);
        }
        int nextOrder = sortOrder != null ? sortOrder : (existing.getSortOrder() == null ? 10 : existing.getSortOrder());
        wordRootCategoryMapper.update(null, Wrappers.<StdWordRootCategoryEntity>lambdaUpdate()
                .set(StdWordRootCategoryEntity::getName, name.trim())
                .set(StdWordRootCategoryEntity::getSortOrder, nextOrder)
                .set(StdWordRootCategoryEntity::getUpdatedBy, ctx.actorId())
                .eq(StdWordRootCategoryEntity::getTenantId, ctx.tenantId())
                .eq(StdWordRootCategoryEntity::getId, id));
        WordRootCategory updated = new WordRootCategory(id, ctx.tenantId(), existing.getCode(), name.trim(), nextOrder);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "UPDATE_WORD_ROOT_CATEGORY",
                "WORD_ROOT_CATEGORY", String.valueOf(id), existing.getName(), updated, null);
        return updated;
    }

    @Transactional
    public void deleteWordRootCategory(RequestContext ctx, long id) {
        // 锁定本租户全部词根分类：并发删除串行化，避免两个请求同时通过"至少保留一个"校验
        List<StdWordRootCategoryEntity> locked = wordRootCategoryMapper.selectAllForUpdate(ctx.tenantId());
        StdWordRootCategoryEntity existing = locked.stream()
                .filter(c -> c.getId() != null && c.getId() == id)
                .findFirst()
                .orElseThrow(() -> new DomainException(HttpStatus.NOT_FOUND, "词根分类不存在: " + id));
        if (locked.size() <= 1) {
            throw new DomainException(HttpStatus.CONFLICT, "系统至少需保留一个词根分类");
        }
        long used = wordRootMapper.countByCategoryForShare(ctx.tenantId(), existing.getCode());
        if (used > 0L) {
            throw new DomainException(HttpStatus.CONFLICT, "该分类下还有 " + used + " 个词根，请先调整词根分类后再删除");
        }
        wordRootCategoryMapper.delete(Wrappers.<StdWordRootCategoryEntity>lambdaQuery()
                .eq(StdWordRootCategoryEntity::getTenantId, ctx.tenantId())
                .eq(StdWordRootCategoryEntity::getId, id));
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "DELETE_WORD_ROOT_CATEGORY",
                "WORD_ROOT_CATEGORY", String.valueOf(id), existing.getCode(), "DELETED", null);
    }

    public List<WordRoot> listWordRoots(long tenantId, String keyword) {
        return listWordRoots(tenantId, keyword, null);
    }

    public List<WordRoot> listWordRoots(long tenantId, String keyword, String category) {
        LambdaQueryWrapper<StdWordRootEntity> qw = Wrappers.<StdWordRootEntity>lambdaQuery()
                .eq(StdWordRootEntity::getTenantId, tenantId)
                .orderByDesc(StdWordRootEntity::getId);
        if (category != null && !category.isBlank() && !ALL_CATEGORY_CODE.equalsIgnoreCase(category.trim())) {
            qw.eq(StdWordRootEntity::getCategory, category.trim().toUpperCase(Locale.ROOT));
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            qw.and(w -> w.like(StdWordRootEntity::getCnName, kw)
                    .or().like(StdWordRootEntity::getEnAbbr, kw)
                    .or().like(StdWordRootEntity::getEnFull, kw));
        }
        return wordRootMapper.selectList(qw).stream()
                .map(this::toWordRoot)
                .toList();
    }

    @Transactional
    public WordRoot createWordRoot(RequestContext ctx, String cnName, String enAbbr, String enFull, String status) {
        return createWordRoot(ctx, cnName, enAbbr, enFull, null, status);
    }

    @Transactional
    public WordRoot createWordRoot(RequestContext ctx, String cnName, String enAbbr, String enFull, String category, String status) {
        String normalizedAbbr = enAbbr.trim().toLowerCase(Locale.ROOT);
        String finalStatus = (status == null || status.isBlank()) ? "PUBLISHED" : status.trim().toUpperCase(Locale.ROOT);
        String finalCategory = resolveAndValidateWordRootCategory(ctx, category);
        lockWordRootCategoryForShare(ctx.tenantId(), finalCategory);

        StdWordRootEntity entity = new StdWordRootEntity();
        entity.setTenantId(ctx.tenantId());
        entity.setCnName(cnName.trim());
        entity.setEnAbbr(normalizedAbbr);
        entity.setEnFull(enFull.trim());
        entity.setCategory(finalCategory);
        entity.setStatus(finalStatus);
        entity.setCreatedBy(ctx.actorId());
        entity.setUpdatedBy(ctx.actorId());
        wordRootMapper.insert(entity);

        long id = entity.getId();
        WordRoot created = getWordRoot(ctx.tenantId(), id);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "CREATE_WORD_ROOT", "WORD_ROOT", String.valueOf(id), null, created, null);
        auditWriter.enqueueOutbox(ctx.tenantId(), "WORD_ROOT", String.valueOf(id), "WORD_ROOT_UPSERTED", created);
        return created;
    }

    @Transactional
    public WordRoot updateWordRootStatus(RequestContext ctx, long id, String status) {
        WordRoot before = getWordRoot(ctx.tenantId(), id);
        String nextStatus = status.trim().toUpperCase(Locale.ROOT);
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
        String nextCategory = resolveAndValidateWordRootCategory(ctx, category);
        lockWordRootCategoryForShare(ctx.tenantId(), nextCategory);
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
        return updateWordRoot(ctx, id, cnName, enFull, null, status);
    }

    @Transactional
    public WordRoot updateWordRoot(RequestContext ctx, long id, String cnName, String enFull, String category, String status) {
        WordRoot before = getWordRoot(ctx.tenantId(), id);
        String finalStatus = (status == null || status.isBlank()) ? before.status() : status.trim().toUpperCase(Locale.ROOT);
        String finalCategory = (category == null || category.isBlank()) ? before.category() : resolveAndValidateWordRootCategory(ctx, category);
        lockWordRootCategoryForShare(ctx.tenantId(), finalCategory);
        wordRootMapper.update(null, Wrappers.<StdWordRootEntity>lambdaUpdate()
                .set(StdWordRootEntity::getCnName, cnName.trim())
                .set(StdWordRootEntity::getEnFull, enFull.trim())
                .set(StdWordRootEntity::getCategory, finalCategory)
                .set(StdWordRootEntity::getStatus, finalStatus)
                .set(StdWordRootEntity::getUpdatedBy, ctx.actorId())
                .eq(StdWordRootEntity::getTenantId, ctx.tenantId())
                .eq(StdWordRootEntity::getId, id));
        WordRoot after = getWordRoot(ctx.tenantId(), id);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "UPDATE_WORD_ROOT", "WORD_ROOT", String.valueOf(id), before, after, null);
        auditWriter.enqueueOutbox(ctx.tenantId(), "WORD_ROOT", String.valueOf(id), "WORD_ROOT_UPSERTED", after);
        return after;
    }

    public TranslationResult translatePhrase(long tenantId, String chinesePhrase) {
        List<WordRoot> roots = listWordRoots(tenantId, null, null);
        return translator.translate(chinesePhrase, roots);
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

    /**
     * 对词根分类持共享锁并二次确认存在性：防止在无锁校验后被并发删除（TOCTOU），
     * 同时让并发删除分类的 FOR UPDATE 等待本事务提交后再做引用计数。
     */
    private void lockWordRootCategoryForShare(long tenantId, String code) {
        StdWordRootCategoryEntity locked = wordRootCategoryMapper.selectByCodeForShare(tenantId, code);
        if (locked == null) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "词根分类不存在：" + code);
        }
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
        long tenantId = ctx.tenantId();
        List<StdWordRootCategoryEntity> configured = wordRootCategoryMapper.selectList(
                Wrappers.<StdWordRootCategoryEntity>lambdaQuery()
                        .eq(StdWordRootCategoryEntity::getTenantId, tenantId)
                        .orderByAsc(StdWordRootCategoryEntity::getSortOrder)
                        .orderByAsc(StdWordRootCategoryEntity::getId));

        if (category == null || category.isBlank()) {
            if (configured.isEmpty()) {
                seedDefaultWordRootCategories(tenantId, ctx.actorId());
                return "COMMON";
            }
            boolean hasCommon = configured.stream().anyMatch(c -> "COMMON".equals(c.getCode()));
            return hasCommon ? "COMMON" : configured.get(0).getCode();
        }

        String norm = category.trim().toUpperCase(Locale.ROOT);
        if (configured.stream().anyMatch(c -> norm.equals(c.getCode()))) {
            return norm;
        }
        if (configured.isEmpty() && DEFAULT_WORD_ROOT_CATEGORIES.stream().anyMatch(s -> norm.equals(s.code()))) {
            seedDefaultWordRootCategories(tenantId, ctx.actorId());
            return norm;
        }
        throw new DomainException(HttpStatus.BAD_REQUEST, "词根分类不存在：" + category);
    }

    private void seedDefaultWordRootCategories(long tenantId, String actorId) {
        for (DefaultCategorySeed seed : DEFAULT_WORD_ROOT_CATEGORIES) {
            StdWordRootCategoryEntity entity = new StdWordRootCategoryEntity();
            entity.setTenantId(tenantId);
            entity.setCode(seed.code());
            entity.setName(seed.name());
            entity.setSortOrder(seed.sortOrder());
            entity.setCreatedBy(actorId);
            entity.setUpdatedBy(actorId);
            try {
                wordRootCategoryMapper.insert(entity);
            } catch (DuplicateKeyException ignored) {
                // Concurrent seed race — already present
            }
        }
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
