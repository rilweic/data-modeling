package com.datamodeling.publish.model.entity;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@Data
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
}
