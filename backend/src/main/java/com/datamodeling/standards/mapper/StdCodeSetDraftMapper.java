package com.datamodeling.standards.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.standards.model.entity.StdCodeSetDraftEntity;
import org.apache.ibatis.annotations.Param;

public interface StdCodeSetDraftMapper extends BaseMapper<StdCodeSetDraftEntity> {

    CodeSetDraftJoinRow selectDraftWithCode(@Param("tenantId") long tenantId, @Param("codeSetId") long codeSetId);

    int updateDraftOptimistic(@Param("tenantId") long tenantId,
                              @Param("codeSetId") long codeSetId,
                              @Param("name") String name,
                              @Param("changeSummary") String changeSummary,
                              @Param("itemsJson") String itemsJson,
                              @Param("updatedBy") String updatedBy,
                              @Param("expectedLockVersion") int expectedLockVersion);

    class CodeSetDraftJoinRow {
        private Long id;
        private String code;
        private String name;
        private String changeSummary;
        private String itemsJson;
        private Integer lockVersion;

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public String getCode() { return code; }
        public void setCode(String code) { this.code = code; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public String getChangeSummary() { return changeSummary; }
        public void setChangeSummary(String changeSummary) { this.changeSummary = changeSummary; }
        public String getItemsJson() { return itemsJson; }
        public void setItemsJson(String itemsJson) { this.itemsJson = itemsJson; }
        public Integer getLockVersion() { return lockVersion; }
        public void setLockVersion(Integer lockVersion) { this.lockVersion = lockVersion; }
    }
}
