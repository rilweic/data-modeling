package com.datamodeling.standards;

import com.datamodeling.common.RequestContext;
import com.datamodeling.standards.domain.StandardModels.*;
import com.datamodeling.standards.service.CodeSetService;
import com.datamodeling.standards.service.DataElementService;
import com.datamodeling.standards.service.DataElementService.DataElementDraftCommand;
import com.datamodeling.standards.service.WordRootAndClassificationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end MySQL 8.0 + Flyway integration test.
 * Rolls back automatically after verifying schema migration, CRUD, and immutable version snapshot restoration.
 */
@SpringBootTest
@Transactional
class StandardsMysqlIntegrationTest {

    @Autowired
    private WordRootAndClassificationService rootAndClassService;

    @Autowired
    private CodeSetService codeSetService;

    @Autowired
    private DataElementService dataElementService;

    @Test
    void verifiesFlywaySchemaAndImmutableDataElementHistoryAfterRename() {
        RequestContext ctx = new RequestContext(999L, "smoke-tester");

        // 1. Word Roots & Translation
        rootAndClassService.createWordRoot(ctx, "订单", "ord", "order", "PUBLISHED");
        rootAndClassService.createWordRoot(ctx, "金额", "amt", "amount", "PUBLISHED");
        TranslationResult translated = rootAndClassService.translatePhrase(999L, "订单金额");
        assertThat(translated.enName()).isEqualTo("ord_amt");
        assertThat(translated.unmatchedSegments()).isEmpty();

        // 2. Classification
        Classification l3 = rootAndClassService.createClassification(ctx, null, "FIN_L3", "财务敏感数据", 3);

        // 3. Code Set Draft -> Publish v1
        CodeSetDraftView csDraft = codeSetService.createCodeSet(ctx, "ORD_STATUS", "订单状态",
                List.of(new CodeSetItemInput("1", "待支付", 1), new CodeSetItemInput("2", "已支付", 2)), "初始码表");
        CodeSetVersionSnapshot csV1 = codeSetService.publish(ctx, csDraft.codeSetId());
        assertThat(csV1.versionNo()).isEqualTo(1);
        assertThat(csV1.items()).hasSize(2);

        // 4. Data Element Draft -> Publish v1 -> Rename -> Publish v2 -> Verify v1 Snapshot Preserves Original Name
        DataElementDraftView deDraft = dataElementService.createDataElement(ctx, "DE_ORD_AMT",
                new DataElementDraftCommand(null, "订单金额", "ord_amt", "DECIMAL", 18, 2, false, "0.00",
                        csDraft.codeSetId(), csV1.versionNo(), l3.id(), "v1 初始发布"));
        DataElementVersionSnapshot deV1 = dataElementService.publish(ctx, deDraft.dataElementId());
        assertThat(deV1.versionNo()).isEqualTo(1);
        assertThat(deV1.cnName()).isEqualTo("订单金额");

        // Rename in draft and publish v2
        DataElementDraftView updatedDraft = dataElementService.saveDraft(ctx, deDraft.dataElementId(),
                new DataElementDraftCommand(null, "交易金额", "trd_amt", "DECIMAL", 20, 2, false, "0.00",
                        csDraft.codeSetId(), csV1.versionNo(), l3.id(), "v2 更名并拓宽精度"),
                deDraft.lockVersion());
        assertThat(updatedDraft.lockVersion()).isEqualTo(2);

        DataElementVersionSnapshot deV2 = dataElementService.publish(ctx, deDraft.dataElementId());
        assertThat(deV2.versionNo()).isEqualTo(2);
        assertThat(deV2.cnName()).isEqualTo("交易金额");

        // Verify v1 immutable snapshot still restores original name & precision
        DataElementVersionSnapshot restoredV1 = dataElementService.getVersion(999L, deDraft.dataElementId(), 1);
        assertThat(restoredV1.cnName()).isEqualTo("订单金额");
        assertThat(restoredV1.enName()).isEqualTo("ord_amt");
        assertThat(restoredV1.lengthVal()).isEqualTo(18);
    }
}
