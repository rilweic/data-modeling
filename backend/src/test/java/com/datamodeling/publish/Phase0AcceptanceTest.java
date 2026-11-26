package com.datamodeling.publish;

import com.datamodeling.engine.spi.EngineDialect.IntrospectState;
import com.datamodeling.publish.domain.PublishStateMachine;
import com.datamodeling.publish.domain.PublishStateMachine.*;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 0 acceptance tests verifying cross-env METADATA_ONLY isolation,
 * out-of-order manual verification stale detection, and INTROSPECTION_UNKNOWN blocking.
 */
class Phase0AcceptanceTest {

    private final PublishStateMachine sm = new PublishStateMachine();

    @Test
    void metadataOnlyChangeOnlyAdvancesMatchingDeployedEnvironments() {
        String hashV1 = "hash-v1";
        String hashV2 = "hash-v2"; // V3 is METADATA_ONLY based on V2, so V3 hash == hashV2

        EnvDeploymentState dev = new EnvDeploymentState(1L, 2, hashV2, 1, 2);
        EnvDeploymentState prod = new EnvDeploymentState(2L, 1, hashV1, 1, 1);
        EnvDeploymentState testNeverDeployed = null;

        assertThat(sm.checkMetadataOnlyAdvance(dev, 1, hashV2).eligible()).isTrue();
        assertThat(sm.checkMetadataOnlyAdvance(prod, 1, hashV2).eligible()).isFalse();
        assertThat(sm.checkMetadataOnlyAdvance(testNeverDeployed, 1, hashV2).eligible()).isFalse();
        // Also blocked if Dev's env_db_mapping changed
        assertThat(sm.checkMetadataOnlyAdvance(dev, 2, hashV2).eligible()).isFalse();
    }

    @Test
    void outOfOrderManualVerificationMarksOlderPlanStaleWithoutOverwritingPointer() {
        // Both P1 (V1) and P2 (V2) exported when deployment_revision was 0
        PublishPlanSnapshot p1 = new PublishPlanSnapshot(101L, 1, "hash-v1", 1, 0, PublishStatus.EXPORTED);
        PublishPlanSnapshot p2 = new PublishPlanSnapshot(102L, 2, "hash-v2", 1, 0, PublishStatus.EXPORTED);

        // P2 is executed and verified first -> succeeds and bumps deployment_revision to 1
        VerificationOutcome p2Result = sm.verifyManualExecution(p2, IntrospectState.EXISTS, "hash-v2", 1, null);
        assertThat(p2Result.newStatus()).isEqualTo(PublishStatus.VERIFIED_SUCCEEDED);
        assertThat(p2Result.deploymentPointerAdvanced()).isTrue();
        assertThat(p2Result.updatedDeployment().deployedVersionNo()).isEqualTo(2);
        assertThat(p2Result.updatedDeployment().deploymentRevision()).isEqualTo(1);

        // Now P1 is verified later against hash-v1 -> must become VERIFIED_STALE and NOT overwrite V2
        VerificationOutcome p1Result = sm.verifyManualExecution(
                p1, IntrospectState.EXISTS, "hash-v1", 1, p2Result.updatedDeployment());
        assertThat(p1Result.newStatus()).isEqualTo(PublishStatus.VERIFIED_STALE);
        assertThat(p1Result.deploymentPointerAdvanced()).isFalse();
        assertThat(p1Result.updatedDeployment().deployedVersionNo()).isEqualTo(2);
    }

    @Test
    void mappingChangeAfterExportProducesVerifiedStale() {
        PublishPlanSnapshot p3 = new PublishPlanSnapshot(103L, 3, "hash-v3", 1, 1, PublishStatus.EXPORTED);
        EnvDeploymentState current = new EnvDeploymentState(1L, 2, "hash-v2", 2, 1);

        VerificationOutcome outcome = sm.verifyManualExecution(p3, IntrospectState.EXISTS, "hash-v3", 2, current);
        assertThat(outcome.newStatus()).isEqualTo(PublishStatus.VERIFIED_STALE);
        assertThat(outcome.deploymentPointerAdvanced()).isFalse();
    }

    @Test
    void introspectionUnknownAndTargetNotExistsBlockVerificationAndAllowRetry() {
        PublishPlanSnapshot plan = new PublishPlanSnapshot(104L, 1, "hash-v1", 1, 0, PublishStatus.EXPORTED);

        VerificationOutcome unknownRes = sm.verifyManualExecution(plan, IntrospectState.INTROSPECTION_UNKNOWN, null, 1, null);
        assertThat(unknownRes.newStatus()).isEqualTo(PublishStatus.VERIFY_FAILED);
        assertThat(unknownRes.deploymentPointerAdvanced()).isFalse();

        // Retry from VERIFY_FAILED after fixing DB permission & executing DDL
        PublishPlanSnapshot retryPlan = new PublishPlanSnapshot(104L, 1, "hash-v1", 1, 0, PublishStatus.VERIFY_FAILED);
        VerificationOutcome retryRes = sm.verifyManualExecution(retryPlan, IntrospectState.EXISTS, "hash-v1", 1, null);
        assertThat(retryRes.newStatus()).isEqualTo(PublishStatus.VERIFIED_SUCCEEDED);
        assertThat(retryRes.deploymentPointerAdvanced()).isTrue();
    }
}
