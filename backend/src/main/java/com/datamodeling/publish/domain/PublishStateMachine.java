package com.datamodeling.publish.domain;

import com.datamodeling.engine.spi.EngineDialect.IntrospectState;

import java.util.Objects;

/**
 * Pure domain state machine for PublishPlan manual verification & per-environment METADATA_ONLY advancement.
 */
public class PublishStateMachine {

    public enum PublishStatus {
        DRAFT,
        PENDING_APPROVAL,
        REJECTED,
        READY,
        CANCELLED,
        EXPORTED,
        VERIFIED_SUCCEEDED,
        VERIFIED_STALE,
        VERIFY_FAILED,
        PREFLIGHT_FAILED,
        EXECUTING,
        SUCCEEDED,
        PARTIAL_FAILED,
        EXECUTION_UNKNOWN
    }

    public record EnvDeploymentState(
            long environmentId,
            int deployedVersionNo,
            String deployedSchemaHash,
            int envMappingVersion,
            int deploymentRevision
    ) {}

    public record PublishPlanSnapshot(
            long planId,
            int modelVersionNo,
            String targetSchemaHash,
            int frozenEnvMappingVersion,
            int baseDeploymentRevision,
            PublishStatus status
    ) {}

    public record VerificationOutcome(
            PublishStatus newStatus,
            boolean deploymentPointerAdvanced,
            EnvDeploymentState updatedDeployment,
            String reason
    ) {}

    public record MetadataSyncEligibility(
            boolean eligible,
            String reason
    ) {}

    /**
     * Verifies a manual-exported publish plan against a fresh live introspection result,
     * enforcing optimistic concurrency against env_mapping_version and deployment_revision.
     */
    public VerificationOutcome verifyManualExecution(
            PublishPlanSnapshot plan,
            IntrospectState liveState,
            String liveSchemaHash,
            int currentEnvMappingVersion,
            EnvDeploymentState currentDeploymentOrNull
    ) {
        if (plan.status() != PublishStatus.EXPORTED && plan.status() != PublishStatus.VERIFY_FAILED) {
            throw new IllegalStateException("Only EXPORTED or VERIFY_FAILED plans can be verified, got: " + plan.status());
        }

        if (liveState != IntrospectState.EXISTS) {
            return new VerificationOutcome(
                    PublishStatus.VERIFY_FAILED,
                    false,
                    currentDeploymentOrNull,
                    "Live introspection state is " + liveState + " (expected EXISTS)"
            );
        }

        if (!Objects.equals(plan.targetSchemaHash(), liveSchemaHash)) {
            return new VerificationOutcome(
                    PublishStatus.VERIFY_FAILED,
                    false,
                    currentDeploymentOrNull,
                    "Live schema hash does not match target model snapshot hash"
            );
        }

        // Schema matches! Now check stale environment mapping or concurrent newer deployment
        int currentRevision = currentDeploymentOrNull == null ? 0 : currentDeploymentOrNull.deploymentRevision();
        if (currentEnvMappingVersion != plan.frozenEnvMappingVersion()) {
            return new VerificationOutcome(
                    PublishStatus.VERIFIED_STALE,
                    false,
                    currentDeploymentOrNull,
                    "Environment DB mapping changed since plan export (" + plan.frozenEnvMappingVersion() + " -> " + currentEnvMappingVersion + ")"
            );
        }
        if (currentRevision != plan.baseDeploymentRevision()) {
            return new VerificationOutcome(
                    PublishStatus.VERIFIED_STALE,
                    false,
                    currentDeploymentOrNull,
                    "Concurrent deployment occurred since plan export (revision " + plan.baseDeploymentRevision() + " -> " + currentRevision + ")"
            );
        }

        EnvDeploymentState nextDeployment = new EnvDeploymentState(
                currentDeploymentOrNull == null ? 0L : currentDeploymentOrNull.environmentId(),
                plan.modelVersionNo(),
                plan.targetSchemaHash(),
                currentEnvMappingVersion,
                currentRevision + 1
        );
        return new VerificationOutcome(
                PublishStatus.VERIFIED_SUCCEEDED,
                true,
                nextDeployment,
                "Verified live schema matches target snapshot and advanced deployment pointer"
        );
    }

    /**
     * Checks whether a single environment's deployment pointer is eligible to advance
     * for a METADATA_ONLY model version without executing DDL.
     */
    public MetadataSyncEligibility checkMetadataOnlyAdvance(
            EnvDeploymentState currentDeploymentOrNull,
            int currentEnvMappingVersion,
            String newVersionSchemaHash
    ) {
        int assumedTargetVer = currentDeploymentOrNull == null ? 1 : currentDeploymentOrNull.deployedVersionNo() + 1;
        return checkMetadataOnlyAdvance(currentDeploymentOrNull, currentEnvMappingVersion, newVersionSchemaHash, assumedTargetVer);
    }

    public MetadataSyncEligibility checkMetadataOnlyAdvance(
            EnvDeploymentState currentDeploymentOrNull,
            int currentEnvMappingVersion,
            String newVersionSchemaHash,
            int targetModelVersionNo
    ) {
        if (currentDeploymentOrNull == null) {
            return new MetadataSyncEligibility(false, "Environment has never been deployed; cannot create deployment from METADATA_ONLY change");
        }
        if (targetModelVersionNo < currentDeploymentOrNull.deployedVersionNo()) {
            return new MetadataSyncEligibility(false,
                    "Target model version v" + targetModelVersionNo + " is older than deployed version v"
                            + currentDeploymentOrNull.deployedVersionNo() + "; metadata advance does not allow rollback");
        }
        if (currentDeploymentOrNull.envMappingVersion() != currentEnvMappingVersion) {
            return new MetadataSyncEligibility(false, "Environment DB mapping changed since last deployment; requires full verification");
        }
        if (!Objects.equals(currentDeploymentOrNull.deployedSchemaHash(), newVersionSchemaHash)) {
            return new MetadataSyncEligibility(false, "Deployed physical schema hash differs from new model version; requires DDL publish");
        }
        if (targetModelVersionNo == currentDeploymentOrNull.deployedVersionNo()) {
            return new MetadataSyncEligibility(true, "Environment is already deployed at version v" + targetModelVersionNo + " (idempotent)");
        }
        return new MetadataSyncEligibility(true, "Schema hash and mapping match; eligible for audited metadata pointer advance");
    }
}
