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
import com.datamodeling.standards.domain.WordRootTranslator;
import com.datamodeling.standards.mapper.StdClassificationMapper;
import com.datamodeling.standards.mapper.StdCodeSetCategoryMapper;
import com.datamodeling.standards.mapper.StdCodeSetMapper;
import com.datamodeling.standards.mapper.StdWordRootMapper;
import com.datamodeling.standards.model.entity.StdClassificationEntity;
import com.datamodeling.standards.model.entity.StdCodeSetCategoryEntity;
import com.datamodeling.standards.model.entity.StdCodeSetEntity;
import com.datamodeling.standards.model.entity.StdWordRootEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@RequiredArgsConstructor
@Service
public class WordRootAndClassificationService {

    public static final Set<String> VALID_WORD_ROOT_CATEGORIES = Set.of(
            "COMMON", "TIME_METRIC", "ENTITY", "STATUS_TYPE", "BIZ_DOMAIN"
    );

    private final StdWordRootMapper wordRootMapper;
    private final StdClassificationMapper classificationMapper;
    private final StdCodeSetCategoryMapper codeSetCategoryMapper;
    private final StdCodeSetMapper codeSetMapper;
    private final AuditAndOutboxWriter auditWriter;
    private final WordRootTranslator translator = new WordRootTranslator();

    public List<WordRoot> listWordRoots(long tenantId, String keyword) {
        return listWordRoots(tenantId, keyword, null);
    }

    public List<WordRoot> listWordRoots(long tenantId, String keyword, String category) {
        LambdaQueryWrapper<StdWordRootEntity> qw = Wrappers.<StdWordRootEntity>lambdaQuery()
                .eq(StdWordRootEntity::getTenantId, tenantId)
                .orderByDesc(StdWordRootEntity::getId);
        if (category != null && !category.isBlank() && !"ALL".equalsIgnoreCase(category.trim())) {
            qw.eq(StdWordRootEntity::getCategory, normalizeWordRootCategory(category));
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
        return createWordRoot(ctx, cnName, enAbbr, enFull, "COMMON", status);
    }

    @Transactional
    public WordRoot createWordRoot(RequestContext ctx, String cnName, String enAbbr, String enFull, String category, String status) {
        String normalizedAbbr = enAbbr.trim().toLowerCase(Locale.ROOT);
        String finalStatus = (status == null || status.isBlank()) ? "PUBLISHED" : status.trim().toUpperCase(Locale.ROOT);
        String finalCategory = normalizeWordRootCategory(category);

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
    public BatchStandardPublishResult batchPublishWordRoots(RequestContext ctx, List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "请至少选择一个词根");
        }
        Set<Long> uniqueIds = new LinkedHashSet<>(ids);
        List<BatchStandardActionItem> items = new ArrayList<>();
        int ok = 0, skip = 0, fail = 0;

        for (Long id : uniqueIds) {
            try {
                StdWordRootEntity e = wordRootMapper.selectOne(Wrappers.<StdWordRootEntity>lambdaQuery()
                        .eq(StdWordRootEntity::getTenantId, ctx.tenantId())
                        .eq(StdWordRootEntity::getId, id)
                        .last("LIMIT 1"));
                if (e == null) {
                    fail++;
                    items.add(new BatchStandardActionItem(id, "#" + id, "-", "FAILED", "词根不存在"));
                    continue;
                }
                if ("PUBLISHED".equalsIgnoreCase(e.getStatus())) {
                    skip++;
                    items.add(new BatchStandardActionItem(id, e.getEnAbbr(), e.getCnName(), "SKIPPED", "已处于发布状态"));
                    continue;
                }
                if ("DEPRECATED".equalsIgnoreCase(e.getStatus())) {
                    fail++;
                    items.add(new BatchStandardActionItem(id, e.getEnAbbr(), e.getCnName(), "FAILED", "已废弃词根禁止发布"));
                    continue;
                }
                updateWordRootStatus(ctx, id, "PUBLISHED");
                ok++;
                items.add(new BatchStandardActionItem(id, e.getEnAbbr(), e.getCnName(), "SUCCEEDED", "已发布"));
            } catch (Exception ex) {
                fail++;
                items.add(new BatchStandardActionItem(id, "#" + id, "-", "FAILED",
                        ex.getMessage() != null ? ex.getMessage() : "发布失败"));
            }
        }
        return new BatchStandardPublishResult(uniqueIds.size(), ok, skip, fail, items);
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
        String finalCategory = (category == null || category.isBlank()) ? before.category() : normalizeWordRootCategory(category);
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

    public boolean existsCodeSetCategory(long tenantId, long categoryId) {
        Long cnt = codeSetCategoryMapper.selectCount(Wrappers.<StdCodeSetCategoryEntity>lambdaQuery()
                .eq(StdCodeSetCategoryEntity::getTenantId, tenantId)
                .eq(StdCodeSetCategoryEntity::getId, categoryId));
        return cnt != null && cnt > 0L;
    }

    @Transactional
    public CodeSetCategory createCodeSetCategory(RequestContext ctx, Long parentId, String code, String name, Integer sortOrder) {
        String normCode = code.trim().toUpperCase(Locale.ROOT);
        if (!normCode.matches("^[A-Z][A-Z0-9_]{1,62}$")) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "目录编码须以大写字母开头，仅含大写字母/数字/下划线");
        }
        if (parentId != null && !existsCodeSetCategory(ctx.tenantId(), parentId)) {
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
        StdCodeSetCategoryEntity existing = codeSetCategoryMapper.selectOne(Wrappers.<StdCodeSetCategoryEntity>lambdaQuery()
                .eq(StdCodeSetCategoryEntity::getTenantId, ctx.tenantId())
                .eq(StdCodeSetCategoryEntity::getId, id)
                .last("LIMIT 1"));
        if (existing == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "码表目录不存在: " + id);
        }
        if (parentId != null) {
            if (parentId == id) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "目录不能选择自身作为父目录");
            }
            if (!existsCodeSetCategory(ctx.tenantId(), parentId)) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "父级码表目录不存在: " + parentId);
            }
            Long cursor = parentId;
            Set<Long> visited = new HashSet<>();
            while (cursor != null && visited.add(cursor)) {
                if (cursor == id) {
                    throw new DomainException(HttpStatus.BAD_REQUEST, "父目录不能选择当前目录的子节点");
                }
                StdCodeSetCategoryEntity p = codeSetCategoryMapper.selectOne(Wrappers.<StdCodeSetCategoryEntity>lambdaQuery()
                        .select(StdCodeSetCategoryEntity::getParentId)
                        .eq(StdCodeSetCategoryEntity::getTenantId, ctx.tenantId())
                        .eq(StdCodeSetCategoryEntity::getId, cursor)
                        .last("LIMIT 1"));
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
        Long exists = codeSetCategoryMapper.selectCount(Wrappers.<StdCodeSetCategoryEntity>lambdaQuery()
                .eq(StdCodeSetCategoryEntity::getTenantId, ctx.tenantId())
                .eq(StdCodeSetCategoryEntity::getId, id));
        if (exists == null || exists == 0L) {
            throw new DomainException(HttpStatus.NOT_FOUND, "码表目录不存在: " + id);
        }
        Long children = codeSetCategoryMapper.selectCount(Wrappers.<StdCodeSetCategoryEntity>lambdaQuery()
                .eq(StdCodeSetCategoryEntity::getTenantId, ctx.tenantId())
                .eq(StdCodeSetCategoryEntity::getParentId, id));
        if (children != null && children > 0L) {
            throw new DomainException(HttpStatus.CONFLICT, "该目录下存在子目录，请先删除子目录");
        }
        Long used = codeSetMapper.selectCount(Wrappers.<StdCodeSetEntity>lambdaQuery()
                .eq(StdCodeSetEntity::getTenantId, ctx.tenantId())
                .eq(StdCodeSetEntity::getCategoryId, id));
        if (used != null && used > 0L) {
            throw new DomainException(HttpStatus.CONFLICT, "该目录下还有 " + used + " 个码表，请先移出后再删除目录");
        }
        codeSetCategoryMapper.delete(Wrappers.<StdCodeSetCategoryEntity>lambdaQuery()
                .eq(StdCodeSetCategoryEntity::getTenantId, ctx.tenantId())
                .eq(StdCodeSetCategoryEntity::getId, id));
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "DELETE_CODE_SET_CATEGORY",
                "CODE_SET_CATEGORY", String.valueOf(id), null, "DELETED", null);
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

    private static String normalizeWordRootCategory(String category) {
        if (category == null || category.isBlank()) {
            return "COMMON";
        }
        String norm = category.trim().toUpperCase(Locale.ROOT);
        if (!VALID_WORD_ROOT_CATEGORIES.contains(norm)) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "不支持的词根分类：" + category);
        }
        return norm;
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
