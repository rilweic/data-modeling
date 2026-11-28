package com.datamodeling.iam.model.entity;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@Data
@TableName("sys_approval_request")
public class SysApprovalRequestEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long workspaceId;
    private String resourceType;
    private String resourceId;
    private String title;
    private String status;
    private String requesterId;
    private String approverId;
    private String decisionComment;
    private LocalDateTime createdAt;
    private LocalDateTime decidedAt;
}
