package com.datamodeling.standards.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.standards.domain.StandardModels.WordRootCategory;
import com.datamodeling.standards.mapper.StdWordRootCategoryMapper;
import com.datamodeling.standards.mapper.StdWordRootMapper;
import com.datamodeling.standards.model.entity.StdWordRootCategoryEntity;
import com.datamodeling.standards.model.entity.StdWordRootEntity;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 词根分类维护。{@code std_word_root.category} 存的是分类编码，编码是词根引用的稳定标识，
 * 因此创建后不可修改；删除仍被引用的分类时必须显式指定迁移目标，避免词根悬空。
 */
@Service
public class WordRootCategoryService {

    /** 查询词根时表示"全部分类"的保留编码；新建分类禁止使用。 */
    public static final String ALL_CATEGORY_CODE = "ALL";

    /** 默认分类：新租户初始化时写入，编码固定，可改名，删除后不再自动补回。 */
    private static final List<DefaultCategory> DEFAULTS = List.of(
            new DefaultCategory("COMMON", "通用基础", 10),
            new DefaultCategory("ENTITY", "业务实体", 20),
            new DefaultCategory("TIME_METRIC", "时间与度量", 30),
            new DefaultCategory("STATUS_TYPE", "状态与类型", 40),
            new DefaultCategory("BIZ_DOMAIN", "业务专用", 50)
    );

    private record DefaultCategory(String code, String name, int sortOrder) {}

    private final StdWordRootCategoryMapper categoryMapper;
    private final StdWordRootMapper wordRootMapper;
    private final AuditAndOutboxWriter auditWriter;

    public WordRootCategoryService(StdWordRootCategoryMapper categoryMapper,
                                   StdWordRootMapper wordRootMapper,
                                   AuditAndOutboxWriter auditWriter) {
        this.categoryMapper = categoryMapper;
        this.wordRootMapper = wordRootMapper;
        this.auditWriter = auditWriter;
    }

    /** 纯读取，不做任何写入（分类由显式初始化或新建操作产生）。 */
    public List<WordRootCategory> list(long tenantId) {
        return categoryMapper.selectList(Wrappers.<StdWordRootCategoryEntity>lambdaQuery()
                        .eq(StdWordRootCategoryEntity::getTenantId, tenantId)
                        .orderByAsc(StdWordRootCategoryEntity::getSortOrder)
                        .orderByAsc(StdWordRootCategoryEntity::getId))
                .stream()
                .map(this::toModel)
                .toList();
    }

    public boolean isDefaultCode(String code) {
        return code != null && DEFAULTS.stream().anyMatch(d -> d.code().equals(code));
    }

    @Transactional
    public List<WordRootCategory> initializeDefaults(RequestContext ctx) {
        if (count(ctx.tenantId()) == 0L) {
            insertDefaults(ctx.tenantId(), ctx.actorId());
            auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "INITIALIZE_WORD_ROOT_CATEGORIES",
                    "WORD_ROOT_CATEGORY", "-", null,
                    DEFAULTS.stream().map(DefaultCategory::code).toList(), null);
        }
        return list(ctx.tenantId());
    }

    @Transactional
    public WordRootCategory create(RequestContext ctx, String code, String name, Integer sortOrder) {
        String normCode = code.trim().toUpperCase(Locale.ROOT);
        if (ALL_CATEGORY_CODE.equals(normCode)) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "编码 ALL 为系统保留字，请使用其他编码");
        }
        if (!normCode.matches("^[A-Z][A-Z0-9_]{1,31}$")) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "分类编码须以大写字母开头，仅含大写字母/数字/下划线，长度 2~32");
        }
        StdWordRootCategoryEntity entity = new StdWordRootCategoryEntity();
        entity.setTenantId(ctx.tenantId());
        entity.setCode(normCode);
        entity.setName(name.trim());
        entity.setSortOrder(sortOrder == null ? nextSortOrder(ctx.tenantId()) : sortOrder);
        entity.setCreatedBy(ctx.actorId());
        entity.setUpdatedBy(ctx.actorId());
        try {
            categoryMapper.insert(entity);
        } catch (DuplicateKeyException ex) {
            throw new DomainException(HttpStatus.CONFLICT, "词根分类编码已存在: " + normCode);
        }
        WordRootCategory created = toModel(entity);
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "CREATE_WORD_ROOT_CATEGORY",
                "WORD_ROOT_CATEGORY", String.valueOf(entity.getId()), null, created, null);
        return created;
    }

    @Transactional
    public WordRootCategory update(RequestContext ctx, long id, String name, Integer sortOrder) {
        StdWordRootCategoryEntity existing = requireCategory(ctx.tenantId(), id);
        int nextOrder = sortOrder != null ? sortOrder
                : (existing.getSortOrder() == null ? 10 : existing.getSortOrder());
        categoryMapper.update(null, Wrappers.<StdWordRootCategoryEntity>lambdaUpdate()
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

    /**
     * 按传入顺序重排全部分类：一次提交完整 id 列表，服务端按 10 的步长重新编号，
     * 避免前端逐条改 sortOrder 时出现中间态。
     */
    @Transactional
    public void reorder(RequestContext ctx, List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "排序列表不能为空");
        }
        Set<Long> requested = new HashSet<>(ids);
        if (requested.size() != ids.size()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "排序列表存在重复分类");
        }
        Map<Long, StdWordRootCategoryEntity> locked = lockAll(ctx.tenantId());
        if (requested.size() != locked.size() || !locked.keySet().containsAll(requested)) {
            throw new DomainException(HttpStatus.CONFLICT, "分类列表已变化，请刷新后重试");
        }
        for (int i = 0; i < ids.size(); i++) {
            categoryMapper.update(null, Wrappers.<StdWordRootCategoryEntity>lambdaUpdate()
                    .set(StdWordRootCategoryEntity::getSortOrder, (i + 1) * 10)
                    .set(StdWordRootCategoryEntity::getUpdatedBy, ctx.actorId())
                    .eq(StdWordRootCategoryEntity::getTenantId, ctx.tenantId())
                    .eq(StdWordRootCategoryEntity::getId, ids.get(i)));
        }
    }

    /**
     * 删除分类。分类下仍有词根时必须给出 {@code reassignToCode}，词根会整体迁移到目标分类后再删除，
     * 不再要求调用方逐条改绑。锁住本租户全部分类行，使引用的校验与迁移对并发改绑/删除串行化。
     */
    @Transactional
    public void delete(RequestContext ctx, long id, String reassignToCode) {
        Map<Long, StdWordRootCategoryEntity> locked = lockAll(ctx.tenantId());
        StdWordRootCategoryEntity existing = locked.get(id);
        if (existing == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "词根分类不存在: " + id);
        }
        if (locked.size() <= 1) {
            throw new DomainException(HttpStatus.CONFLICT, "系统至少需保留一个词根分类");
        }
        long used = countWordRoots(ctx.tenantId(), existing.getCode());
        String movedTo = null;
        if (used > 0L) {
            if (reassignToCode == null || reassignToCode.isBlank()) {
                throw new DomainException(HttpStatus.CONFLICT,
                        "该分类下还有 " + used + " 个词根，请选择迁移目标分类后再删除");
            }
            String targetCode = reassignToCode.trim().toUpperCase(Locale.ROOT);
            StdWordRootCategoryEntity target = locked.values().stream()
                    .filter(c -> targetCode.equals(c.getCode()))
                    .findFirst()
                    .orElseThrow(() -> new DomainException(HttpStatus.BAD_REQUEST,
                            "迁移目标分类不存在：" + reassignToCode));
            if (target.getId() != null && target.getId() == id) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "迁移目标不能是当前分类");
            }
            wordRootMapper.update(null, Wrappers.<StdWordRootEntity>lambdaUpdate()
                    .set(StdWordRootEntity::getCategory, target.getCode())
                    .set(StdWordRootEntity::getUpdatedBy, ctx.actorId())
                    .eq(StdWordRootEntity::getTenantId, ctx.tenantId())
                    .eq(StdWordRootEntity::getCategory, existing.getCode()));
            movedTo = target.getCode();
        }
        categoryMapper.delete(Wrappers.<StdWordRootCategoryEntity>lambdaQuery()
                .eq(StdWordRootCategoryEntity::getTenantId, ctx.tenantId())
                .eq(StdWordRootCategoryEntity::getId, id));
        auditWriter.recordAudit(ctx.tenantId(), null, ctx.actorId(), "DELETE_WORD_ROOT_CATEGORY",
                "WORD_ROOT_CATEGORY", String.valueOf(id), existing.getCode(),
                movedTo == null ? "DELETED" : "MOVED_TO_" + movedTo, null);
    }

    /**
     * 对分类持共享锁并确认存在：让并发删除分类的 FOR UPDATE 等待引用方提交后再计数，
     * 同时阻止"校验通过后被并发删除"的 TOCTOU。
     */
    public void lockForShare(long tenantId, String code) {
        StdWordRootCategoryEntity locked = categoryMapper.selectByCodeForShare(tenantId, code);
        if (locked == null) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "词根分类不存在：" + code);
        }
    }

    /** 无分类配置时补齐默认分类（供存量词根写入等隐式路径使用）。 */
    @Transactional
    public void ensureDefaults(long tenantId, String actorId) {
        if (count(tenantId) == 0L) {
            insertDefaults(tenantId, actorId);
        }
    }

    private long count(long tenantId) {
        Long total = categoryMapper.selectCount(Wrappers.<StdWordRootCategoryEntity>lambdaQuery()
                .eq(StdWordRootCategoryEntity::getTenantId, tenantId));
        return total == null ? 0L : total;
    }

    private int nextSortOrder(long tenantId) {
        List<StdWordRootCategoryEntity> rows = categoryMapper.selectList(
                Wrappers.<StdWordRootCategoryEntity>lambdaQuery()
                        .select(StdWordRootCategoryEntity::getSortOrder)
                        .eq(StdWordRootCategoryEntity::getTenantId, tenantId));
        return rows.stream()
                .map(StdWordRootCategoryEntity::getSortOrder)
                .filter(Objects::nonNull)
                .max(Integer::compareTo)
                .orElse(50) + 10;
    }

    private long countWordRoots(long tenantId, String categoryCode) {
        Long used = wordRootMapper.selectCount(Wrappers.<StdWordRootEntity>lambdaQuery()
                .eq(StdWordRootEntity::getTenantId, tenantId)
                .eq(StdWordRootEntity::getCategory, categoryCode));
        return used == null ? 0L : used;
    }

    private Map<Long, StdWordRootCategoryEntity> lockAll(long tenantId) {
        List<StdWordRootCategoryEntity> rows = categoryMapper.selectAllForUpdate(tenantId);
        Map<Long, StdWordRootCategoryEntity> byId = rows.stream()
                .collect(Collectors.toMap(StdWordRootCategoryEntity::getId, Function.identity(),
                        (a, b) -> a, LinkedHashMap::new));
        return byId;
    }

    private StdWordRootCategoryEntity requireCategory(long tenantId, long id) {
        StdWordRootCategoryEntity existing = categoryMapper.selectOne(
                Wrappers.<StdWordRootCategoryEntity>lambdaQuery()
                        .eq(StdWordRootCategoryEntity::getTenantId, tenantId)
                        .eq(StdWordRootCategoryEntity::getId, id)
                        .last("LIMIT 1"));
        if (existing == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "词根分类不存在: " + id);
        }
        return existing;
    }

    private void insertDefaults(long tenantId, String actorId) {
        for (DefaultCategory seed : DEFAULTS) {
            StdWordRootCategoryEntity entity = new StdWordRootCategoryEntity();
            entity.setTenantId(tenantId);
            entity.setCode(seed.code());
            entity.setName(seed.name());
            entity.setSortOrder(seed.sortOrder());
            entity.setCreatedBy(actorId);
            entity.setUpdatedBy(actorId);
            try {
                categoryMapper.insert(entity);
            } catch (DuplicateKeyException ignored) {
                // 并发初始化：另一请求已写入该编码
            }
        }
    }

    private WordRootCategory toModel(StdWordRootCategoryEntity c) {
        return new WordRootCategory(c.getId(), c.getTenantId(), c.getCode(), c.getName(),
                c.getSortOrder() == null ? 10 : c.getSortOrder());
    }
}
