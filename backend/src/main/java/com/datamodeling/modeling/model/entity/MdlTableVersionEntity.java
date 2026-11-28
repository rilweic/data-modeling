package com.datamodeling.modeling.model.entity;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@Data
@TableName("mdl_table_version")
public class MdlTableVersionEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long modelTableId;
    private Integer versionNo;
    private String changeType;
    private Long subjectAreaId;
    private Long layerId;
    private String engineType;
    private String logicalDbName;
    private String tableName;
    private String cnName;
    private String tableType;
    private String bizDescription;
    private String dbComment;
    private String enginePropsJson;
    private String canonicalSchemaHash;
    private String publishedBy;
    private LocalDateTime publishedAt;
}
