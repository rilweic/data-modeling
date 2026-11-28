package com.datamodeling.standards.mapper;

import lombok.Data;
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

    @Data
    class CodeSetDraftJoinRow {
        private Long id;
        private Long categoryId;
        private String code;
        private String name;
        private String changeSummary;
        private String itemsJson;
        private Integer lockVersion;
    }
}
