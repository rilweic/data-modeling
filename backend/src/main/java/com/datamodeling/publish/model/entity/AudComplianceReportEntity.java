package com.datamodeling.publish.model.entity;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName("aud_compliance_report")
public class AudComplianceReportEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long workspaceId;
    private Long modelTableId;
    private Long environmentId;
    private BigDecimal complianceScore;
    private Boolean namingOk;
    private Integer versionDriftCount;
    private String schemaDriftStatus;
    private String detailJson;
    private LocalDateTime auditedAt;
}
