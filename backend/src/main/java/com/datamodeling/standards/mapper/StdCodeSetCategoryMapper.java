package com.datamodeling.standards.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.standards.model.entity.StdCodeSetCategoryEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface StdCodeSetCategoryMapper extends BaseMapper<StdCodeSetCategoryEntity> {

    List<StdCodeSetCategoryEntity> selectAllForUpdate(@Param("tenantId") long tenantId);

    StdCodeSetCategoryEntity selectByIdForShare(@Param("tenantId") long tenantId, @Param("id") long id);
}
