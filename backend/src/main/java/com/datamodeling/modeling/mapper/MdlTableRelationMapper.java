package com.datamodeling.modeling.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.modeling.model.entity.MdlTableRelationEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface MdlTableRelationMapper extends BaseMapper<MdlTableRelationEntity> {

    List<TableRelationJoinRow> listRelationViews(@Param("tenantId") long tenantId, @Param("workspaceId") long workspaceId);

    TableRelationJoinRow selectRelationViewById(@Param("tenantId") long tenantId, @Param("id") long id);

    class TableRelationJoinRow {
        private Long id;
        private Long sourceTableId;
        private String sourceTableName;
        private String sourceColName;
        private Long targetTableId;
        private String targetTableName;
        private String targetColName;
        private String relationType;

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public Long getSourceTableId() { return sourceTableId; }
        public void setSourceTableId(Long sourceTableId) { this.sourceTableId = sourceTableId; }
        public String getSourceTableName() { return sourceTableName; }
        public void setSourceTableName(String sourceTableName) { this.sourceTableName = sourceTableName; }
        public String getSourceColName() { return sourceColName; }
        public void setSourceColName(String sourceColName) { this.sourceColName = sourceColName; }
        public Long getTargetTableId() { return targetTableId; }
        public void setTargetTableId(Long targetTableId) { this.targetTableId = targetTableId; }
        public String getTargetTableName() { return targetTableName; }
        public void setTargetTableName(String targetTableName) { this.targetTableName = targetTableName; }
        public String getTargetColName() { return targetColName; }
        public void setTargetColName(String targetColName) { this.targetColName = targetColName; }
        public String getRelationType() { return relationType; }
        public void setRelationType(String relationType) { this.relationType = relationType; }
    }
}
