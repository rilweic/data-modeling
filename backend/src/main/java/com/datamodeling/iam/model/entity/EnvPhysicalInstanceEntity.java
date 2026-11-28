package com.datamodeling.iam.model.entity;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@Data
@TableName("env_physical_instance")
public class EnvPhysicalInstanceEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private String engineType;
    private String instanceKey;
    private String displayName;
    private String caseSensitivityMode;
    private String createdBy;
    private LocalDateTime createdAt;
    private String updatedBy;
    private LocalDateTime updatedAt;
}
