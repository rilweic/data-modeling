package com.datamodeling.standards.model.entity;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@Data
@TableName("std_code_set_version")
public class StdCodeSetVersionEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long codeSetId;
    private Integer versionNo;
    private String code;
    private String name;
    private String changeSummary;
    private String publishedBy;
    private LocalDateTime publishedAt;
}
