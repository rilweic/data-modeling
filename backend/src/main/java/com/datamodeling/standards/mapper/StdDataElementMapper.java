package com.datamodeling.standards.mapper;

import lombok.Data;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.standards.model.entity.StdDataElementEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface StdDataElementMapper extends BaseMapper<StdDataElementEntity> {

    List<DataElementSummaryRow> listDataElementSummaries(@Param("tenantId") long tenantId, @Param("likeKeyword") String likeKeyword);

    StdDataElementEntity selectHeaderForUpdate(@Param("tenantId") long tenantId, @Param("dataElementId") long dataElementId);

    int deprecateDataElement(@Param("tenantId") long tenantId, @Param("dataElementId") long dataElementId, @Param("updatedBy") String updatedBy);

    @Data
    class DataElementSummaryRow {
        private Long id;
        private Long tenantId;
        private Long subjectAreaId;
        private String code;
        private String cnName;
        private String enName;
        private Integer latestVersion;
        private Long currentClassificationId;
        private String status;
        private Integer draftLockVersion;
        private Integer draftModified;
        private String logicalType;
        private Integer lengthVal;
        private Integer scaleVal;
        private Boolean nullableDefault;
    }
}
