package com.datamodeling.publish.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("pub_live_snapshot")
public class PubLiveSnapshotEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long physicalInstanceId;
    private Long datasourceId;
    private String canonicalTargetKey;
    private String introspectState;
    private String schemaHash;
    private String canonicalSchemaJson;
    private String errorMsg;
    private LocalDateTime capturedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getPhysicalInstanceId() { return physicalInstanceId; }
    public void setPhysicalInstanceId(Long physicalInstanceId) { this.physicalInstanceId = physicalInstanceId; }
    public Long getDatasourceId() { return datasourceId; }
    public void setDatasourceId(Long datasourceId) { this.datasourceId = datasourceId; }
    public String getCanonicalTargetKey() { return canonicalTargetKey; }
    public void setCanonicalTargetKey(String canonicalTargetKey) { this.canonicalTargetKey = canonicalTargetKey; }
    public String getIntrospectState() { return introspectState; }
    public void setIntrospectState(String introspectState) { this.introspectState = introspectState; }
    public String getSchemaHash() { return schemaHash; }
    public void setSchemaHash(String schemaHash) { this.schemaHash = schemaHash; }
    public String getCanonicalSchemaJson() { return canonicalSchemaJson; }
    public void setCanonicalSchemaJson(String canonicalSchemaJson) { this.canonicalSchemaJson = canonicalSchemaJson; }
    public String getErrorMsg() { return errorMsg; }
    public void setErrorMsg(String errorMsg) { this.errorMsg = errorMsg; }
    public LocalDateTime getCapturedAt() { return capturedAt; }
    public void setCapturedAt(LocalDateTime capturedAt) { this.capturedAt = capturedAt; }
}
