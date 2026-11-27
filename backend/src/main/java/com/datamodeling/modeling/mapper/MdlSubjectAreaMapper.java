package com.datamodeling.modeling.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.modeling.model.entity.MdlSubjectAreaEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface MdlSubjectAreaMapper extends BaseMapper<MdlSubjectAreaEntity> {

    List<MdlSubjectAreaEntity> listOrderedByParent(@Param("tenantId") long tenantId);
}
