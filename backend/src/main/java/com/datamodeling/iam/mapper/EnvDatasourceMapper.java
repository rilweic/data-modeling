package com.datamodeling.iam.mapper;

import lombok.Data;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.iam.model.entity.EnvDatasourceEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface EnvDatasourceMapper extends BaseMapper<EnvDatasourceEntity> {

    List<DatasourceJoinRow> listDatasourceViews(@Param("tenantId") long tenantId, @Param("workspaceId") long workspaceId);

    DatasourceSecretRow selectDatasourceSecret(@Param("tenantId") long tenantId,
                                               @Param("workspaceId") long workspaceId,
                                               @Param("datasourceId") long datasourceId);

    @Data
    class DatasourceJoinRow {
        private Long id;
        private Long workspaceId;
        private Long physicalInstanceId;
        private String engineType;
        private String instanceKey;
        private String caseSensitivityMode;
        private String name;
        private String host;
        private Integer port;
        private String username;
    }

    @Data
    class DatasourceSecretRow {
        private Long id;
        private Long physicalInstanceId;
        private String engineType;
        private String caseSensitivityMode;
        private String host;
        private Integer port;
        private String username;
        private String encryptedSecret;
    }
}
