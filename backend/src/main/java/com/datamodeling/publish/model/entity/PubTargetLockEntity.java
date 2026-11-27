package com.datamodeling.publish.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("pub_target_lock")
public class PubTargetLockEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long physicalInstanceId;
    private String canonicalTargetKey;
    private Long publishPlanId;
    private String lockOwnerId;
    private String lockState;
    private LocalDateTime lockedAt;
    private LocalDateTime leaseExpireAt;
    private String quarantineReason;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getPhysicalInstanceId() { return physicalInstanceId; }
    public void setPhysicalInstanceId(Long physicalInstanceId) { this.physicalInstanceId = physicalInstanceId; }
    public String getCanonicalTargetKey() { return canonicalTargetKey; }
    public void setCanonicalTargetKey(String canonicalTargetKey) { this.canonicalTargetKey = canonicalTargetKey; }
    public Long getPublishPlanId() { return publishPlanId; }
    public void setPublishPlanId(Long publishPlanId) { this.publishPlanId = publishPlanId; }
    public String getLockOwnerId() { return lockOwnerId; }
    public void setLockOwnerId(String lockOwnerId) { this.lockOwnerId = lockOwnerId; }
    public String getLockState() { return lockState; }
    public void setLockState(String lockState) { this.lockState = lockState; }
    public LocalDateTime getLockedAt() { return lockedAt; }
    public void setLockedAt(LocalDateTime lockedAt) { this.lockedAt = lockedAt; }
    public LocalDateTime getLeaseExpireAt() { return leaseExpireAt; }
    public void setLeaseExpireAt(LocalDateTime leaseExpireAt) { this.leaseExpireAt = leaseExpireAt; }
    public String getQuarantineReason() { return quarantineReason; }
    public void setQuarantineReason(String quarantineReason) { this.quarantineReason = quarantineReason; }
}
