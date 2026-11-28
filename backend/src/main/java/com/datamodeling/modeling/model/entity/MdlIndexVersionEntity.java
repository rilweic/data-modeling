package com.datamodeling.modeling.model.entity;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@Data
@TableName("mdl_index_version")
public class MdlIndexVersionEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long modelTableVersionId;
    private Integer idxOrder;
    private String indexName;
    private Boolean uniqueFlag;
    private String columnsJson;
    private String comment;
    private LocalDateTime createdAt;
}
