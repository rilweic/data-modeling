package com.datamodeling.publish.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.iam.service.ApprovalTargetBinder;
import com.datamodeling.publish.domain.PublishStateMachine.PublishStatus;
import com.datamodeling.publish.mapper.PubPublishPlanMapper;
import com.datamodeling.publish.model.entity.PubPublishPlanEntity;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Publish-module implementation of {@link ApprovalTargetBinder} that owns
 * binding and releasing approval gates on {@code pub_publish_plan}.
 */
@Component
public class PublishApprovalBinder implements ApprovalTargetBinder {

    private final PubPublishPlanMapper publishPlanMapper;

    public PublishApprovalBinder(PubPublishPlanMapper publishPlanMapper) {
        this.publishPlanMapper = publishPlanMapper;
    }

    @Override
    public boolean supports(String resourceType) {
        return "PUBLISH_PLAN".equalsIgnoreCase(resourceType) || "PUBLISH_BATCH".equalsIgnoreCase(resourceType);
    }

    @Override
    public void bindOnCreate(long tenantId, long workspaceId, String resourceType, String resourceId, long approvalId, String actorId) {
        if ("PUBLISH_PLAN".equalsIgnoreCase(resourceType)) {
            if (resourceId == null || !resourceId.trim().matches("^\\d+$")) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "无效的发布单号: " + resourceId);
            }
            long planId = Long.parseLong(resourceId.trim());
            int bound = publishPlanMapper.bindApprovalToPlan(tenantId, workspaceId, planId, approvalId, actorId);
            if (bound != 1) {
                throw new DomainException(HttpStatus.CONFLICT,
                        "未找到可绑定审批的发布单 #" + planId + "（可能不存在、已终态或已绑定其他审批）");
            }
        } else if ("PUBLISH_BATCH".equalsIgnoreCase(resourceType)) {
            if (resourceId == null || !resourceId.trim().matches("^\\d+$")) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "无效的物化批次号: " + resourceId);
            }
            long batchId = Long.parseLong(resourceId.trim());
            Long totalInBatch = publishPlanMapper.selectCount(Wrappers.<PubPublishPlanEntity>lambdaQuery()
                    .eq(PubPublishPlanEntity::getTenantId, tenantId)
                    .eq(PubPublishPlanEntity::getWorkspaceId, workspaceId)
                    .eq(PubPublishPlanEntity::getBatchId, batchId));
            if (totalInBatch == null || totalInBatch == 0L) {
                throw new DomainException(HttpStatus.NOT_FOUND, "物化批次 #" + batchId + " 不存在或不包含任何发布单");
            }
            int bound = publishPlanMapper.bindApprovalToBatch(tenantId, workspaceId, batchId, approvalId, actorId);
            if (bound != totalInBatch.intValue()) {
                throw new DomainException(HttpStatus.CONFLICT,
                        "物化批次 #" + batchId + " 中仅 " + bound + "/" + totalInBatch + " 张单据处于可审批状态，整批审批已回滚");
            }
        }
    }

    @Override
    public void onDecided(long tenantId, long workspaceId, long approvalId, boolean approved, String actorId) {
        String nextPlanStatus = approved ? PublishStatus.READY.name() : PublishStatus.REJECTED.name();
        publishPlanMapper.releasePlansByApproval(tenantId, workspaceId, approvalId, nextPlanStatus, actorId);
    }

    @Override
    public void onWithdrawn(long tenantId, long workspaceId, long approvalId, String actorId) {
        publishPlanMapper.releasePlansByApproval(tenantId, workspaceId, approvalId, PublishStatus.CANCELLED.name(), actorId);
    }
}
