package com.datamodeling.standards.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.standards.model.entity.StdWordRootCategoryEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface StdWordRootCategoryMapper extends BaseMapper<StdWordRootCategoryEntity> {

    List<StdWordRootCategoryEntity> selectAllForUpdate(@Param("tenantId") long tenantId);

    StdWordRootCategoryEntity selectByCodeForShare(@Param("tenantId") long tenantId, @Param("code") String code);
}
