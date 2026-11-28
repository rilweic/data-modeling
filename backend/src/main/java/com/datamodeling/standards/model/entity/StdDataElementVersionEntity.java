package com.datamodeling.standards.model.entity;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@Data
@TableName("std_data_element_version")
public class StdDataElementVersionEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long dataElementId;
    private Integer versionNo;
    private String code;
    private String cnName;
    private String enName;
    private Long subjectAreaId;
    private String logicalType;
    private Integer lengthVal;
    private Integer scaleVal;
    private Boolean nullableDefault;
    private String defaultValue;
    private Long codeSetId;
    private Integer codeSetVersion;
    private Long classificationId;
    private String changeSummary;
    private String publishedBy;
    private LocalDateTime publishedAt;
}
