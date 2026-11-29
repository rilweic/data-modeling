package com.datamodeling.standards;

import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.standards.domain.StandardModels.CodeSetDraftView;
import com.datamodeling.standards.domain.StandardModels.DataElementDraftView;
import com.datamodeling.standards.domain.StandardModels.ExcelImportResult;
import com.datamodeling.standards.domain.StandardModels.WordRoot;
import com.datamodeling.standards.service.CodeSetService;
import com.datamodeling.standards.service.DataElementService;
import com.datamodeling.standards.service.StandardExcelImportService;
import com.datamodeling.standards.service.WordRootAndClassificationService;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Transactional
class StandardExcelImportServiceTest {

    @Autowired
    private StandardExcelImportService excelImportService;

    @Autowired
    private WordRootAndClassificationService wordRootService;

    @Autowired
    private DataElementService dataElementService;

    @Autowired
    private CodeSetService codeSetService;

    private final RequestContext adminCtx = new RequestContext(1L, "excel-tester", RoleGuard.TENANT_ADMIN);

    @Test
    void templatesGenerateValidXlsxWorkbooks() throws Exception {
        byte[] wrBytes = excelImportService.generateWordRootTemplate();
        try (var wb = WorkbookFactory.create(new ByteArrayInputStream(wrBytes))) {
            assertThat(wb.getNumberOfSheets()).isEqualTo(2);
            assertThat(wb.getSheetAt(0).getRow(0).getCell(0).getStringCellValue()).contains("中文词根");
        }

        byte[] deBytes = excelImportService.generateDataElementTemplate(1L);
        try (var wb = WorkbookFactory.create(new ByteArrayInputStream(deBytes))) {
            assertThat(wb.getNumberOfSheets()).isEqualTo(2);
            assertThat(wb.getSheetAt(0).getRow(0).getCell(0).getStringCellValue()).contains("标准编码");
            assertThat(wb.getSheetAt(1).getSheetName()).contains("参考编码");
        }
    }

    @Test
    void importWordRootsSupportsCreateSkipOverwriteAndRowValidation() throws Exception {
        byte[] workbook = buildWorkbook(List.of(
                List.of("中文词根*", "英文简称*", "英文全称*", "状态"),
                List.of("测试优惠券", "cpn_test", "test_coupon_xls", "已发布"),
                List.of("测试渠道", "chn_test", "test_channel_xls", "DRAFT"),
                List.of("重复简称", "cpn_test", "dup_coupon", "PUBLISHED"),
                List.of("非法简称", "123bad", "invalid", "PUBLISHED"),
                List.of("", "missing_cn", "missing", "PUBLISHED")
        ));

        ExcelImportResult r1 = excelImportService.importWordRoots(adminCtx, new ByteArrayInputStream(workbook), "SKIP");
        assertThat(r1.totalRows()).isEqualTo(5);
        assertThat(r1.createdCount()).isEqualTo(2);
        assertThat(r1.updatedCount()).isEqualTo(0);
        assertThat(r1.skippedCount()).isEqualTo(0);
        assertThat(r1.failedCount()).isEqualTo(3);

        WordRoot cpn = wordRootService.findWordRootByAbbr(1L, "cpn_test").orElseThrow();
        assertThat(cpn.cnName()).isEqualTo("测试优惠券");
        assertThat(cpn.status()).isEqualTo("PUBLISHED");

        // Re-import with SKIP -> skips existing
        byte[] workbook2 = buildWorkbook(List.of(
                List.of("中文词根", "英文简称", "英文全称", "状态"),
                List.of("测试优惠券新版", "cpn_test", "test_coupon_xls_v2", "PUBLISHED")
        ));
        ExcelImportResult rSkip = excelImportService.importWordRoots(adminCtx, new ByteArrayInputStream(workbook2), "SKIP");
        assertThat(rSkip.skippedCount()).isEqualTo(1);
        assertThat(wordRootService.findWordRootByAbbr(1L, "cpn_test").orElseThrow().cnName()).isEqualTo("测试优惠券");

        // Re-import with OVERWRITE -> updates existing
        ExcelImportResult rOver = excelImportService.importWordRoots(adminCtx, new ByteArrayInputStream(workbook2), "OVERWRITE");
        assertThat(rOver.updatedCount()).isEqualTo(1);
        assertThat(wordRootService.findWordRootByAbbr(1L, "cpn_test").orElseThrow().cnName()).isEqualTo("测试优惠券新版");
    }

    @Test
    void importDataElementsSupportsReferenceResolutionAutoTranslateAndAutoPublish() throws Exception {
        // Seed word roots for auto-translation test
        wordRootService.createWordRoot(adminCtx, "测试券", "t_cpn", "test_coupon", "PUBLISHED");
        wordRootService.createWordRoot(adminCtx, "券号", "t_no", "test_number", "PUBLISHED");

        byte[] workbook = buildWorkbook(List.of(
                List.of("标准编码*", "中文名*", "标准英文名", "逻辑类型*", "长度/精度", "小数位", "默认可空", "默认值", "主题域编码", "安全分类编码", "码表编码", "变更说明"),
                // Auto-translate enName from word roots + valid DECIMAL
                List.of("DE_XLS_COUPON_NO", "测试券券号", "", "STRING", "64", "", "否", "", "", "", "", "导入单测"),
                // Valid DECIMAL with precision & scale
                List.of("DE_XLS_FEE", "手续费", "xls_fee", "DECIMAL", "18", "4", "是", "0.0000", "", "", "", "初始导入"),
                // Invalid DECIMAL scale > precision
                List.of("DE_XLS_BAD_DEC", "坏精度", "bad_dec", "DECIMAL", "4", "8", "是", "", "", "", "", ""),
                // Unknown subject area code
                List.of("DE_XLS_BAD_SA", "坏主题域", "bad_sa", "STRING", "32", "", "是", "", "NO_SUCH_DOMAIN_999", "", "", "")
        ));

        ExcelImportResult res = excelImportService.importDataElements(adminCtx, new ByteArrayInputStream(workbook), "SKIP", true);
        assertThat(res.totalRows()).isEqualTo(4);
        assertThat(res.createdCount()).isEqualTo(2);
        assertThat(res.failedCount()).isEqualTo(2);

        Long couponId = dataElementService.findIdByCode(1L, "DE_XLS_COUPON_NO").orElseThrow();
        DataElementDraftView draft = dataElementService.getDraft(1L, couponId);
        assertThat(draft.enName()).isEqualTo("test_coupon_test_number");
        assertThat(draft.nullableDefault()).isFalse();
        assertThat(dataElementService.listVersions(1L, couponId)).hasSize(1);

        // Overwrite existing draft
        byte[] overwriteWb = buildWorkbook(List.of(
                List.of("标准编码*", "中文名*", "标准英文名", "逻辑类型*", "长度/精度", "小数位", "默认可空", "变更说明"),
                List.of("DE_XLS_FEE", "平台手续费", "xls_fee", "DECIMAL", "20", "4", "否", "扩宽精度")
        ));
        ExcelImportResult resOver = excelImportService.importDataElements(adminCtx, new ByteArrayInputStream(overwriteWb), "OVERWRITE", false);
        assertThat(resOver.updatedCount()).isEqualTo(1);
        Long feeId = dataElementService.findIdByCode(1L, "DE_XLS_FEE").orElseThrow();
        DataElementDraftView feeDraft = dataElementService.getDraft(1L, feeId);
        assertThat(feeDraft.cnName()).isEqualTo("平台手续费");
        assertThat(feeDraft.lengthVal()).isEqualTo(20);
        assertThat(feeDraft.lockVersion()).isEqualTo(2);
    }

    @Test
    void importCodeSetsSupportsGroupingConflictStrategiesAndAutoPublish() throws Exception {
        byte[] tpl = excelImportService.generateCodeSetTemplate();
        try (var wb = WorkbookFactory.create(new ByteArrayInputStream(tpl))) {
            assertThat(wb.getNumberOfSheets()).isEqualTo(2);
            assertThat(wb.getSheetAt(0).getRow(0).getCell(0).getStringCellValue()).contains("码表编码");
        }

        byte[] wb1 = buildWorkbook(List.of(
                List.of("码表编码*", "码表名称*", "枚举值编码*", "枚举值含义*", "排序号", "变更说明"),
                List.of("CS_XLS_CURR", "测试币种", "CNY", "人民币", "1", "单测导入"),
                List.of("CS_XLS_CURR", "", "USD", "美元", "2", ""),
                List.of("CS_XLS_BAD", "坏码表", "A", "项A", "1", ""),
                List.of("CS_XLS_BAD", "坏码表", "A", "重复项A", "2", "")
        ));

        ExcelImportResult res1 = excelImportService.importCodeSets(adminCtx, new ByteArrayInputStream(wb1), "SKIP", true);
        assertThat(res1.totalRows()).isEqualTo(4);
        assertThat(res1.createdCount()).isEqualTo(1);
        assertThat(res1.failedCount()).isEqualTo(1);

        Long currId = codeSetService.findIdByCode(1L, "CS_XLS_CURR").orElseThrow();
        CodeSetDraftView draft = codeSetService.getDraft(1L, currId);
        assertThat(draft.name()).isEqualTo("测试币种");
        assertThat(draft.items()).hasSize(2);
        assertThat(codeSetService.listVersions(1L, currId)).hasSize(1);
        assertThat(codeSetService.findIdByCode(1L, "CS_XLS_BAD")).isEmpty();

        // Re-import with OVERWRITE adding a 3rd item
        byte[] wb2 = buildWorkbook(List.of(
                List.of("码表编码*", "码表名称*", "枚举值编码*", "枚举值含义*"),
                List.of("CS_XLS_CURR", "国际币种", "CNY", "人民币"),
                List.of("CS_XLS_CURR", "", "USD", "美元"),
                List.of("CS_XLS_CURR", "", "EUR", "欧元")
        ));
        ExcelImportResult res2 = excelImportService.importCodeSets(adminCtx, new ByteArrayInputStream(wb2), "OVERWRITE", false);
        assertThat(res2.updatedCount()).isEqualTo(1);
        CodeSetDraftView updatedDraft = codeSetService.getDraft(1L, currId);
        assertThat(updatedDraft.name()).isEqualTo("国际币种");
        assertThat(updatedDraft.items()).hasSize(3);
        assertThat(updatedDraft.lockVersion()).isEqualTo(2);
    }

    private byte[] buildWorkbook(List<List<String>> rows) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("Sheet1");
            for (int r = 0; r < rows.size(); r++) {
                Row row = sheet.createRow(r);
                List<String> cols = rows.get(r);
                for (int c = 0; c < cols.size(); c++) {
                    row.createCell(c).setCellValue(cols.get(c));
                }
            }
            wb.write(out);
            return out.toByteArray();
        }
    }
}
