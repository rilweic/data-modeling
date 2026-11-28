package com.datamodeling.iam.mapper;

import lombok.Data;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.iam.model.entity.EnvDbMappingEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface EnvDbMappingMapper extends BaseMapper<EnvDbMappingEntity> {

    List<DbMappingJoinRow> listDbMappingViews(@Param("tenantId") long tenantId, @Param("workspaceId") long workspaceId);

    int updateAndIncrementVersion(@Param("tenantId") long tenantId,
                                  @Param("id") long id,
                                  @Param("datasourceId") long datasourceId,
                                  @Param("physicalSchema") String physicalSchema,
                                  @Param("updatedBy") String updatedBy);

    Integer selectMappingVersionForUpdate(@Param("tenantId") long tenantId,
                                          @Param("environmentId") long environmentId,
                                          @Param("engineType") String engineType,
                                          @Param("logicalDbName") String logicalDbName);

    @Data
    class DbMappingJoinRow {
        private Long id;
        private Long environmentId;
        private String envCode;
        private String engineType;
        private String logicalDbName;
        private Long datasourceId;
        private String datasourceName;
        private String physicalSchema;
        private Integer mappingVersion;
    }
}
