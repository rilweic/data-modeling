package com.datamodeling.modeling.model.entity;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@Data
@TableName("mdl_table_draft")
public class MdlTableDraftEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long modelTableId;
    private Integer baseVersionNo;
    private Long subjectAreaId;
    private Long layerId;
    private String tableName;
    private String cnName;
    private String tableType;
    private String bizDescription;
    private String dbComment;
    private String enginePropsJson;
    private String draftSource;
    private Integer lockVersion;
    private String createdBy;
    private LocalDateTime createdAt;
    private String updatedBy;
    private LocalDateTime updatedAt;
}
