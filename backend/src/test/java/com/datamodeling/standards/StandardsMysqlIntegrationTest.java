package com.datamodeling.standards;

import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.standards.domain.StandardModels.*;
import com.datamodeling.standards.service.CodeSetService;
import com.datamodeling.standards.service.DataElementService;
import com.datamodeling.standards.service.DataElementService.DataElementDraftCommand;
import com.datamodeling.standards.service.WordRootAndClassificationService;
import com.datamodeling.standards.service.WordRootCategoryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
    private WordRootCategoryService wordRootCategoryService;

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

    @Test
    void verifiesCategoriesBatchPublishAndCodeSetReferences() {
        RequestContext ctx = new RequestContext(998L, "batch-tester");

        // 1. Word Root category + batch publish
        WordRoot rDraft = rootAndClassService.createWordRoot(ctx, "冲刺", "spr", "sprint", "BIZ_DOMAIN", "DRAFT");
        WordRoot rPub = rootAndClassService.createWordRoot(ctx, "工时", "hrs", "hours", "TIME_METRIC", "PUBLISHED");
        WordRoot rDep = rootAndClassService.createWordRoot(ctx, "旧码", "old", "legacy", "COMMON", "DEPRECATED");

        assertThat(rootAndClassService.listWordRoots(998L, null, "BIZ_DOMAIN"))
                .extracting(WordRoot::enAbbr).containsExactly("spr");

        BatchStandardPublishResult wrBatch = rootAndClassService.batchPublishWordRoots(
                ctx, List.of(rDraft.id(), rPub.id(), rDep.id()));
        assertThat(wrBatch.totalRequested()).isEqualTo(3);
        assertThat(wrBatch.succeededCount()).isEqualTo(1);
        assertThat(wrBatch.skippedCount()).isEqualTo(1);
        assertThat(wrBatch.failedCount()).isEqualTo(1);

        // 2. Code Set Category tree CRUD
        CodeSetCategory rootCat = rootAndClassService.createCodeSetCategory(ctx, null, "BIZ_ROOT", "业务域目录", 10);
        CodeSetCategory childCat = rootAndClassService.createCodeSetCategory(ctx, rootCat.id(), "BIZ_PM", "项目管理码表", 20);
        assertThat(rootAndClassService.listCodeSetCategories(998L)).hasSize(2);

        // 3. Code Set with category + batch publish per-item savepoint isolation
        CodeSetDraftView cs1 = codeSetService.createCodeSet(ctx, childCat.id(), "PM_STAT", "项目状态",
                List.of(new CodeSetItemInput("INIT", "立项中", 1), new CodeSetItemInput("DONE", "已结项", 2)), "初始");
        CodeSetDraftView cs2 = codeSetService.createCodeSet(ctx, childCat.id(), "PM_OLD", "废弃码表",
                List.of(new CodeSetItemInput("X", "旧值", 1)), "将废弃");
        codeSetService.deprecate(ctx, cs2.codeSetId(), "不再使用");

        BatchStandardPublishResult csBatch = codeSetService.batchPublish(ctx, List.of(cs1.codeSetId(), cs2.codeSetId()));
        assertThat(csBatch.succeededCount()).withFailMessage("csBatch=%s", csBatch).isEqualTo(1);
        assertThat(csBatch.failedCount()).withFailMessage("csBatch=%s", csBatch).isEqualTo(1);
        assertThat(codeSetService.listCodeSets(998L))
                .filteredOn(cs -> childCat.id() == (cs.categoryId() == null ? -1L : cs.categoryId()))
                .hasSize(2);
        assertThat(codeSetService.listVersions(998L, cs1.codeSetId())).hasSize(1);

        // 4. Data Element batch publish + Code Set references
        DataElementDraftView de1 = dataElementService.createDataElement(ctx, "DE_PM_STAT",
                new DataElementDraftCommand(null, "项目状态", "proj_stat", "STRING", 32, null, false, "INIT",
                        cs1.codeSetId(), 1, null, "绑定项目状态码表"));
        DataElementDraftView de2 = dataElementService.createDataElement(ctx, "DE_PM_HRS",
                new DataElementDraftCommand(null, "预估工时", "est_hrs", "DECIMAL", 10, 2, true, "0",
                        null, null, null, "工时标准"));

        BatchStandardPublishResult deBatch = dataElementService.batchPublish(ctx, List.of(de1.dataElementId(), de2.dataElementId(), 999999L));
        assertThat(deBatch.succeededCount()).withFailMessage("deBatch=%s", deBatch).isEqualTo(2);
        assertThat(deBatch.failedCount()).withFailMessage("deBatch=%s", deBatch).isEqualTo(1);
        assertThat(dataElementService.listVersions(998L, de1.dataElementId())).hasSize(1);
        assertThat(dataElementService.listVersions(998L, de2.dataElementId())).hasSize(1);

        List<CodeSetReferenceView> refs = codeSetService.listReferencingDataElements(998L, cs1.codeSetId());
        assertThat(refs).hasSize(1);
        assertThat(refs.get(0).code()).isEqualTo("DE_PM_STAT");
        assertThat(refs.get(0).referencedInDraft()).isTrue();
        assertThat(refs.get(0).draftCodeSetVersion()).isEqualTo(1);
        assertThat(refs.get(0).referencedInPublished()).isTrue();
        assertThat(refs.get(0).publishedCodeSetVersion()).isEqualTo(1);

        // Rebind DE draft from cs1 to a new cs3 without publishing:
        // cs1 MUST still report active published reference, and cs3 MUST report draft-only reference!
        CodeSetDraftView cs3 = codeSetService.createCodeSet(ctx, childCat.id(), "PM_STAT_NEW", "新版项目状态",
                List.of(new CodeSetItemInput("OPEN", "进行中", 1)), "新码表");
        codeSetService.publish(ctx, cs3.codeSetId());
        dataElementService.saveDraft(ctx, de1.dataElementId(),
                new DataElementDraftCommand(null, "项目状态", "proj_stat", "STRING", 32, null, false, "OPEN",
                        cs3.codeSetId(), 1, null, "草稿改绑新码表"),
                de1.lockVersion());

        List<CodeSetReferenceView> cs1RefsAfterRebind = codeSetService.listReferencingDataElements(998L, cs1.codeSetId());
        assertThat(cs1RefsAfterRebind).hasSize(1);
        assertThat(cs1RefsAfterRebind.get(0).referencedInPublished()).isTrue();
        assertThat(cs1RefsAfterRebind.get(0).publishedCodeSetVersion()).isEqualTo(1);
        assertThat(cs1RefsAfterRebind.get(0).referencedInDraft()).isFalse();
        assertThat(cs1RefsAfterRebind.get(0).draftCodeSetVersion()).isNull();

        List<CodeSetReferenceView> cs3RefsAfterRebind = codeSetService.listReferencingDataElements(998L, cs3.codeSetId());
        assertThat(cs3RefsAfterRebind).hasSize(1);
        assertThat(cs3RefsAfterRebind.get(0).referencedInPublished()).isFalse();
        assertThat(cs3RefsAfterRebind.get(0).publishedCodeSetVersion()).isNull();
        assertThat(cs3RefsAfterRebind.get(0).referencedInDraft()).isTrue();
        assertThat(cs3RefsAfterRebind.get(0).draftCodeSetVersion()).isEqualTo(1);

        // 5. Category cycle & non-empty delete guards (executed last as DomainException marks outer @Transactional rollback-only)
        assertThatThrownBy(() -> rootAndClassService.updateCodeSetCategory(ctx, rootCat.id(), childCat.id(), "环路测试", 10))
                .isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> rootAndClassService.deleteCodeSetCategory(ctx, rootCat.id()))
                .isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> rootAndClassService.deleteCodeSetCategory(ctx, childCat.id()))
                .isInstanceOf(DomainException.class);
    }

    @Test
    void verifiesConfigurableWordRootCategories() {
        RequestContext ctx = new RequestContext(997L, "cat-tester");

        wordRootCategoryService.initializeDefaults(ctx);
        WordRootCategory fin = wordRootCategoryService.create(ctx, "FINANCE", "财务专用", 60);
        assertThat(fin.code()).isEqualTo("FINANCE");
        assertThat(wordRootCategoryService.list(997L))
                .extracting(WordRootCategory::code)
                .contains("COMMON", "FINANCE");

        WordRootCategory renamed = wordRootCategoryService.update(ctx, fin.id(), "财税核算", 55);
        assertThat(renamed.name()).isEqualTo("财税核算");
        assertThat(renamed.sortOrder()).isEqualTo(55);

        WordRoot wr = rootAndClassService.createWordRoot(ctx, "发票", "inv", "invoice", "FINANCE", "PUBLISHED");
        assertThat(wr.category()).isEqualTo("FINANCE");

        WordRoot moved = rootAndClassService.updateWordRootCategoryAssignment(ctx, wr.id(), "COMMON");
        assertThat(moved.category()).isEqualTo("COMMON");

        // Now FINANCE has 0 word roots, so deleting succeeds
        wordRootCategoryService.delete(ctx, fin.id(), null);
        assertThat(wordRootCategoryService.list(997L))
                .extracting(WordRootCategory::code)
                .doesNotContain("FINANCE");

        // Deleting a category still in use (COMMON) must fail
        long commonId = wordRootCategoryService.list(997L).stream()
                .filter(c -> "COMMON".equals(c.code()))
                .findFirst().orElseThrow().id();
        assertThatThrownBy(() -> wordRootCategoryService.delete(ctx, commonId, null))
                .isInstanceOf(DomainException.class);
    }
}
