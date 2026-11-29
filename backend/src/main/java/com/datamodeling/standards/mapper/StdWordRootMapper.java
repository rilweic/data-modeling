package com.datamodeling.standards.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.standards.model.entity.StdWordRootEntity;
import lombok.Data;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface StdWordRootMapper extends BaseMapper<StdWordRootEntity> {

    List<CategoryCountRow> countGroupByCategory(
            @Param("tenantId") long tenantId,
            @Param("status") String status,
            @Param("likeKeyword") String likeKeyword
    );

    @Data
    class CategoryCountRow {
        private String category;
        private Long cnt;
    }
}
