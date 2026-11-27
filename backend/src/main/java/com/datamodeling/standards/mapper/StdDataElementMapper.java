package com.datamodeling.standards.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.standards.model.entity.StdDataElementEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface StdDataElementMapper extends BaseMapper<StdDataElementEntity> {

    List<DataElementSummaryRow> listDataElementSummaries(@Param("tenantId") long tenantId, @Param("likeKeyword") String likeKeyword);

    StdDataElementEntity selectHeaderForUpdate(@Param("tenantId") long tenantId, @Param("dataElementId") long dataElementId);

    int deprecateDataElement(@Param("tenantId") long tenantId, @Param("dataElementId") long dataElementId, @Param("updatedBy") String updatedBy);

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

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public Long getTenantId() { return tenantId; }
        public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
        public Long getSubjectAreaId() { return subjectAreaId; }
        public void setSubjectAreaId(Long subjectAreaId) { this.subjectAreaId = subjectAreaId; }
        public String getCode() { return code; }
        public void setCode(String code) { this.code = code; }
        public String getCnName() { return cnName; }
        public void setCnName(String cnName) { this.cnName = cnName; }
        public String getEnName() { return enName; }
        public void setEnName(String enName) { this.enName = enName; }
        public Integer getLatestVersion() { return latestVersion; }
        public void setLatestVersion(Integer latestVersion) { this.latestVersion = latestVersion; }
        public Long getCurrentClassificationId() { return currentClassificationId; }
        public void setCurrentClassificationId(Long currentClassificationId) { this.currentClassificationId = currentClassificationId; }
        public String getStatus() { return status; }
        public void setStatus(String status) { this.status = status; }
        public Integer getDraftLockVersion() { return draftLockVersion; }
        public void setDraftLockVersion(Integer draftLockVersion) { this.draftLockVersion = draftLockVersion; }
        public Integer getDraftModified() { return draftModified; }
        public void setDraftModified(Integer draftModified) { this.draftModified = draftModified; }
    }
}
