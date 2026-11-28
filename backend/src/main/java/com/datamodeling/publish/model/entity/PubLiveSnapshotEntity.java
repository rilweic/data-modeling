package com.datamodeling.publish.model.entity;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@Data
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
}
