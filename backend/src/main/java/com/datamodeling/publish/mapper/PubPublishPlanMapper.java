package com.datamodeling.publish.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.publish.model.entity.PubPublishPlanEntity;
import org.apache.ibatis.annotations.Param;

public interface PubPublishPlanMapper extends BaseMapper<PubPublishPlanEntity> {

    PubPublishPlanEntity findDeployedPlan(@Param("tenantId") long tenantId,
                                          @Param("workspaceId") long workspaceId,
                                          @Param("modelTableId") long modelTableId,
                                          @Param("environmentId") long environmentId,
                                          @Param("revision") int revision);

    PubPublishPlanEntity selectPlanForUpdate(@Param("tenantId") long tenantId,
                                             @Param("workspaceId") long workspaceId,
                                             @Param("planId") long planId);

    int bindApprovalToPlan(@Param("tenantId") long tenantId,
                           @Param("workspaceId") long workspaceId,
                           @Param("planId") long planId,
                           @Param("approvalId") long approvalId,
                           @Param("actorId") String actorId);

    int bindApprovalToBatch(@Param("tenantId") long tenantId,
                            @Param("workspaceId") long workspaceId,
                            @Param("batchId") long batchId,
                            @Param("approvalId") long approvalId,
                            @Param("actorId") String actorId);

    int releasePlansByApproval(@Param("tenantId") long tenantId,
                               @Param("workspaceId") long workspaceId,
                               @Param("approvalId") long approvalId,
                               @Param("nextStatus") String nextStatus,
                               @Param("actorId") String actorId);
}
