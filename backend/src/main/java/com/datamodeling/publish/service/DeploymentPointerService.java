package com.datamodeling.publish.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.iam.service.EnvironmentService;
import com.datamodeling.modeling.service.ModelingService;
import com.datamodeling.modeling.service.ModelingService.ModelTableIdentity;
import com.datamodeling.publish.domain.PublishStateMachine.EnvDeploymentState;
import com.datamodeling.publish.mapper.PubEnvDeploymentMapper;
import com.datamodeling.publish.model.entity.PubEnvDeploymentEntity;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Single authoritative service for reading and atomically advancing pub_env_deployment pointers.
 * Coordinates mapping version verification via EnvironmentService row lock (FOR UPDATE) without
 * cross-module SQL joins, preventing concurrent manual/auto publishes from overwriting newer revisions.
 */
@Service
public class DeploymentPointerService {

    private final PubEnvDeploymentMapper deploymentMapper;
    private final ModelingService modelingService;
    private final EnvironmentService environmentService;

    public DeploymentPointerService(
            PubEnvDeploymentMapper deploymentMapper,
            ModelingService modelingService,
            EnvironmentService environmentService
    ) {
        this.deploymentMapper = deploymentMapper;
        this.modelingService = modelingService;
        this.environmentService = environmentService;
    }

    public PubEnvDeploymentEntity loadRaw(long tenantId, long modelTableId, long environmentId) {
        return deploymentMapper.selectOne(Wrappers.<PubEnvDeploymentEntity>lambdaQuery()
                .eq(PubEnvDeploymentEntity::getTenantId, tenantId)
                .eq(PubEnvDeploymentEntity::getModelTableId, modelTableId)
                .eq(PubEnvDeploymentEntity::getEnvironmentId, environmentId)
                .last("LIMIT 1"));
    }

    public EnvDeploymentState load(long tenantId, long modelTableId, long environmentId) {
        PubEnvDeploymentEntity e = loadRaw(tenantId, modelTableId, environmentId);
        if (e == null) {
            return null;
        }
        return new EnvDeploymentState(
                e.getEnvironmentId(),
                e.getDeployedVersionNo(),
                e.getDeployedSchemaHash(),
                e.getEnvMappingVersion(),
                e.getDeploymentRevision()
        );
    }

    /**
     * Atomically advances the deployment pointer using optimistic concurrency control + row lock on env_db_mapping.
     *
     * @return true if pointer was updated; false if a concurrent deployment already advanced revision or mapping changed.
     */
    @Transactional
    public boolean tryAdvancePointer(
            long tenantId,
            long modelTableId,
            long environmentId,
            int expectedBaseRevision,
            int expectedMappingVersion,
            int newModelVersionNo,
            String newSchemaHash,
            long publishPlanId
    ) {
        return tryAdvancePointer(tenantId, RoleGuard.DEFAULT_WORKSPACE_ID, modelTableId, environmentId,
                expectedBaseRevision, expectedMappingVersion, newModelVersionNo, newSchemaHash, publishPlanId);
    }

    @Transactional
    public boolean tryAdvancePointer(
            long tenantId,
            long workspaceId,
            long modelTableId,
            long environmentId,
            int expectedBaseRevision,
            int expectedMappingVersion,
            int newModelVersionNo,
            String newSchemaHash,
            long publishPlanId
    ) {
        ModelTableIdentity tbl = modelingService.findTableIdentity(tenantId, workspaceId, modelTableId);
        if (tbl == null) {
            return false;
        }
        // Acquire FOR UPDATE row lock on env_db_mapping (matching engineType + logicalDbName) to serialize against upsertDbMapping
        if (!environmentService.lockAndVerifyMappingVersion(
                tenantId, environmentId, tbl.engineType(), tbl.logicalDbName(), expectedMappingVersion)) {
            return false;
        }

        if (expectedBaseRevision == 0) {
            try {
                PubEnvDeploymentEntity entity = new PubEnvDeploymentEntity();
                entity.setTenantId(tenantId);
                entity.setModelTableId(modelTableId);
                entity.setEnvironmentId(environmentId);
                entity.setDeployedVersionNo(newModelVersionNo);
                entity.setDeployedSchemaHash(newSchemaHash);
                entity.setEnvMappingVersion(expectedMappingVersion);
                entity.setDeploymentRevision(1);
                entity.setLastPublishPlanId(publishPlanId);
                return deploymentMapper.insert(entity) == 1;
            } catch (DuplicateKeyException e) {
                return false;
            }
        }

        int updated = deploymentMapper.tryUpdatePointer(
                tenantId, modelTableId, environmentId, expectedBaseRevision,
                expectedMappingVersion, newModelVersionNo, newSchemaHash, publishPlanId);
        return updated == 1;
    }
}
