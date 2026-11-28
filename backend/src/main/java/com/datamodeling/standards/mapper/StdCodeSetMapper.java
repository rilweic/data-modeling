package com.datamodeling.standards.mapper;

import lombok.Data;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.standards.model.entity.StdCodeSetEntity;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface StdCodeSetMapper extends BaseMapper<StdCodeSetEntity> {

    List<CodeSetSummaryRow> listCodeSetSummaries(@Param("tenantId") long tenantId);

    StdCodeSetEntity selectHeaderForUpdate(@Param("tenantId") long tenantId, @Param("codeSetId") long codeSetId);

    long countByCategoryIdForShare(@Param("tenantId") long tenantId, @Param("categoryId") long categoryId);

    List<CodeSetReferenceRow> listReferencingDataElements(@Param("tenantId") long tenantId, @Param("codeSetId") long codeSetId);

    int deprecateCodeSet(@Param("tenantId") long tenantId, @Param("codeSetId") long codeSetId, @Param("updatedBy") String updatedBy);

    @Data
    class CodeSetReferenceRow {
        private Long dataElementId;
        private String code;
        private String cnName;
        private String enName;
        private Integer latestVersion;
        private String status;
        private Integer referencedInDraft;
        private Integer draftCodeSetVersion;
        private Integer referencedInPublished;
        private Integer publishedCodeSetVersion;
    }

    @Data
    class CodeSetSummaryRow {
        private Long id;
        private Long tenantId;
        private Long categoryId;
        private String code;
        private String name;
        private Integer latestVersion;
        private String status;
        private LocalDateTime deprecatedAt;
        private Integer draftLockVersion;
    }
}
