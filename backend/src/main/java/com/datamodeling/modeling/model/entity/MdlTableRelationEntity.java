package com.datamodeling.modeling.model.entity;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@Data
@TableName("mdl_table_relation")
public class MdlTableRelationEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long workspaceId;
    private Long sourceTableId;
    private String sourceColName;
    private Long targetTableId;
    private String targetColName;
    private String relationType;
    private String createdBy;
    private LocalDateTime createdAt;
}
