package com.datamodeling.modeling.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("mdl_column_version")
public class MdlColumnVersionEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long modelTableVersionId;
    private Integer colOrder;
    private String colName;
    private String cnName;
    private String physicalType;
    private Integer lengthVal;
    private Integer scaleVal;
    private Boolean unsignedFlag;
    private Boolean nullable;
    private Boolean isPk;
    private Boolean autoIncrement;
    private String defaultKind;
    private String defaultValue;
    private Boolean onUpdateCurrentTs;
    private String bizDescription;
    private String dbComment;
    private Long dataElementId;
    private Integer dataElementVersion;
    private Long pinnedClassificationId;
    private Long localClassificationId;
    private String overrideFlagsJson;
    private String overrideReason;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getModelTableVersionId() { return modelTableVersionId; }
    public void setModelTableVersionId(Long modelTableVersionId) { this.modelTableVersionId = modelTableVersionId; }
    public Integer getColOrder() { return colOrder; }
    public void setColOrder(Integer colOrder) { this.colOrder = colOrder; }
    public String getColName() { return colName; }
    public void setColName(String colName) { this.colName = colName; }
    public String getCnName() { return cnName; }
    public void setCnName(String cnName) { this.cnName = cnName; }
    public String getPhysicalType() { return physicalType; }
    public void setPhysicalType(String physicalType) { this.physicalType = physicalType; }
    public Integer getLengthVal() { return lengthVal; }
    public void setLengthVal(Integer lengthVal) { this.lengthVal = lengthVal; }
    public Integer getScaleVal() { return scaleVal; }
    public void setScaleVal(Integer scaleVal) { this.scaleVal = scaleVal; }
    public Boolean getUnsignedFlag() { return unsignedFlag; }
    public void setUnsignedFlag(Boolean unsignedFlag) { this.unsignedFlag = unsignedFlag; }
    public Boolean getNullable() { return nullable; }
    public void setNullable(Boolean nullable) { this.nullable = nullable; }
    public Boolean getIsPk() { return isPk; }
    public void setIsPk(Boolean isPk) { this.isPk = isPk; }
    public Boolean getAutoIncrement() { return autoIncrement; }
    public void setAutoIncrement(Boolean autoIncrement) { this.autoIncrement = autoIncrement; }
    public String getDefaultKind() { return defaultKind; }
    public void setDefaultKind(String defaultKind) { this.defaultKind = defaultKind; }
    public String getDefaultValue() { return defaultValue; }
    public void setDefaultValue(String defaultValue) { this.defaultValue = defaultValue; }
    public Boolean getOnUpdateCurrentTs() { return onUpdateCurrentTs; }
    public void setOnUpdateCurrentTs(Boolean onUpdateCurrentTs) { this.onUpdateCurrentTs = onUpdateCurrentTs; }
    public String getBizDescription() { return bizDescription; }
    public void setBizDescription(String bizDescription) { this.bizDescription = bizDescription; }
    public String getDbComment() { return dbComment; }
    public void setDbComment(String dbComment) { this.dbComment = dbComment; }
    public Long getDataElementId() { return dataElementId; }
    public void setDataElementId(Long dataElementId) { this.dataElementId = dataElementId; }
    public Integer getDataElementVersion() { return dataElementVersion; }
    public void setDataElementVersion(Integer dataElementVersion) { this.dataElementVersion = dataElementVersion; }
    public Long getPinnedClassificationId() { return pinnedClassificationId; }
    public void setPinnedClassificationId(Long pinnedClassificationId) { this.pinnedClassificationId = pinnedClassificationId; }
    public Long getLocalClassificationId() { return localClassificationId; }
    public void setLocalClassificationId(Long localClassificationId) { this.localClassificationId = localClassificationId; }
    public String getOverrideFlagsJson() { return overrideFlagsJson; }
    public void setOverrideFlagsJson(String overrideFlagsJson) { this.overrideFlagsJson = overrideFlagsJson; }
    public String getOverrideReason() { return overrideReason; }
    public void setOverrideReason(String overrideReason) { this.overrideReason = overrideReason; }
}
