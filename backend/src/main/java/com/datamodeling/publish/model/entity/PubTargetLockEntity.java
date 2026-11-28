package com.datamodeling.publish.model.entity;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@Data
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
}
