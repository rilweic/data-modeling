package com.datamodeling.standards.mapper;

import lombok.Data;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.standards.model.entity.StdDataElementDraftEntity;
import org.apache.ibatis.annotations.Param;

public interface StdDataElementDraftMapper extends BaseMapper<StdDataElementDraftEntity> {

    DataElementDraftJoinRow selectDraftWithCode(@Param("tenantId") long tenantId, @Param("dataElementId") long dataElementId);

    int updateDraftOptimistic(@Param("tenantId") long tenantId,
                              @Param("dataElementId") long dataElementId,
                              @Param("subjectAreaId") Long subjectAreaId,
                              @Param("cnName") String cnName,
                              @Param("enName") String enName,
                              @Param("logicalType") String logicalType,
                              @Param("lengthVal") Integer lengthVal,
                              @Param("scaleVal") Integer scaleVal,
                              @Param("nullableDefault") boolean nullableDefault,
                              @Param("defaultValue") String defaultValue,
                              @Param("codeSetId") Long codeSetId,
                              @Param("codeSetVersion") Integer codeSetVersion,
                              @Param("classificationId") Long classificationId,
                              @Param("changeSummary") String changeSummary,
                              @Param("updatedBy") String updatedBy,
                              @Param("expectedLockVersion") int expectedLockVersion);

    @Data
    class DataElementDraftJoinRow {
        private Long id;
        private String code;
        private Long subjectAreaId;
        private String cnName;
        private String enName;
        private String logicalType;
        private Integer lengthVal;
        private Integer scaleVal;
        private Boolean nullableDefault;
        private String defaultValue;
        private Long codeSetId;
        private Integer codeSetVersion;
        private Long classificationId;
        private String changeSummary;
        private Integer lockVersion;
    }
}
