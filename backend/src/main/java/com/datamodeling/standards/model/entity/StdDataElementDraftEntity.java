package com.datamodeling.standards.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("std_data_element_draft")
public class StdDataElementDraftEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long dataElementId;
    private Long subjectAreaId;
    private String cnName;
    private String enName;
    private String logicalType;
    private Integer lengthVal;
    private Integer scaleVal;
    private Boolean nullableDefault;
    private String defaultValue;
    private Long codeSetId;
    private Integer codeSetVersion;
    private Long classificationId;
    private String changeSummary;
    private Integer lockVersion;
    private String createdBy;
    private LocalDateTime createdAt;
    private String updatedBy;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getDataElementId() { return dataElementId; }
    public void setDataElementId(Long dataElementId) { this.dataElementId = dataElementId; }
    public Long getSubjectAreaId() { return subjectAreaId; }
    public void setSubjectAreaId(Long subjectAreaId) { this.subjectAreaId = subjectAreaId; }
    public String getCnName() { return cnName; }
    public void setCnName(String cnName) { this.cnName = cnName; }
    public String getEnName() { return enName; }
    public void setEnName(String enName) { this.enName = enName; }
    public String getLogicalType() { return logicalType; }
    public void setLogicalType(String logicalType) { this.logicalType = logicalType; }
    public Integer getLengthVal() { return lengthVal; }
    public void setLengthVal(Integer lengthVal) { this.lengthVal = lengthVal; }
    public Integer getScaleVal() { return scaleVal; }
    public void setScaleVal(Integer scaleVal) { this.scaleVal = scaleVal; }
    public Boolean getNullableDefault() { return nullableDefault; }
    public void setNullableDefault(Boolean nullableDefault) { this.nullableDefault = nullableDefault; }
    public String getDefaultValue() { return defaultValue; }
    public void setDefaultValue(String defaultValue) { this.defaultValue = defaultValue; }
    public Long getCodeSetId() { return codeSetId; }
    public void setCodeSetId(Long codeSetId) { this.codeSetId = codeSetId; }
    public Integer getCodeSetVersion() { return codeSetVersion; }
    public void setCodeSetVersion(Integer codeSetVersion) { this.codeSetVersion = codeSetVersion; }
    public Long getClassificationId() { return classificationId; }
    public void setClassificationId(Long classificationId) { this.classificationId = classificationId; }
    public String getChangeSummary() { return changeSummary; }
    public void setChangeSummary(String changeSummary) { this.changeSummary = changeSummary; }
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
