package com.datamodeling.modeling.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.datamodeling.modeling.mapper.MdlSubjectAreaMapper;
import com.datamodeling.modeling.model.entity.MdlSubjectAreaEntity;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Read-only query service for subject areas shared across modules (e.g. standards -> modeling)
 * without introducing circular dependencies with ModelingService.
 */
@Service
public class SubjectAreaQueryService {

    private final MdlSubjectAreaMapper subjectAreaMapper;

    public SubjectAreaQueryService(MdlSubjectAreaMapper subjectAreaMapper) {
        this.subjectAreaMapper = subjectAreaMapper;
    }

    public record SubjectAreaRef(long id, Long parentId, String code, String name) {}

    public boolean existsInTenant(long tenantId, long subjectAreaId) {
        Long cnt = subjectAreaMapper.selectCount(Wrappers.<MdlSubjectAreaEntity>lambdaQuery()
                .eq(MdlSubjectAreaEntity::getTenantId, tenantId)
                .eq(MdlSubjectAreaEntity::getId, subjectAreaId));
        return cnt != null && cnt > 0L;
    }

    public List<SubjectAreaRef> listOrderedByParent(long tenantId) {
        return subjectAreaMapper.listOrderedByParent(tenantId).stream()
                .map(e -> new SubjectAreaRef(e.getId(), e.getParentId(), e.getCode(), e.getName()))
                .toList();
    }
}
