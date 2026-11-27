package com.datamodeling.standards.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.standards.model.entity.StdCodeSetEntity;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface StdCodeSetMapper extends BaseMapper<StdCodeSetEntity> {

    List<CodeSetSummaryRow> listCodeSetSummaries(@Param("tenantId") long tenantId);

    StdCodeSetEntity selectHeaderForUpdate(@Param("tenantId") long tenantId, @Param("codeSetId") long codeSetId);

    int deprecateCodeSet(@Param("tenantId") long tenantId, @Param("codeSetId") long codeSetId, @Param("updatedBy") String updatedBy);

    class CodeSetSummaryRow {
        private Long id;
        private Long tenantId;
        private String code;
        private String name;
        private Integer latestVersion;
        private String status;
        private LocalDateTime deprecatedAt;
        private Integer draftLockVersion;

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public Long getTenantId() { return tenantId; }
        public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
        public String getCode() { return code; }
        public void setCode(String code) { this.code = code; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public Integer getLatestVersion() { return latestVersion; }
        public void setLatestVersion(Integer latestVersion) { this.latestVersion = latestVersion; }
        public String getStatus() { return status; }
        public void setStatus(String status) { this.status = status; }
        public LocalDateTime getDeprecatedAt() { return deprecatedAt; }
        public void setDeprecatedAt(LocalDateTime deprecatedAt) { this.deprecatedAt = deprecatedAt; }
        public Integer getDraftLockVersion() { return draftLockVersion; }
        public void setDraftLockVersion(Integer draftLockVersion) { this.draftLockVersion = draftLockVersion; }
    }
}
