package com.datamodeling.publish.model.entity;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@Data
@TableName("pub_publish_statement")
public class PubPublishStatementEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long publishPlanId;
    private Integer seqNo;
    private String ddlSql;
    private String dataRisk;
    private String runtimeImpact;
    private String status;
    private String errorMsg;
    private LocalDateTime executedAt;
    private Long durationMs;
}
