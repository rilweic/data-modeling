package com.datamodeling.modeling.mapper;

import lombok.Data;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.modeling.model.entity.MdlColumnDraftEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface MdlColumnDraftMapper extends BaseMapper<MdlColumnDraftEntity> {

    List<DataElementColumnUsageRow> listDraftColumnsByDataElement(@Param("tenantId") long tenantId,
                                                                  @Param("dataElementId") long dataElementId);

    @Data
    class DataElementColumnUsageRow {
        private Long modelTableId;
        private String tableName;
        private String colName;
        private Integer dataElementVersion;
        private Long localClassificationId;
    }
}
