package com.datamodeling.publish.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("pub_env_deployment")
public class PubEnvDeploymentEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long modelTableId;
    private Long environmentId;
    private Integer deployedVersionNo;
    private String deployedSchemaHash;
    private Integer envMappingVersion;
    private Integer deploymentRevision;
    private Long lastPublishPlanId;
    private LocalDateTime deployedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getModelTableId() { return modelTableId; }
    public void setModelTableId(Long modelTableId) { this.modelTableId = modelTableId; }
    public Long getEnvironmentId() { return environmentId; }
    public void setEnvironmentId(Long environmentId) { this.environmentId = environmentId; }
    public Integer getDeployedVersionNo() { return deployedVersionNo; }
    public void setDeployedVersionNo(Integer deployedVersionNo) { this.deployedVersionNo = deployedVersionNo; }
    public String getDeployedSchemaHash() { return deployedSchemaHash; }
    public void setDeployedSchemaHash(String deployedSchemaHash) { this.deployedSchemaHash = deployedSchemaHash; }
    public Integer getEnvMappingVersion() { return envMappingVersion; }
    public void setEnvMappingVersion(Integer envMappingVersion) { this.envMappingVersion = envMappingVersion; }
    public Integer getDeploymentRevision() { return deploymentRevision; }
    public void setDeploymentRevision(Integer deploymentRevision) { this.deploymentRevision = deploymentRevision; }
    public Long getLastPublishPlanId() { return lastPublishPlanId; }
    public void setLastPublishPlanId(Long lastPublishPlanId) { this.lastPublishPlanId = lastPublishPlanId; }
    public LocalDateTime getDeployedAt() { return deployedAt; }
    public void setDeployedAt(LocalDateTime deployedAt) { this.deployedAt = deployedAt; }
}
