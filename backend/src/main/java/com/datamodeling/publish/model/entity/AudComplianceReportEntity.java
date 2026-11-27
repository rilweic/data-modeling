package com.datamodeling.publish.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("aud_compliance_report")
public class AudComplianceReportEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long workspaceId;
    private Long modelTableId;
    private Long environmentId;
    private BigDecimal complianceScore;
    private Boolean namingOk;
    private Integer versionDriftCount;
    private String schemaDriftStatus;
    private String detailJson;
    private LocalDateTime auditedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getWorkspaceId() { return workspaceId; }
    public void setWorkspaceId(Long workspaceId) { this.workspaceId = workspaceId; }
    public Long getModelTableId() { return modelTableId; }
    public void setModelTableId(Long modelTableId) { this.modelTableId = modelTableId; }
    public Long getEnvironmentId() { return environmentId; }
    public void setEnvironmentId(Long environmentId) { this.environmentId = environmentId; }
    public BigDecimal getComplianceScore() { return complianceScore; }
    public void setComplianceScore(BigDecimal complianceScore) { this.complianceScore = complianceScore; }
    public Boolean getNamingOk() { return namingOk; }
    public void setNamingOk(Boolean namingOk) { this.namingOk = namingOk; }
    public Integer getVersionDriftCount() { return versionDriftCount; }
    public void setVersionDriftCount(Integer versionDriftCount) { this.versionDriftCount = versionDriftCount; }
    public String getSchemaDriftStatus() { return schemaDriftStatus; }
    public void setSchemaDriftStatus(String schemaDriftStatus) { this.schemaDriftStatus = schemaDriftStatus; }
    public String getDetailJson() { return detailJson; }
    public void setDetailJson(String detailJson) { this.detailJson = detailJson; }
    public LocalDateTime getAuditedAt() { return auditedAt; }
    public void setAuditedAt(LocalDateTime auditedAt) { this.auditedAt = auditedAt; }
}
