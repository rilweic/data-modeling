package com.datamodeling.iam.mapper;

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

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public Long getEnvironmentId() { return environmentId; }
        public void setEnvironmentId(Long environmentId) { this.environmentId = environmentId; }
        public String getEnvCode() { return envCode; }
        public void setEnvCode(String envCode) { this.envCode = envCode; }
        public String getEngineType() { return engineType; }
        public void setEngineType(String engineType) { this.engineType = engineType; }
        public String getLogicalDbName() { return logicalDbName; }
        public void setLogicalDbName(String logicalDbName) { this.logicalDbName = logicalDbName; }
        public Long getDatasourceId() { return datasourceId; }
        public void setDatasourceId(Long datasourceId) { this.datasourceId = datasourceId; }
        public String getDatasourceName() { return datasourceName; }
        public void setDatasourceName(String datasourceName) { this.datasourceName = datasourceName; }
        public String getPhysicalSchema() { return physicalSchema; }
        public void setPhysicalSchema(String physicalSchema) { this.physicalSchema = physicalSchema; }
        public Integer getMappingVersion() { return mappingVersion; }
        public void setMappingVersion(Integer mappingVersion) { this.mappingVersion = mappingVersion; }
    }
}
