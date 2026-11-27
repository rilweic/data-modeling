package com.datamodeling.publish.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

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

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getPublishPlanId() { return publishPlanId; }
    public void setPublishPlanId(Long publishPlanId) { this.publishPlanId = publishPlanId; }
    public Integer getSeqNo() { return seqNo; }
    public void setSeqNo(Integer seqNo) { this.seqNo = seqNo; }
    public String getDdlSql() { return ddlSql; }
    public void setDdlSql(String ddlSql) { this.ddlSql = ddlSql; }
    public String getDataRisk() { return dataRisk; }
    public void setDataRisk(String dataRisk) { this.dataRisk = dataRisk; }
    public String getRuntimeImpact() { return runtimeImpact; }
    public void setRuntimeImpact(String runtimeImpact) { this.runtimeImpact = runtimeImpact; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getErrorMsg() { return errorMsg; }
    public void setErrorMsg(String errorMsg) { this.errorMsg = errorMsg; }
    public LocalDateTime getExecutedAt() { return executedAt; }
    public void setExecutedAt(LocalDateTime executedAt) { this.executedAt = executedAt; }
    public Long getDurationMs() { return durationMs; }
    public void setDurationMs(Long durationMs) { this.durationMs = durationMs; }
}
