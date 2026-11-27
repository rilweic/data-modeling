package com.datamodeling.modeling.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("mdl_table_draft")
public class MdlTableDraftEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long modelTableId;
    private Integer baseVersionNo;
    private Long subjectAreaId;
    private Long layerId;
    private String tableName;
    private String cnName;
    private String tableType;
    private String bizDescription;
    private String dbComment;
    private String enginePropsJson;
    private String draftSource;
    private Integer lockVersion;
    private String createdBy;
    private LocalDateTime createdAt;
    private String updatedBy;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getModelTableId() { return modelTableId; }
    public void setModelTableId(Long modelTableId) { this.modelTableId = modelTableId; }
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
    public String getEnginePropsJson() { return enginePropsJson; }
    public void setEnginePropsJson(String enginePropsJson) { this.enginePropsJson = enginePropsJson; }
    public String getDraftSource() { return draftSource; }
    public void setDraftSource(String draftSource) { this.draftSource = draftSource; }
    public Integer getLockVersion() { return lockVersion; }
    public void setLockVersion(Integer lockVersion) { this.lockVersion = lockVersion; }
    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public String getUpdatedBy() { return updatedBy; }
    public void setUpdatedBy(String updatedBy) { this.updatedBy = updatedBy; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
