package com.datamodeling.standards.mapper;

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

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public String getCode() { return code; }
        public void setCode(String code) { this.code = code; }
        public Long getSubjectAreaId() { return subjectAreaId; }
        public void setSubjectAreaId(Long subjectAreaId) { this.subjectAreaId = subjectAreaId; }
        public String getCnName() { return cnName; }
        public void setCnName(String cnName) { this.cnName = cnName; }
        public String getEnName() { return enName; }
        public void setEnName(String enName) { this.enName = enName; }
        public String getLogicalType() { return logicalType; }
        public void setLogicalType(String logicalType) { this.logicalType = logicalType; }
        public Integer getLengthVal() { return lengthVal; }
        public void setLengthVal(Integer lengthVal) { this.lengthVal = lengthVal; }
        public Integer getScaleVal() { return scaleVal; }
        public void setScaleVal(Integer scaleVal) { this.scaleVal = scaleVal; }
        public Boolean getNullableDefault() { return nullableDefault; }
        public void setNullableDefault(Boolean nullableDefault) { this.nullableDefault = nullableDefault; }
        public String getDefaultValue() { return defaultValue; }
        public void setDefaultValue(String defaultValue) { this.defaultValue = defaultValue; }
        public Long getCodeSetId() { return codeSetId; }
        public void setCodeSetId(Long codeSetId) { this.codeSetId = codeSetId; }
        public Integer getCodeSetVersion() { return codeSetVersion; }
        public void setCodeSetVersion(Integer codeSetVersion) { this.codeSetVersion = codeSetVersion; }
        public Long getClassificationId() { return classificationId; }
        public void setClassificationId(Long classificationId) { this.classificationId = classificationId; }
        public String getChangeSummary() { return changeSummary; }
        public void setChangeSummary(String changeSummary) { this.changeSummary = changeSummary; }
        public Integer getLockVersion() { return lockVersion; }
        public void setLockVersion(Integer lockVersion) { this.lockVersion = lockVersion; }
    }
}
