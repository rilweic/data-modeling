package com.datamodeling.publish.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.publish.model.entity.PubTargetLockEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface PubTargetLockMapper extends BaseMapper<PubTargetLockEntity> {

    int renewOwnedLock(@Param("planId") long planId, @Param("owner") String owner);

    List<PubTargetLockEntity> lockExpiredTargets();

    int insertActiveLock(@Param("tenantId") long tenantId,
                         @Param("physicalInstanceId") long physicalInstanceId,
                         @Param("targetKey") String targetKey,
                         @Param("planId") long planId,
                         @Param("owner") String owner);

    List<PubTargetLockEntity> listWorkspaceTargetLocks(@Param("tenantId") long tenantId,
                                                       @Param("workspaceId") long workspaceId);

    QuarantinedLockDetailRow selectQuarantinedLockDetail(@Param("tenantId") long tenantId,
                                                         @Param("workspaceId") long workspaceId,
                                                         @Param("lockId") long lockId);

    class QuarantinedLockDetailRow {
        private Long id;
        private Long physicalInstanceId;
        private String canonicalTargetKey;
        private Long publishPlanId;
        private Long workspaceId;
        private Long datasourceId;

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public Long getPhysicalInstanceId() { return physicalInstanceId; }
        public void setPhysicalInstanceId(Long physicalInstanceId) { this.physicalInstanceId = physicalInstanceId; }
        public String getCanonicalTargetKey() { return canonicalTargetKey; }
        public void setCanonicalTargetKey(String canonicalTargetKey) { this.canonicalTargetKey = canonicalTargetKey; }
        public Long getPublishPlanId() { return publishPlanId; }
        public void setPublishPlanId(Long publishPlanId) { this.publishPlanId = publishPlanId; }
        public Long getWorkspaceId() { return workspaceId; }
        public void setWorkspaceId(Long workspaceId) { this.workspaceId = workspaceId; }
        public Long getDatasourceId() { return datasourceId; }
        public void setDatasourceId(Long datasourceId) { this.datasourceId = datasourceId; }
    }
}
