package com.datamodeling.publish.model.entity;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@Data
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
}
