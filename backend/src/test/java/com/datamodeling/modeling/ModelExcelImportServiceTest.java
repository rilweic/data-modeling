package com.datamodeling.modeling;

import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.modeling.service.ModelExcelImportService;
import com.datamodeling.modeling.service.ModelingService;
import com.datamodeling.modeling.service.ModelingService.ModelDraftView;
import com.datamodeling.standards.domain.StandardModels.DataElementDraftView;
import com.datamodeling.standards.domain.StandardModels.ExcelImportResult;
import com.datamodeling.standards.service.DataElementService;
import com.datamodeling.standards.service.DataElementService.DataElementDraftCommand;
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
class ModelExcelImportServiceTest {

    @Autowired
    private ModelExcelImportService modelExcelImportService;

    @Autowired
    private ModelingService modelingService;

    @Autowired
    private DataElementService dataElementService;

    private final RequestContext ctx = new RequestContext(1L, "model-excel-tester", RoleGuard.DW_DEVELOPER);

    @Test
    void modelTemplateGeneratesThreeSheetsWithReferenceData() throws Exception {
        byte[] bytes = modelExcelImportService.generateModelTemplate(1L, 1L);
        try (var wb = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
            assertThat(wb.getNumberOfSheets()).isEqualTo(3);
            assertThat(wb.getSheetAt(0).getSheetName()).isEqualTo("模型表清单");
            assertThat(wb.getSheetAt(1).getSheetName()).isEqualTo("字段清单");
            assertThat(wb.getSheetAt(2).getSheetName()).contains("参考编码");
        }
    }

    @Test
    void importModelsSupportsStandardInheritanceStrictValidationAndOverwrite() throws Exception {
        // Publish a STRING(64) data element
        DataElementDraftView deDraft = dataElementService.createDataElement(ctx, "DE_MDL_XLS_CODE",
                new DataElementDraftCommand(null, "单测单号", "xls_order_no", "STRING", 64, null, false, null, null, null, null, "v1"));
        dataElementService.publish(ctx, deDraft.dataElementId());

        byte[] wb1 = buildTwoSheetWorkbook(
                List.of(
                        List.of("表名*", "中文名*", "分层编码*", "逻辑库名", "主题域编码", "表类型", "物理注释", "业务描述"),
                        List.of("dwd_xls_refund_di", "退款明细测试表", "DWD", "dw_core", "", "FACT", "退款明细", "测试导入"),
                        // STRICT layer violation table: binds STRING(64) to varchar(32) -> must be rejected cleanly
                        List.of("dwd_xls_bad_narrow", "非法缩窄表", "DWD", "dw_core", "", "FACT", "", "")
                ),
                List.of(
                        List.of("表名*", "字段名*", "中文名", "绑定数据元编码", "物理类型", "长度/精度", "小数位", "主键", "可空", "默认值类型", "默认值", "物理注释", "业务描述", "豁免原因"),
                        List.of("dwd_xls_refund_di", "refund_id", "退款ID", "", "bigint", "", "", "是", "否", "NONE", "", "主键", "", ""),
                        // Inherit cnName/type/length/nullable from DE_MDL_XLS_CODE!
                        List.of("dwd_xls_refund_di", "order_no", "", "DE_MDL_XLS_CODE", "", "", "", "否", "", "NONE", "", "", "", ""),
                        List.of("dwd_xls_bad_narrow", "bad_col", "缩窄列", "DE_MDL_XLS_CODE", "varchar", "32", "", "否", "否", "NONE", "", "", "", "")
                )
        );

        ExcelImportResult res1 = modelExcelImportService.importModels(ctx, 1L, new ByteArrayInputStream(wb1), "SKIP", true, null);
        assertThat(res1.totalRows()).isEqualTo(2);
        assertThat(res1.createdCount()).isEqualTo(1);
        assertThat(res1.failedCount()).isEqualTo(1);
        assertThat(res1.errors().get(0).message()).contains("禁止将字段");

        Long tableId = modelingService.findTableId(1L, 1L, "MYSQL", "dw_core", "dwd_xls_refund_di").orElseThrow();
        ModelDraftView draft = modelingService.getDraft(1L, tableId);
        assertThat(draft.columns()).hasSize(2);
        assertThat(draft.columns().get(1).cnName()).isEqualTo("单测单号");
        assertThat(draft.columns().get(1).physicalType()).isEqualTo("varchar");
        assertThat(draft.columns().get(1).lengthVal()).isEqualTo(64);
        assertThat(draft.columns().get(1).nullable()).isFalse();
        assertThat(modelingService.listVersions(1L, tableId)).hasSize(1);

        // Overwrite existing table adding a 3rd column
        byte[] wb2 = buildTwoSheetWorkbook(
                List.of(
                        List.of("表名*", "中文名*", "分层编码*", "逻辑库名", "表类型"),
                        List.of("dwd_xls_refund_di", "退款明细测试表V2", "DWD", "dw_core", "FACT")
                ),
                List.of(
                        List.of("表名*", "字段名*", "中文名", "物理类型", "长度/精度", "小数位", "主键", "可空"),
                        List.of("dwd_xls_refund_di", "refund_id", "退款ID", "bigint", "", "", "是", "否"),
                        List.of("dwd_xls_refund_di", "refund_amt", "退款金额", "decimal", "18", "2", "否", "否")
                )
        );
        ExcelImportResult res2 = modelExcelImportService.importModels(ctx, 1L, new ByteArrayInputStream(wb2), "OVERWRITE", false, null);
        assertThat(res2.updatedCount()).isEqualTo(1);
        ModelDraftView updated = modelingService.getDraft(1L, tableId);
        assertThat(updated.cnName()).isEqualTo("退款明细测试表V2");
        assertThat(updated.lockVersion()).isEqualTo(2);
        assertThat(updated.columns()).hasSize(2);
    }

    private byte[] buildTwoSheetWorkbook(List<List<String>> tableRows, List<List<String>> colRows) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            writeSheet(wb.createSheet("模型表清单"), tableRows);
            writeSheet(wb.createSheet("字段清单"), colRows);
            wb.write(out);
            return out.toByteArray();
        }
    }

    private void writeSheet(Sheet sheet, List<List<String>> rows) {
        for (int r = 0; r < rows.size(); r++) {
            Row row = sheet.createRow(r);
            List<String> cols = rows.get(r);
            for (int c = 0; c < cols.size(); c++) {
                row.createCell(c).setCellValue(cols.get(c));
            }
        }
    }
}
