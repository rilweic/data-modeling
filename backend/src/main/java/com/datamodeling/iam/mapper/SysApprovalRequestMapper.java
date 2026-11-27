package com.datamodeling.iam.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.iam.model.entity.SysApprovalRequestEntity;
import org.apache.ibatis.annotations.Param;

public interface SysApprovalRequestMapper extends BaseMapper<SysApprovalRequestEntity> {

    int decidePendingApproval(@Param("tenantId") long tenantId,
                              @Param("workspaceId") long workspaceId,
                              @Param("approvalId") long approvalId,
                              @Param("nextStatus") String nextStatus,
                              @Param("approverId") String approverId,
                              @Param("comment") String comment);

    SysApprovalRequestEntity selectLatestForStandardForUpdate(@Param("tenantId") long tenantId,
                                                              @Param("resourceType") String resourceType,
                                                              @Param("exactId") String exactId,
                                                              @Param("prefixLike") String prefixLike);

    int consumeApprovedRequest(@Param("tenantId") long tenantId,
                               @Param("approvalId") long approvalId);

    int withdrawPendingApproval(@Param("tenantId") long tenantId,
                                @Param("workspaceId") long workspaceId,
                                @Param("approvalId") long approvalId,
                                @Param("actorId") String actorId,
                                @Param("comment") String comment);
}
