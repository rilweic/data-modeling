package com.datamodeling.modeling.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("mdl_table_version")
public class MdlTableVersionEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long modelTableId;
    private Integer versionNo;
    private String changeType;
    private Long subjectAreaId;
    private Long layerId;
    private String engineType;
    private String logicalDbName;
    private String tableName;
    private String cnName;
    private String tableType;
    private String bizDescription;
    private String dbComment;
    private String enginePropsJson;
    private String canonicalSchemaHash;
    private String publishedBy;
    private LocalDateTime publishedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getModelTableId() { return modelTableId; }
    public void setModelTableId(Long modelTableId) { this.modelTableId = modelTableId; }
    public Integer getVersionNo() { return versionNo; }
    public void setVersionNo(Integer versionNo) { this.versionNo = versionNo; }
    public String getChangeType() { return changeType; }
    public void setChangeType(String changeType) { this.changeType = changeType; }
    public Long getSubjectAreaId() { return subjectAreaId; }
    public void setSubjectAreaId(Long subjectAreaId) { this.subjectAreaId = subjectAreaId; }
    public Long getLayerId() { return layerId; }
    public void setLayerId(Long layerId) { this.layerId = layerId; }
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
    public String getBizDescription() { return bizDescription; }
    public void setBizDescription(String bizDescription) { this.bizDescription = bizDescription; }
    public String getDbComment() { return dbComment; }
    public void setDbComment(String dbComment) { this.dbComment = dbComment; }
    public String getEnginePropsJson() { return enginePropsJson; }
    public void setEnginePropsJson(String enginePropsJson) { this.enginePropsJson = enginePropsJson; }
    public String getCanonicalSchemaHash() { return canonicalSchemaHash; }
    public void setCanonicalSchemaHash(String canonicalSchemaHash) { this.canonicalSchemaHash = canonicalSchemaHash; }
    public String getPublishedBy() { return publishedBy; }
    public void setPublishedBy(String publishedBy) { this.publishedBy = publishedBy; }
    public LocalDateTime getPublishedAt() { return publishedAt; }
    public void setPublishedAt(LocalDateTime publishedAt) { this.publishedAt = publishedAt; }
}
