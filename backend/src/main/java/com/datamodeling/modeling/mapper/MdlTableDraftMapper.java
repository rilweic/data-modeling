package com.datamodeling.modeling.mapper;

import lombok.Data;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.modeling.model.entity.MdlTableDraftEntity;
import org.apache.ibatis.annotations.Param;

public interface MdlTableDraftMapper extends BaseMapper<MdlTableDraftEntity> {

    ModelDraftJoinRow selectDraftWithTable(@Param("tenantId") long tenantId,
                                           @Param("workspaceId") long workspaceId,
                                           @Param("modelTableId") long modelTableId);

    int updateDraftOptimistic(@Param("tenantId") long tenantId,
                              @Param("modelTableId") long modelTableId,
                              @Param("subjectAreaId") Long subjectAreaId,
                              @Param("layerId") long layerId,
                              @Param("tableName") String tableName,
                              @Param("cnName") String cnName,
                              @Param("tableType") String tableType,
                              @Param("bizDescription") String bizDescription,
                              @Param("dbComment") String dbComment,
                              @Param("updatedBy") String updatedBy,
                              @Param("expectedLockVersion") int expectedLockVersion);

    int updateDraftOnReconcile(@Param("tenantId") long tenantId,
                               @Param("modelTableId") long modelTableId,
                               @Param("dbComment") String dbComment,
                               @Param("updatedBy") String updatedBy);

    @Data
    class ModelDraftJoinRow {
        private Long id;
        private String engineType;
        private String logicalDbName;
        private Integer baseVersionNo;
        private Long subjectAreaId;
        private Long layerId;
        private String tableName;
        private String cnName;
        private String tableType;
        private String bizDescription;
        private String dbComment;
        private Integer lockVersion;
    }
}
