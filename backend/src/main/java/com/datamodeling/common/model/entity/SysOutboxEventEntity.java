package com.datamodeling.common.model.entity;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@Data
@TableName("sys_outbox_event")
public class SysOutboxEventEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private String aggregateType;
    private String aggregateId;
    private String eventType;
    private String payloadJson;
    private String status;
    private Integer retryCount;
    private LocalDateTime createdAt;
}
