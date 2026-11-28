package com.datamodeling.standards.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.standards.model.entity.StdWordRootEntity;
import org.apache.ibatis.annotations.Param;

public interface StdWordRootMapper extends BaseMapper<StdWordRootEntity> {

    long countByCategoryForShare(@Param("tenantId") long tenantId, @Param("category") String category);
}
