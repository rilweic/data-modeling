package com.datamodeling.standards;

import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.standards.api.StandardsController.SaveCodeSetDraftReq;
import com.datamodeling.standards.domain.StandardModels.*;
import com.datamodeling.standards.service.CodeSetService;
import com.datamodeling.standards.service.DataElementService;
import com.datamodeling.standards.service.WordRootAndClassificationService;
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
    void newTenantDefaultCategoriesHaveRealIdsRejectsReservedAllAndSurvivesCommonDeletion() {
        RequestContext ctx = new RequestContext(993L, "tenant-init-tester");

        // 1. Fresh tenant gets real DB IDs (> 0) immediately on list
        List<WordRootCategory> defaults = rootAndClassService.listWordRootCategories(993L);
        assertThat(defaults).hasSize(5);
        assertThat(defaults).allMatch(c -> c.id() > 0L);

        // 2. Reserved code ALL is rejected
        assertThatThrownBy(() -> rootAndClassService.createWordRootCategory(ctx, "ALL", "冲突分类", 99))
                .isInstanceOf(DomainException.class);

        // 3. Delete unused COMMON category -> legacy 5-arg createWordRoot (used by Excel import) falls back cleanly
        long commonId = defaults.stream().filter(c -> "COMMON".equals(c.code())).findFirst().orElseThrow().id();
        rootAndClassService.deleteWordRootCategory(ctx, commonId);

        WordRoot importedStyle = rootAndClassService.createWordRoot(ctx, "批次", "bat", "batch", "PUBLISHED");
        assertThat(importedStyle.category()).isNotEqualTo("COMMON");
        assertThat(importedStyle.category()).isEqualTo("ENTITY");
    }
}
