package com.datamodeling.standards.model.entity;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@Data
@TableName("std_data_element")
public class StdDataElementEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long subjectAreaId;
    private String code;
    private String cnName;
    private String enName;
    private Integer latestVersion;
    private Long currentClassificationId;
    private String status;
    private LocalDateTime deprecatedAt;
    private String createdBy;
    private LocalDateTime createdAt;
    private String updatedBy;
    private LocalDateTime updatedAt;
}
