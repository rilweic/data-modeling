package com.datamodeling.publish.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("pub_publish_plan")
public class PubPublishPlanEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long workspaceId;
    private Long batchId;
    private Long parentPlanId;
    private String planType;
    private Long modelTableId;
    private Integer modelVersionNo;
    private Long environmentId;
    private Integer envMappingVersion;
    private Integer baseDeploymentRevision;
    private Long physicalInstanceId;
    private Long datasourceId;
    private String canonicalTargetKey;
    private Long baselineSnapshotId;
    private String baselineSchemaHash;
    private String targetSchemaHash;
    private String maxDataRisk;
    private String maxRuntimeImpact;
    private String execMode;
    private String status;
    private Long approvalId;
    private String createdBy;
    private LocalDateTime createdAt;
    private String updatedBy;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getWorkspaceId() { return workspaceId; }
    public void setWorkspaceId(Long workspaceId) { this.workspaceId = workspaceId; }
    public Long getBatchId() { return batchId; }
    public void setBatchId(Long batchId) { this.batchId = batchId; }
    public Long getParentPlanId() { return parentPlanId; }
    public void setParentPlanId(Long parentPlanId) { this.parentPlanId = parentPlanId; }
    public String getPlanType() { return planType; }
    public void setPlanType(String planType) { this.planType = planType; }
    public Long getModelTableId() { return modelTableId; }
    public void setModelTableId(Long modelTableId) { this.modelTableId = modelTableId; }
    public Integer getModelVersionNo() { return modelVersionNo; }
    public void setModelVersionNo(Integer modelVersionNo) { this.modelVersionNo = modelVersionNo; }
    public Long getEnvironmentId() { return environmentId; }
    public void setEnvironmentId(Long environmentId) { this.environmentId = environmentId; }
    public Integer getEnvMappingVersion() { return envMappingVersion; }
    public void setEnvMappingVersion(Integer envMappingVersion) { this.envMappingVersion = envMappingVersion; }
    public Integer getBaseDeploymentRevision() { return baseDeploymentRevision; }
    public void setBaseDeploymentRevision(Integer baseDeploymentRevision) { this.baseDeploymentRevision = baseDeploymentRevision; }
    public Long getPhysicalInstanceId() { return physicalInstanceId; }
    public void setPhysicalInstanceId(Long physicalInstanceId) { this.physicalInstanceId = physicalInstanceId; }
    public Long getDatasourceId() { return datasourceId; }
    public void setDatasourceId(Long datasourceId) { this.datasourceId = datasourceId; }
    public String getCanonicalTargetKey() { return canonicalTargetKey; }
    public void setCanonicalTargetKey(String canonicalTargetKey) { this.canonicalTargetKey = canonicalTargetKey; }
    public Long getBaselineSnapshotId() { return baselineSnapshotId; }
    public void setBaselineSnapshotId(Long baselineSnapshotId) { this.baselineSnapshotId = baselineSnapshotId; }
    public String getBaselineSchemaHash() { return baselineSchemaHash; }
    public void setBaselineSchemaHash(String baselineSchemaHash) { this.baselineSchemaHash = baselineSchemaHash; }
    public String getTargetSchemaHash() { return targetSchemaHash; }
    public void setTargetSchemaHash(String targetSchemaHash) { this.targetSchemaHash = targetSchemaHash; }
    public String getMaxDataRisk() { return maxDataRisk; }
    public void setMaxDataRisk(String maxDataRisk) { this.maxDataRisk = maxDataRisk; }
    public String getMaxRuntimeImpact() { return maxRuntimeImpact; }
    public void setMaxRuntimeImpact(String maxRuntimeImpact) { this.maxRuntimeImpact = maxRuntimeImpact; }
    public String getExecMode() { return execMode; }
    public void setExecMode(String execMode) { this.execMode = execMode; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Long getApprovalId() { return approvalId; }
    public void setApprovalId(Long approvalId) { this.approvalId = approvalId; }
    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public String getUpdatedBy() { return updatedBy; }
    public void setUpdatedBy(String updatedBy) { this.updatedBy = updatedBy; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
