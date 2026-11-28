package com.datamodeling.publish.mapper;

import lombok.Data;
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

    @Data
    class QuarantinedLockDetailRow {
        private Long id;
        private Long physicalInstanceId;
        private String canonicalTargetKey;
        private Long publishPlanId;
        private Long workspaceId;
        private Long datasourceId;
    }
}
