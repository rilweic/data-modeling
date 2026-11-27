package com.datamodeling.iam.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.iam.model.entity.EnvDatasourceEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface EnvDatasourceMapper extends BaseMapper<EnvDatasourceEntity> {

    List<DatasourceJoinRow> listDatasourceViews(@Param("tenantId") long tenantId, @Param("workspaceId") long workspaceId);

    DatasourceSecretRow selectDatasourceSecret(@Param("tenantId") long tenantId,
                                               @Param("workspaceId") long workspaceId,
                                               @Param("datasourceId") long datasourceId);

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

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public Long getWorkspaceId() { return workspaceId; }
        public void setWorkspaceId(Long workspaceId) { this.workspaceId = workspaceId; }
        public Long getPhysicalInstanceId() { return physicalInstanceId; }
        public void setPhysicalInstanceId(Long physicalInstanceId) { this.physicalInstanceId = physicalInstanceId; }
        public String getEngineType() { return engineType; }
        public void setEngineType(String engineType) { this.engineType = engineType; }
        public String getInstanceKey() { return instanceKey; }
        public void setInstanceKey(String instanceKey) { this.instanceKey = instanceKey; }
        public String getCaseSensitivityMode() { return caseSensitivityMode; }
        public void setCaseSensitivityMode(String caseSensitivityMode) { this.caseSensitivityMode = caseSensitivityMode; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public String getHost() { return host; }
        public void setHost(String host) { this.host = host; }
        public Integer getPort() { return port; }
        public void setPort(Integer port) { this.port = port; }
        public String getUsername() { return username; }
        public void setUsername(String username) { this.username = username; }
    }

    class DatasourceSecretRow {
        private Long id;
        private Long physicalInstanceId;
        private String engineType;
        private String caseSensitivityMode;
        private String host;
        private Integer port;
        private String username;
        private String encryptedSecret;

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public Long getPhysicalInstanceId() { return physicalInstanceId; }
        public void setPhysicalInstanceId(Long physicalInstanceId) { this.physicalInstanceId = physicalInstanceId; }
        public String getEngineType() { return engineType; }
        public void setEngineType(String engineType) { this.engineType = engineType; }
        public String getCaseSensitivityMode() { return caseSensitivityMode; }
        public void setCaseSensitivityMode(String caseSensitivityMode) { this.caseSensitivityMode = caseSensitivityMode; }
        public String getHost() { return host; }
        public void setHost(String host) { this.host = host; }
        public Integer getPort() { return port; }
        public void setPort(Integer port) { this.port = port; }
        public String getUsername() { return username; }
        public void setUsername(String username) { this.username = username; }
        public String getEncryptedSecret() { return encryptedSecret; }
        public void setEncryptedSecret(String encryptedSecret) { this.encryptedSecret = encryptedSecret; }
    }
}
