package com.datamodeling.modeling.model.entity;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@Data
@TableName("mdl_table_target_lock")
public class MdlTableTargetLockEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long physicalInstanceId;
    private String canonicalTargetKey;
    private Long modelTableId;
    private Long environmentId;
    private String createdBy;
    private LocalDateTime createdAt;
}
