package com.datamodeling.modeling.mapper;

import lombok.Data;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.modeling.model.entity.MdlTableRelationEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface MdlTableRelationMapper extends BaseMapper<MdlTableRelationEntity> {

    List<TableRelationJoinRow> listRelationViews(@Param("tenantId") long tenantId, @Param("workspaceId") long workspaceId);

    TableRelationJoinRow selectRelationViewById(@Param("tenantId") long tenantId, @Param("id") long id);

    @Data
    class TableRelationJoinRow {
        private Long id;
        private Long sourceTableId;
        private String sourceTableName;
        private String sourceColName;
        private Long targetTableId;
        private String targetTableName;
        private String targetColName;
        private String relationType;
    }
}
