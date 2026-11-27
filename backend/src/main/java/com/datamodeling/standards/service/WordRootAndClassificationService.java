package com.datamodeling.standards.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.standards.domain.StandardModels.Classification;
import com.datamodeling.standards.domain.StandardModels.TranslationResult;
import com.datamodeling.standards.domain.StandardModels.WordRoot;
import com.datamodeling.standards.domain.WordRootTranslator;
import com.datamodeling.standards.mapper.StdClassificationMapper;
import com.datamodeling.standards.mapper.StdWordRootMapper;
import com.datamodeling.standards.model.entity.StdClassificationEntity;
import com.datamodeling.standards.model.entity.StdWordRootEntity;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Service
public class WordRootAndClassificationService {

    private final StdWordRootMapper wordRootMapper;
    private final StdClassificationMapper classificationMapper;
    private final AuditAndOutboxWriter auditWriter;
    private final WordRootTranslator translator = new WordRootTranslator();

    public WordRootAndClassificationService(
            StdWordRootMapper wordRootMapper,
            StdClassificationMapper classificationMapper,
            AuditAndOutboxWriter auditWriter
    ) {
        this.wordRootMapper = wordRootMapper;
        this.classificationMapper = classificationMapper;
        this.auditWriter = auditWriter;
    }

    public List<WordRoot> listWordRoots(long tenantId, String keyword) {
        LambdaQueryWrapper<StdWordRootEntity> qw = Wrappers.<StdWordRootEntity>lambdaQuery()
                .eq(StdWordRootEntity::getTenantId, tenantId)
                .orderByDesc(StdWordRootEntity::getId);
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
        String normalizedAbbr = enAbbr.trim().toLowerCase(Locale.ROOT);
        String finalStatus = (status == null || status.isBlank()) ? "PUBLISHED" : status.trim().toUpperCase(Locale.ROOT);

        StdWordRootEntity entity = new StdWordRootEntity();
        entity.setTenantId(ctx.tenantId());
        entity.setCnName(cnName.trim());
        entity.setEnAbbr(normalizedAbbr);
        entity.setEnFull(enFull.trim());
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
        WordRoot before = getWordRoot(ctx.tenantId(), id);
        String finalStatus = (status == null || status.isBlank()) ? before.status() : status.trim().toUpperCase(Locale.ROOT);
        wordRootMapper.update(null, Wrappers.<StdWordRootEntity>lambdaUpdate()
                .set(StdWordRootEntity::getCnName, cnName.trim())
                .set(StdWordRootEntity::getEnFull, enFull.trim())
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
        List<WordRoot> roots = listWordRoots(tenantId, null);
        return translator.translate(chinesePhrase, roots);
    }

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
                e.getEnFull(), e.getStatus(), e.getUpdatedAt()
        );
    }
}
