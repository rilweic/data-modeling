package com.datamodeling.modeling.mapper;

import lombok.Data;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.modeling.model.entity.MdlTableEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface MdlTableMapper extends BaseMapper<MdlTableEntity> {

    List<ModelTableJoinRow> listModelTableRows(@Param("tenantId") long tenantId, @Param("workspaceId") long workspaceId);

    Integer selectLatestPublishedVersionForUpdate(@Param("tenantId") long tenantId, @Param("modelTableId") long modelTableId);

    @Data
    class ModelTableJoinRow {
        private Long id;
        private Long workspaceId;
        private Long subjectAreaId;
        private Long layerId;
        private String layerCode;
        private String engineType;
        private String logicalDbName;
        private String tableName;
        private String cnName;
        private String tableType;
        private Integer latestPublishedVersion;
        private String status;
    }
}
