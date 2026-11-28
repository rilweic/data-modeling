package com.datamodeling.modeling.model.entity;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@Data
@TableName("mdl_column_version")
public class MdlColumnVersionEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long modelTableVersionId;
    private Integer colOrder;
    private String colName;
    private String cnName;
    private String physicalType;
    private Integer lengthVal;
    private Integer scaleVal;
    private Boolean unsignedFlag;
    private Boolean nullable;
    private Boolean isPk;
    private Boolean autoIncrement;
    private String defaultKind;
    private String defaultValue;
    private Boolean onUpdateCurrentTs;
    private String bizDescription;
    private String dbComment;
    private Long dataElementId;
    private Integer dataElementVersion;
    private Long pinnedClassificationId;
    private Long localClassificationId;
    private String overrideFlagsJson;
    private String overrideReason;
}
