package com.datamodeling.iam.model.entity;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@Data
@TableName("env_db_mapping")
public class EnvDbMappingEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long workspaceId;
    private Long environmentId;
    private String engineType;
    private String logicalDbName;
    private Long datasourceId;
    private String physicalCatalog;
    private String physicalSchema;
    private Integer mappingVersion;
    private String createdBy;
    private LocalDateTime createdAt;
    private String updatedBy;
    private LocalDateTime updatedAt;
}
