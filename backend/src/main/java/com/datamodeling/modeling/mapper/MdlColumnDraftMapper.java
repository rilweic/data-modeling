package com.datamodeling.modeling.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.modeling.model.entity.MdlColumnDraftEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface MdlColumnDraftMapper extends BaseMapper<MdlColumnDraftEntity> {

    List<DataElementColumnUsageRow> listDraftColumnsByDataElement(@Param("tenantId") long tenantId,
                                                                  @Param("dataElementId") long dataElementId);

    class DataElementColumnUsageRow {
        private Long modelTableId;
        private String tableName;
        private String colName;
        private Integer dataElementVersion;
        private Long localClassificationId;

        public Long getModelTableId() { return modelTableId; }
        public void setModelTableId(Long modelTableId) { this.modelTableId = modelTableId; }
        public String getTableName() { return tableName; }
        public void setTableName(String tableName) { this.tableName = tableName; }
        public String getColName() { return colName; }
        public void setColName(String colName) { this.colName = colName; }
        public Integer getDataElementVersion() { return dataElementVersion; }
        public void setDataElementVersion(Integer dataElementVersion) { this.dataElementVersion = dataElementVersion; }
        public Long getLocalClassificationId() { return localClassificationId; }
        public void setLocalClassificationId(Long localClassificationId) { this.localClassificationId = localClassificationId; }
    }
}
