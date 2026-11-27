package com.datamodeling.modeling.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.modeling.model.entity.MdlTableEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface MdlTableMapper extends BaseMapper<MdlTableEntity> {

    List<ModelTableJoinRow> listModelTableRows(@Param("tenantId") long tenantId, @Param("workspaceId") long workspaceId);

    Integer selectLatestPublishedVersionForUpdate(@Param("tenantId") long tenantId, @Param("modelTableId") long modelTableId);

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

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public Long getWorkspaceId() { return workspaceId; }
        public void setWorkspaceId(Long workspaceId) { this.workspaceId = workspaceId; }
        public Long getSubjectAreaId() { return subjectAreaId; }
        public void setSubjectAreaId(Long subjectAreaId) { this.subjectAreaId = subjectAreaId; }
        public Long getLayerId() { return layerId; }
        public void setLayerId(Long layerId) { this.layerId = layerId; }
        public String getLayerCode() { return layerCode; }
        public void setLayerCode(String layerCode) { this.layerCode = layerCode; }
        public String getEngineType() { return engineType; }
        public void setEngineType(String engineType) { this.engineType = engineType; }
        public String getLogicalDbName() { return logicalDbName; }
        public void setLogicalDbName(String logicalDbName) { this.logicalDbName = logicalDbName; }
        public String getTableName() { return tableName; }
        public void setTableName(String tableName) { this.tableName = tableName; }
        public String getCnName() { return cnName; }
        public void setCnName(String cnName) { this.cnName = cnName; }
        public String getTableType() { return tableType; }
        public void setTableType(String tableType) { this.tableType = tableType; }
        public Integer getLatestPublishedVersion() { return latestPublishedVersion; }
        public void setLatestPublishedVersion(Integer latestPublishedVersion) { this.latestPublishedVersion = latestPublishedVersion; }
        public String getStatus() { return status; }
        public void setStatus(String status) { this.status = status; }
    }
}
