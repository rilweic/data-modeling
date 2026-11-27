package com.datamodeling.modeling.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("mdl_table_target_lock")
public class MdlTableTargetLockEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long physicalInstanceId;
    private String canonicalTargetKey;
    private Long modelTableId;
    private Long environmentId;
    private String createdBy;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getPhysicalInstanceId() { return physicalInstanceId; }
    public void setPhysicalInstanceId(Long physicalInstanceId) { this.physicalInstanceId = physicalInstanceId; }
    public String getCanonicalTargetKey() { return canonicalTargetKey; }
    public void setCanonicalTargetKey(String canonicalTargetKey) { this.canonicalTargetKey = canonicalTargetKey; }
    public Long getModelTableId() { return modelTableId; }
    public void setModelTableId(Long modelTableId) { this.modelTableId = modelTableId; }
    public Long getEnvironmentId() { return environmentId; }
    public void setEnvironmentId(Long environmentId) { this.environmentId = environmentId; }
    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
