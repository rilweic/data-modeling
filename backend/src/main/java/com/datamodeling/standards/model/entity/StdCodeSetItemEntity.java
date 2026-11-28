package com.datamodeling.standards.model.entity;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@Data
@TableName("std_code_set_item")
public class StdCodeSetItemEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long codeSetVersionId;
    private String itemCode;
    private String itemLabel;
    private Integer sortOrder;
}
