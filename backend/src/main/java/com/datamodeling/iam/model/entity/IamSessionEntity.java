package com.datamodeling.iam.model.entity;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@Data
@TableName("iam_session")
public class IamSessionEntity {

    @TableId(type = IdType.INPUT)
    private String token;
    private Long userId;
    private Long tenantId;
    private String username;
    private String displayName;
    private String roleCode;
    private LocalDateTime expiresAt;
    private LocalDateTime createdAt;
}
