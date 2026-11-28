package com.datamodeling.standards.model.entity;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@Data
@TableName("std_word_root")
public class StdWordRootEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private String cnName;
    private String enAbbr;
    private String enFull;
    private String category;
    private String status;
    private String createdBy;
    private LocalDateTime createdAt;
    private String updatedBy;
    private LocalDateTime updatedAt;
}
