package com.datamodeling.standards;

import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.standards.api.StandardsController.SaveCodeSetDraftReq;
import com.datamodeling.standards.domain.StandardModels.*;
import com.datamodeling.standards.service.CodeSetService;
import com.datamodeling.standards.service.DataElementService;
import com.datamodeling.standards.service.WordRootAndClassificationService;
import com.datamodeling.standards.service.WordRootCategoryService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.List;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doThrow;

/**
 * Regression tests for Standards API compatibility, batch publish validation/atomicity/sanitization,
 * default category seeding, and COMMON-deletion fallback.
 */
@SpringBootTest
@Transactional
class StandardsReviewRegressionTest {

    @Autowired
    private WordRootAndClassificationService rootAndClassService;

    @Autowired
    private WordRootCategoryService wordRootCategoryService;

    @Autowired
    private CodeSetService codeSetService;

    @Autowired
    private DataElementService dataElementService;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoSpyBean
    private AuditAndOutboxWriter auditWriter;

    @Test
    void saveCodeSetDraftDistinguishesOmittedCategoryFromExplicitNull() throws Exception {
        RequestContext ctx = new RequestContext(996L, "compat-tester");
        CodeSetCategory cat = rootAndClassService.createCodeSetCategory(ctx, null, "CAT_KEEP", "保留目录", 10);
        CodeSetDraftView created = codeSetService.createCodeSet(ctx, cat.id(), "CS_COMPAT", "旧客户端码表",
                List.of(new CodeSetItemInput("A", "甲", 1)), "初始");

        // 1. Legacy JSON omits categoryId completely -> must preserve existing category
        String legacyJson = """
                {
                  "name": "仅改名不传目录",
                  "items": [{"itemCode": "A", "itemLabel": "甲", "sortOrder": 1}],
                  "changeSummary": "旧客户端保存",
                  "lockVersion": 1
                }
                """;
        SaveCodeSetDraftReq legacyReq = objectMapper.readValue(legacyJson, SaveCodeSetDraftReq.class);
        assertThat(legacyReq.isCategoryIdSpecified()).isFalse();
        CodeSetDraftView afterLegacy = codeSetService.saveDraft(ctx, created.codeSetId(),
                legacyReq.getCategoryId(), legacyReq.isCategoryIdSpecified(),
                legacyReq.getName(), legacyReq.getItems(), legacyReq.getChangeSummary(), legacyReq.getLockVersion());
        assertThat(afterLegacy.categoryId()).isEqualTo(cat.id());

        // 2. Explicit "categoryId": null -> must clear directory
        String clearJson = """
                {
                  "categoryId": null,
                  "name": "显式清空目录",
                  "items": [{"itemCode": "A", "itemLabel": "甲", "sortOrder": 1}],
                  "changeSummary": "移出目录",
                  "lockVersion": 2
                }
                """;
        SaveCodeSetDraftReq clearReq = objectMapper.readValue(clearJson, SaveCodeSetDraftReq.class);
        assertThat(clearReq.isCategoryIdSpecified()).isTrue();
        assertThat(clearReq.getCategoryId()).isNull();
        CodeSetDraftView afterClear = codeSetService.saveDraft(ctx, created.codeSetId(),
                clearReq.getCategoryId(), clearReq.isCategoryIdSpecified(),
                clearReq.getName(), clearReq.getItems(), clearReq.getChangeSummary(), clearReq.getLockVersion());
        assertThat(afterClear.categoryId()).isNull();
    }

    @Test
    void batchPublishRejectsNullNonPositiveAndOversizedIdsBeforePublishingAnyItem() {
        RequestContext ctx = new RequestContext(995L, "valid-tester");
        CodeSetDraftView cs = codeSetService.createCodeSet(ctx, "CS_PRECHECK", "预校验码表",
                List.of(new CodeSetItemInput("1", "一", 1)), "初始");

        // Valid ID followed by null -> must reject up front without committing cs
        assertThatThrownBy(() -> codeSetService.batchPublish(ctx, Arrays.asList(cs.codeSetId(), null)))
                .isInstanceOf(DomainException.class);
        assertThat(codeSetService.listVersions(995L, cs.codeSetId())).isEmpty();

        // Non-positive ID -> rejected up front
        assertThatThrownBy(() -> dataElementService.batchPublish(ctx, List.of(0L)))
                .isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> rootAndClassService.batchPublishWordRoots(ctx, List.of(-5L)))
                .isInstanceOf(DomainException.class);

        // Exceeding 200 cap -> rejected up front
        List<Long> tooMany = LongStream.rangeClosed(1, 201).boxed().toList();
        assertThatThrownBy(() -> codeSetService.batchPublish(ctx, tooMany))
                .isInstanceOf(DomainException.class);
    }

    @Test
    void wordRootBatchPublishRollsBackFailedItemAndSanitizesDatabaseError() {
        RequestContext ctx = new RequestContext(994L, "tx-tester");
        WordRoot okRoot = rootAndClassService.createWordRoot(ctx, "成功词", "okw", "ok_word", "COMMON", "DRAFT");
        WordRoot failRoot = rootAndClassService.createWordRoot(ctx, "失败词", "flw", "fail_word", "COMMON", "DRAFT");

        // Simulate low-level DB error during audit write ONLY for failRoot
        doThrow(new DataAccessResourceFailureException("SQL Error: INSERT INTO gov_audit_log failed on mapper com.datamodeling.AuditMapper"))
                .when(auditWriter)
                .recordAudit(eq(994L), isNull(), eq("tx-tester"), eq("UPDATE_WORD_ROOT_STATUS"),
                        eq("WORD_ROOT"), eq(String.valueOf(failRoot.id())), any(), any(), any());

        BatchStandardPublishResult res = rootAndClassService.batchPublishWordRoots(
                ctx, List.of(okRoot.id(), failRoot.id()));
        assertThat(res.succeededCount()).isEqualTo(1);
        assertThat(res.failedCount()).isEqualTo(1);

        BatchStandardActionItem failedItem = res.items().stream()
                .filter(i -> i.id() == failRoot.id())
                .findFirst().orElseThrow();
        assertThat(failedItem.outcome()).isEqualTo("FAILED");
        // Must NOT leak SQL, table name, or Mapper path to frontend
        assertThat(failedItem.message()).doesNotContain("SQL").doesNotContain("gov_audit_log").doesNotContain("Mapper");

        // DB state must match receipt: okRoot is PUBLISHED, failRoot rolled back to DRAFT!
        List<WordRoot> persisted = rootAndClassService.listWordRoots(994L, null, null);
        assertThat(persisted).anyMatch(r -> r.id() == okRoot.id() && "PUBLISHED".equals(r.status()));
        assertThat(persisted).anyMatch(r -> r.id() == failRoot.id() && "DRAFT".equals(r.status()));
    }

    @Test
    void newTenantCategoriesSeedOnExplicitInitAndDeletionMovesWordRoots() {
        RequestContext ctx = new RequestContext(993L, "tenant-init-tester");

        // 1. 列表是纯读取：新租户不会因为 GET 产生写入
        assertThat(wordRootCategoryService.list(993L)).isEmpty();

        // 2. 显式初始化后才落库，并返回真实 DB ID
        List<WordRootCategory> defaults = wordRootCategoryService.initializeDefaults(ctx);
        assertThat(defaults).hasSize(5);
        assertThat(defaults).allMatch(c -> c.id() > 0L);

        // 3. Reserved code ALL is rejected
        assertThatThrownBy(() -> wordRootCategoryService.create(ctx, "ALL", "冲突分类", 99))
                .isInstanceOf(DomainException.class);

        // 4. 删除仍被引用的分类：不给迁移目标必须失败，给了目标则词根整体迁移
        WordRoot rootInCommon = rootAndClassService.createWordRoot(ctx, "批次", "bat", "batch", "PUBLISHED");
        long commonId = defaults.stream().filter(c -> "COMMON".equals(c.code())).findFirst().orElseThrow().id();
        assertThatThrownBy(() -> wordRootCategoryService.delete(ctx, commonId, null))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("迁移目标");
        wordRootCategoryService.delete(ctx, commonId, "ENTITY");
        assertThat(rootAndClassService.listWordRoots(993L, null, null))
                .anyMatch(r -> r.id() == rootInCommon.id() && "ENTITY".equals(r.category()));

        // 5. 删除未使用分类 -> legacy 5-arg createWordRoot (used by Excel import) falls back cleanly
        long businessDomainId = wordRootCategoryService.list(993L).stream()
                .filter(c -> "BIZ_DOMAIN".equals(c.code())).findFirst().orElseThrow().id();
        wordRootCategoryService.delete(ctx, businessDomainId, null);

        WordRoot importedStyle = rootAndClassService.createWordRoot(ctx, "状态", "sts", "status", "PUBLISHED");
        assertThat(importedStyle.category()).isEqualTo("ENTITY");
    }

    @Test
    void verifiesWordRootFullLifecycleEditDeprecateRestoreDeleteAndTranslationStatusAwareness() {
        RequestContext ctx = new RequestContext(992L, "lifecycle-tester");

        // 1. Create DRAFT word root -> can edit enAbbr, cnName, enFull; does NOT participate in translation yet
        WordRoot draft = rootAndClassService.createWordRoot(ctx, "里程", "ml_tmp", "milestone_tmp", "ENTITY", "DRAFT");
        assertThat(rootAndClassService.translatePhrase(992L, "里程").enName()).isEmpty();

        WordRoot editedDraft = rootAndClassService.updateWordRoot(ctx, draft.id(), "里程碑", "mlst", "milestone", "ENTITY", null);
        assertThat(editedDraft.enAbbr()).isEqualTo("mlst");
        assertThat(editedDraft.cnName()).isEqualTo("里程碑");

        // Draft cannot be deprecated directly (should be deleted instead)
        assertThatThrownBy(() -> rootAndClassService.updateWordRootStatus(ctx, draft.id(), "DEPRECATED"))
                .isInstanceOf(DomainException.class);

        // 2. Publish -> now participates in translation; enAbbr becomes immutable; cannot delete or revert to DRAFT
        WordRoot published = rootAndClassService.updateWordRootStatus(ctx, draft.id(), "PUBLISHED");
        assertThat(published.status()).isEqualTo("PUBLISHED");
        assertThat(rootAndClassService.translatePhrase(992L, "里程碑").enName()).isEqualTo("mlst");

        WordRoot editedPub = rootAndClassService.updateWordRoot(ctx, draft.id(), "项目里程碑", "mlst", "project_milestone", "BIZ_DOMAIN", null);
        assertThat(editedPub.cnName()).isEqualTo("项目里程碑");
        assertThat(editedPub.category()).isEqualTo("BIZ_DOMAIN");

        assertThatThrownBy(() -> rootAndClassService.updateWordRoot(ctx, draft.id(), "项目里程碑", "changed_abbr", "project_milestone", "BIZ_DOMAIN", null))
                .isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> rootAndClassService.deleteWordRoot(ctx, draft.id()))
                .isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> rootAndClassService.updateWordRootStatus(ctx, draft.id(), "DRAFT"))
                .isInstanceOf(DomainException.class);

        // 3. Deprecate -> immediately excluded from translation; editing/category change/deletion forbidden
        WordRoot deprecated = rootAndClassService.updateWordRootStatus(ctx, draft.id(), "DEPRECATED");
        assertThat(deprecated.status()).isEqualTo("DEPRECATED");
        assertThat(rootAndClassService.translatePhrase(992L, "项目里程碑").enName()).isEmpty();
        assertThat(rootAndClassService.listWordRoots(992L, null, null, "DEPRECATED")).hasSize(1);
        assertThat(rootAndClassService.listWordRoots(992L, null, null, "PUBLISHED")).isEmpty();

        assertThatThrownBy(() -> rootAndClassService.updateWordRoot(ctx, draft.id(), "改名", null, "rename", null, null))
                .isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> rootAndClassService.updateWordRootCategoryAssignment(ctx, draft.id(), "COMMON"))
                .isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> rootAndClassService.deleteWordRoot(ctx, draft.id()))
                .isInstanceOf(DomainException.class);

        // 4. Restore from DEPRECATED -> PUBLISHED -> participates in translation again
        WordRoot restored = rootAndClassService.updateWordRootStatus(ctx, draft.id(), "PUBLISHED");
        assertThat(restored.status()).isEqualTo("PUBLISHED");
        assertThat(rootAndClassService.translatePhrase(992L, "项目里程碑").enName()).isEqualTo("mlst");

        // 5. Create another DRAFT word root -> physical deletion succeeds
        WordRoot disposable = rootAndClassService.createWordRoot(ctx, "临时草稿", "tmp_wr", "temp_word", "COMMON", "DRAFT");
        rootAndClassService.deleteWordRoot(ctx, disposable.id());
        assertThat(rootAndClassService.findWordRootByAbbr(992L, "tmp_wr")).isEmpty();
    }

    @Test
    void enforcesTenantWideChineseAndEnglishUniquenessForWordRootsAndDataElements() {
        RequestContext ctx = new RequestContext(991L, "uniq-tester");

        // 1. Word Root: cnName, enAbbr, enFull all unique within tenant (case-insensitive)
        WordRoot wr = rootAndClassService.createWordRoot(ctx, "合同", "ctr", "contract", "ENTITY", "PUBLISHED");
        assertThatThrownBy(() -> rootAndClassService.createWordRoot(ctx, "合同", "ctr2", "contract2", "ENTITY", "PUBLISHED"))
                .isInstanceOf(DomainException.class).hasMessageContaining("中文词根");
        assertThatThrownBy(() -> rootAndClassService.createWordRoot(ctx, "合约", "CTR", "agreement", "ENTITY", "PUBLISHED"))
                .isInstanceOf(DomainException.class).hasMessageContaining("英文简称");
        assertThatThrownBy(() -> rootAndClassService.createWordRoot(ctx, "协议", "agr", "Contract", "ENTITY", "PUBLISHED"))
                .isInstanceOf(DomainException.class).hasMessageContaining("英文全称");
        // Updating itself keeping its own names succeeds
        WordRoot updatedWr = rootAndClassService.updateWordRoot(ctx, wr.id(), "合同", "ctr", "contract", "COMMON", null);
        assertThat(updatedWr.category()).isEqualTo("COMMON");

        // 2. Data Element: code, cnName, enName all unique across the entire tenant (both published header and draft)
        DataElementDraftView de1 = dataElementService.createDataElement(ctx, "DE_CTR_NO",
                new DataElementService.DataElementDraftCommand(null, "合同编号", "contract_no", "STRING", 64, null, false, null,
                        null, null, null, "初始"));
        dataElementService.publish(ctx, de1.dataElementId());

        // Rename de1 draft to a new name (NOT published yet):
        // now BOTH published ("合同编号"/"contract_no") AND draft ("主合同编号"/"master_contract_no") are reserved!
        dataElementService.saveDraft(ctx, de1.dataElementId(),
                new DataElementService.DataElementDraftCommand(null, "主合同编号", "master_contract_no", "STRING", 64, null, false, null,
                        null, null, null, "草稿更名"),
                de1.lockVersion());

        // Duplicate against published header
        assertThatThrownBy(() -> dataElementService.createDataElement(ctx, "DE_CTR_NO_2",
                new DataElementService.DataElementDraftCommand(null, "合同编号", "other_no", "STRING", 64, null, false, null,
                        null, null, null, "冲突")))
                .isInstanceOf(DomainException.class).hasMessageContaining("中文名");
        assertThatThrownBy(() -> dataElementService.createDataElement(ctx, "DE_CTR_NO_2",
                new DataElementService.DataElementDraftCommand(null, "其他编号", "CONTRACT_NO", "STRING", 64, null, false, null,
                        null, null, null, "冲突")))
                .isInstanceOf(DomainException.class).hasMessageContaining("标准英文名");

        // Duplicate against uncommitted draft
        assertThatThrownBy(() -> dataElementService.createDataElement(ctx, "DE_CTR_NO_3",
                new DataElementService.DataElementDraftCommand(null, "主合同编号", "other_no_3", "STRING", 64, null, false, null,
                        null, null, null, "草稿冲突")))
                .isInstanceOf(DomainException.class).hasMessageContaining("草稿");
        assertThatThrownBy(() -> dataElementService.createDataElement(ctx, "DE_CTR_NO_3",
                new DataElementService.DataElementDraftCommand(null, "其他编号3", "MASTER_CONTRACT_NO", "STRING", 64, null, false, null,
                        null, null, null, "草稿冲突")))
                .isInstanceOf(DomainException.class).hasMessageContaining("草稿");
    }

    @Test
    void paginatesWordRootsWithAccurateCategoryAndStatusCounts() {
        RequestContext ctx = new RequestContext(990L, "page-tester");
        rootAndClassService.createWordRoot(ctx, "分页甲", "pg_a", "page_a", "COMMON", "PUBLISHED");
        rootAndClassService.createWordRoot(ctx, "分页乙", "pg_b", "page_b", "COMMON", "PUBLISHED");
        rootAndClassService.createWordRoot(ctx, "分页丙", "pg_c", "page_c", "ENTITY", "PUBLISHED");
        rootAndClassService.createWordRoot(ctx, "分页丁", "pg_d", "page_d", "ENTITY", "DRAFT");
        rootAndClassService.createWordRoot(ctx, "分页戊", "pg_e", "page_e", "TIME_METRIC", "PUBLISHED");

        // Page 1 (size 2) of all word roots -> total 5, 2 items
        WordRootPageResult p1 = rootAndClassService.pageWordRoots(990L, null, null, null, 1, 2);
        assertThat(p1.total()).isEqualTo(5);
        assertThat(p1.items()).hasSize(2);
        assertThat(p1.filteredTotal()).isEqualTo(5);
        assertThat(p1.totalCategoryCounts()).containsEntry("COMMON", 2L).containsEntry("ENTITY", 2L).containsEntry("TIME_METRIC", 1L);

        // Page 3 (size 2) -> 1 remaining item
        WordRootPageResult p3 = rootAndClassService.pageWordRoots(990L, null, null, null, 3, 2);
        assertThat(p3.total()).isEqualTo(5);
        assertThat(p3.items()).hasSize(1);

        // Filter by status=PUBLISHED & category=ENTITY:
        // total=1 (only pg_c), filteredTotal=4 (all PUBLISHED), totalCategoryCounts still shows ENTITY=2 (incl. DRAFT)
        WordRootPageResult filtered = rootAndClassService.pageWordRoots(990L, null, "ENTITY", "PUBLISHED", 1, 10);
        assertThat(filtered.total()).isEqualTo(1);
        assertThat(filtered.items()).extracting(WordRoot::enAbbr).containsExactly("pg_c");
        assertThat(filtered.filteredTotal()).isEqualTo(4);
        assertThat(filtered.filteredCategoryCounts()).containsEntry("ENTITY", 1L).containsEntry("COMMON", 2L);
        assertThat(filtered.totalCategoryCounts()).containsEntry("ENTITY", 2L);
    }
}
