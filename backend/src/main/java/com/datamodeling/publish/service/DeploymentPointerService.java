package com.datamodeling.publish.service;

import com.datamodeling.publish.domain.PublishStateMachine.EnvDeploymentState;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Single authoritative service for reading and atomically advancing pub_env_deployment pointers.
 * Prevents concurrent manual/auto publishes from overwriting newer deployment revisions.
 */
@Service
public class DeploymentPointerService {

    private final JdbcTemplate jdbcTemplate;

    public DeploymentPointerService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public EnvDeploymentState load(long tenantId, long modelTableId, long environmentId) {
        List<EnvDeploymentState> list = jdbcTemplate.query("""
                SELECT environment_id, deployed_version_no, deployed_schema_hash, env_mapping_version, deployment_revision
                FROM pub_env_deployment
                WHERE tenant_id = ? AND model_table_id = ? AND environment_id = ?
                """, (rs, r) -> new EnvDeploymentState(
                rs.getLong("environment_id"),
                rs.getInt("deployed_version_no"),
                rs.getString("deployed_schema_hash"),
                rs.getInt("env_mapping_version"),
                rs.getInt("deployment_revision")
        ), tenantId, modelTableId, environmentId);
        return list.isEmpty() ? null : list.get(0);
    }

    /**
     * Atomically advances the deployment pointer using optimistic concurrency control.
     *
     * @return true if pointer was updated; false if a concurrent deployment already advanced revision or mapping changed.
     */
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
        if (expectedBaseRevision == 0) {
            try {
                jdbcTemplate.update("""
                        INSERT INTO pub_env_deployment
                          (tenant_id, model_table_id, environment_id, deployed_version_no, deployed_schema_hash,
                           env_mapping_version, deployment_revision, last_publish_plan_id)
                        VALUES (?, ?, ?, ?, ?, ?, 1, ?)
                        """, tenantId, modelTableId, environmentId, newModelVersionNo, newSchemaHash, expectedMappingVersion, publishPlanId);
                return true;
            } catch (DuplicateKeyException e) {
                return false;
            }
        }

        int updated = jdbcTemplate.update("""
                UPDATE pub_env_deployment
                SET deployed_version_no = ?, deployed_schema_hash = ?, env_mapping_version = ?,
                    deployment_revision = deployment_revision + 1, last_publish_plan_id = ?, deployed_at = CURRENT_TIMESTAMP(3)
                WHERE tenant_id = ? AND model_table_id = ? AND environment_id = ?
                  AND deployment_revision = ?
                """, newModelVersionNo, newSchemaHash, expectedMappingVersion, publishPlanId,
                tenantId, modelTableId, environmentId, expectedBaseRevision);
        return updated == 1;
    }
}
