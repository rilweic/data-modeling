package com.datamodeling.modeling.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.modeling.model.entity.MdlTableDraftEntity;
import org.apache.ibatis.annotations.Param;

public interface MdlTableDraftMapper extends BaseMapper<MdlTableDraftEntity> {

    ModelDraftJoinRow selectDraftWithTable(@Param("tenantId") long tenantId,
                                           @Param("workspaceId") long workspaceId,
                                           @Param("modelTableId") long modelTableId);

    int updateDraftOptimistic(@Param("tenantId") long tenantId,
                              @Param("modelTableId") long modelTableId,
                              @Param("subjectAreaId") Long subjectAreaId,
                              @Param("layerId") long layerId,
                              @Param("tableName") String tableName,
                              @Param("cnName") String cnName,
                              @Param("tableType") String tableType,
                              @Param("bizDescription") String bizDescription,
                              @Param("dbComment") String dbComment,
                              @Param("updatedBy") String updatedBy,
                              @Param("expectedLockVersion") int expectedLockVersion);

    int updateDraftOnReconcile(@Param("tenantId") long tenantId,
                               @Param("modelTableId") long modelTableId,
                               @Param("dbComment") String dbComment,
                               @Param("updatedBy") String updatedBy);

    class ModelDraftJoinRow {
        private Long id;
        private String engineType;
        private String logicalDbName;
        private Integer baseVersionNo;
        private Long subjectAreaId;
        private Long layerId;
        private String tableName;
        private String cnName;
        private String tableType;
        private String bizDescription;
        private String dbComment;
        private Integer lockVersion;

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public String getEngineType() { return engineType; }
        public void setEngineType(String engineType) { this.engineType = engineType; }
        public String getLogicalDbName() { return logicalDbName; }
        public void setLogicalDbName(String logicalDbName) { this.logicalDbName = logicalDbName; }
        public Integer getBaseVersionNo() { return baseVersionNo; }
        public void setBaseVersionNo(Integer baseVersionNo) { this.baseVersionNo = baseVersionNo; }
        public Long getSubjectAreaId() { return subjectAreaId; }
        public void setSubjectAreaId(Long subjectAreaId) { this.subjectAreaId = subjectAreaId; }
        public Long getLayerId() { return layerId; }
        public void setLayerId(Long layerId) { this.layerId = layerId; }
        public String getTableName() { return tableName; }
        public void setTableName(String tableName) { this.tableName = tableName; }
        public String getCnName() { return cnName; }
        public void setCnName(String cnName) { this.cnName = cnName; }
        public String getTableType() { return tableType; }
        public void setTableType(String tableType) { this.tableType = tableType; }
        public String getBizDescription() { return bizDescription; }
        public void setBizDescription(String bizDescription) { this.bizDescription = bizDescription; }
        public String getDbComment() { return dbComment; }
        public void setDbComment(String dbComment) { this.dbComment = dbComment; }
        public Integer getLockVersion() { return lockVersion; }
        public void setLockVersion(Integer lockVersion) { this.lockVersion = lockVersion; }
    }
}
