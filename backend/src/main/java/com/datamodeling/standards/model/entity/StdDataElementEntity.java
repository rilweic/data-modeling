package com.datamodeling.standards.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("std_data_element")
public class StdDataElementEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long subjectAreaId;
    private String code;
    private String cnName;
    private String enName;
    private Integer latestVersion;
    private Long currentClassificationId;
    private String status;
    private LocalDateTime deprecatedAt;
    private String createdBy;
    private LocalDateTime createdAt;
    private String updatedBy;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getSubjectAreaId() { return subjectAreaId; }
    public void setSubjectAreaId(Long subjectAreaId) { this.subjectAreaId = subjectAreaId; }
    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
    public String getCnName() { return cnName; }
    public void setCnName(String cnName) { this.cnName = cnName; }
    public String getEnName() { return enName; }
    public void setEnName(String enName) { this.enName = enName; }
    public Integer getLatestVersion() { return latestVersion; }
    public void setLatestVersion(Integer latestVersion) { this.latestVersion = latestVersion; }
    public Long getCurrentClassificationId() { return currentClassificationId; }
    public void setCurrentClassificationId(Long currentClassificationId) { this.currentClassificationId = currentClassificationId; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public LocalDateTime getDeprecatedAt() { return deprecatedAt; }
    public void setDeprecatedAt(LocalDateTime deprecatedAt) { this.deprecatedAt = deprecatedAt; }
    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public String getUpdatedBy() { return updatedBy; }
    public void setUpdatedBy(String updatedBy) { this.updatedBy = updatedBy; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
