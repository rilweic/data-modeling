package com.datamodeling.modeling.service;

import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.modeling.service.ModelingService.LayerView;
import com.datamodeling.modeling.service.ModelingService.ModelColumnInput;
import com.datamodeling.modeling.service.ModelingService.ModelDraftView;
import com.datamodeling.modeling.service.ModelingService.SubjectAreaView;
import com.datamodeling.standards.domain.StandardModels.DataElementSummary;
import com.datamodeling.standards.domain.StandardModels.DataElementVersionSnapshot;
import com.datamodeling.standards.domain.StandardModels.ExcelImportError;
import com.datamodeling.standards.domain.StandardModels.ExcelImportResult;
import com.datamodeling.standards.service.DataElementService;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Excel (.xlsx / .xls) template generation and batch import service for Model Tables and Columns.
 * Delegates all writes to {@link ModelingService} to preserve STRICT layer checks, standard binding
 * validation, optimistic locking, and audit trails.
 */
@Service
public class ModelExcelImportService {

    private static final int MAX_IMPORT_ROWS = 10000;
    private static final Pattern IDENTIFIER_PATTERN = Pattern.compile("^[a-zA-Z][a-zA-Z0-9_]*$");
    private static final Set<String> VALID_TABLE_TYPES = Set.of("NORMAL", "DIM", "FACT", "WIDE");
    private static final Set<String> VALID_DEFAULT_KINDS = Set.of("NONE", "LITERAL", "CURRENT_TIMESTAMP");

    private final ModelingService modelingService;
    private final DataElementService dataElementService;
    private final TransactionTemplate importTransaction;

    public ModelExcelImportService(
            ModelingService modelingService,
            DataElementService dataElementService,
            PlatformTransactionManager transactionManager
    ) {
        this.modelingService = modelingService;
        this.dataElementService = dataElementService;
        this.importTransaction = new TransactionTemplate(transactionManager);
    }

    // ==================== Template Generation ====================

    public byte[] generateModelTemplate(long tenantId, long workspaceId) {
        List<SubjectAreaView> subjectAreas = modelingService.listSubjectAreas(tenantId, workspaceId);
        List<LayerView> layers = modelingService.listLayers(tenantId, workspaceId);
        List<DataElementSummary> publishedElements = dataElementService.listDataElements(tenantId, null).stream()
                .filter(de -> de.latestVersion() > 0)
                .toList();

        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CellStyle headerStyle = createHeaderStyle(wb);
            CellStyle subHeaderStyle = createSubHeaderStyle(wb);

            // Sheet 1: 模型表清单
            Sheet tableSheet = wb.createSheet("模型表清单");
            String[] tHeaders = {"表名*", "中文名*", "分层编码*", "逻辑库名", "主题域编码", "表类型", "物理注释", "业务描述"};
            int[] tWidths = {24, 20, 12, 14, 16, 12, 24, 30};
            Row th = tableSheet.createRow(0);
            for (int i = 0; i < tHeaders.length; i++) {
                Cell cell = th.createCell(i);
                cell.setCellValue(tHeaders[i]);
                cell.setCellStyle(headerStyle);
                tableSheet.setColumnWidth(i, tWidths[i] * 256);
            }
            th.setHeightInPoints(24);

            String sampleLayer = layers.stream().filter(l -> "DWD".equalsIgnoreCase(l.code()))
                    .map(LayerView::code).findFirst()
                    .orElse(layers.isEmpty() ? "DWD" : layers.get(0).code());
            String sampleDomain = subjectAreas.isEmpty() ? "" : subjectAreas.get(0).code();

            Row sampleTableRow = tableSheet.createRow(1);
            String[] sampleTableVals = {
                    "dwd_trd_refund_di", "交易退款明细表", sampleLayer, "dw_core",
                    sampleDomain, "FACT", "交易退款明细事实表", "按退款单粒度的交易退款事实明细"
            };
            for (int i = 0; i < sampleTableVals.length; i++) {
                sampleTableRow.createCell(i).setCellValue(sampleTableVals[i]);
            }

            // Sheet 2: 字段清单
            Sheet colSheet = wb.createSheet("字段清单");
            String[] cHeaders = {
                    "表名*", "字段名*", "中文名", "绑定数据元编码", "物理类型", "长度/精度", "小数位",
                    "主键", "可空", "默认值类型", "默认值", "物理注释", "业务描述", "豁免原因"
            };
            int[] cWidths = {22, 18, 16, 18, 14, 10, 8, 8, 8, 14, 14, 22, 24, 20};
            Row ch = colSheet.createRow(0);
            for (int i = 0; i < cHeaders.length; i++) {
                Cell cell = ch.createCell(i);
                cell.setCellValue(cHeaders[i]);
                cell.setCellStyle(headerStyle);
                colSheet.setColumnWidth(i, cWidths[i] * 256);
            }
            ch.setHeightInPoints(24);

            String sampleDeCode = publishedElements.isEmpty() ? "" : publishedElements.get(0).code();
            Object[][] sampleCols = {
                    {"dwd_trd_refund_di", "refund_id", "退款单ID", "", "bigint", "", "", "是", "否", "NONE", "", "主键ID", "退款单唯一主键", ""},
                    {"dwd_trd_refund_di", "refund_amt", "退款金额", "", "decimal", 18, 2, "否", "否", "LITERAL", "0.00", "退款金额（元）", "实际退款金额", ""},
                    sampleDeCode.isEmpty()
                            ? new Object[]{"dwd_trd_refund_di", "create_time", "创建时间", "", "datetime", "", "", "否", "否", "CURRENT_TIMESTAMP", "", "创建时间", "记录创建时间", ""}
                            : new Object[]{"dwd_trd_refund_di", publishedElements.get(0).enName(), "", sampleDeCode, "", "", "", "否", "", "NONE", "", "绑定数据元自动继承类型与中文名", "", ""}
            };
            for (int r = 0; r < sampleCols.length; r++) {
                Row row = colSheet.createRow(r + 1);
                for (int c = 0; c < sampleCols[r].length; c++) {
                    Object v = sampleCols[r][c];
                    if (v instanceof Number n) row.createCell(c).setCellValue(n.doubleValue());
                    else row.createCell(c).setCellValue(String.valueOf(v));
                }
            }

            // Sheet 3: 参考编码与说明
            Sheet guide = wb.createSheet("参考编码与说明");
            guide.setColumnWidth(0, 22 * 256);
            guide.setColumnWidth(1, 22 * 256);
            guide.setColumnWidth(2, 52 * 256);
            int idx = 0;

            Row g0 = guide.createRow(idx++);
            g0.createCell(0).setCellValue("填写说明");
            g0.createCell(1).setCellValue("适用 Sheet");
            g0.createCell(2).setCellValue("规则说明");
            for (int i = 0; i < 3; i++) g0.getCell(i).setCellStyle(subHeaderStyle);

            String[][] notes = {
                    {"两页配合导入", "模型表清单 + 字段清单", "Sheet1 填表级信息，Sheet2 按「表名」填对应字段；支持一次导入多张表"},
                    {"绑定数据元自动继承", "字段清单", "填写「绑定数据元编码」后，若留空中文名/物理类型/长度/小数位/可空，将自动从已发布数据元继承"},
                    {"主题域归属", "模型表清单", "填下方主题域编码；留空时若在左侧选中了某个主题域，将自动归属到该主题域"},
                    {"表类型", "模型表清单", "可选：NORMAL(普通表)、DIM(维度表)、FACT(事实表)、WIDE(汇总宽表)，默认 NORMAL"},
                    {"默认值类型", "字段清单", "可选：NONE(无)、LITERAL(常量)、CURRENT_TIMESTAMP；填了默认值但留空类型时自动按 LITERAL 处理"},
                    {"强约束分层校验", "全部", "若目标分层为 STRICT，将执行数据元类型一致与禁止缩窄校验；放宽长度/精度需填「豁免原因」"}
            };
            for (String[] n : notes) {
                Row r = guide.createRow(idx++);
                r.createCell(0).setCellValue(n[0]);
                r.createCell(1).setCellValue(n[1]);
                r.createCell(2).setCellValue(n[2]);
            }

            idx++;
            Row saH = guide.createRow(idx++);
            saH.createCell(0).setCellValue("可用主题域编码");
            saH.createCell(1).setCellValue("主题域名称");
            saH.createCell(2).setCellValue("树形层级路径");
            for (int i = 0; i < 3; i++) saH.getCell(i).setCellStyle(subHeaderStyle);
            Map<Long, String> pathMap = buildSubjectAreaPaths(subjectAreas);
            for (SubjectAreaView sa : subjectAreas) {
                Row r = guide.createRow(idx++);
                r.createCell(0).setCellValue(sa.code());
                r.createCell(1).setCellValue(sa.name());
                r.createCell(2).setCellValue(pathMap.getOrDefault(sa.id(), sa.name()));
            }

            idx++;
            Row lH = guide.createRow(idx++);
            lH.createCell(0).setCellValue("可用分层编码");
            lH.createCell(1).setCellValue("分层名称");
            lH.createCell(2).setCellValue("标准约束级别");
            for (int i = 0; i < 3; i++) lH.getCell(i).setCellStyle(subHeaderStyle);
            for (LayerView l : layers) {
                Row r = guide.createRow(idx++);
                r.createCell(0).setCellValue(l.code());
                r.createCell(1).setCellValue(l.name());
                r.createCell(2).setCellValue(l.enforcementLevel());
            }

            idx++;
            Row deH = guide.createRow(idx++);
            deH.createCell(0).setCellValue("已发布数据元编码");
            deH.createCell(1).setCellValue("中文名");
            deH.createCell(2).setCellValue("标准英文名 / 最新版本");
            for (int i = 0; i < 3; i++) deH.getCell(i).setCellStyle(subHeaderStyle);
            for (DataElementSummary de : publishedElements) {
                Row r = guide.createRow(idx++);
                r.createCell(0).setCellValue(de.code());
                r.createCell(1).setCellValue(de.cnName());
                r.createCell(2).setCellValue(de.enName() + " (v" + de.latestVersion() + ")");
            }

            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new DomainException(HttpStatus.INTERNAL_SERVER_ERROR, "生成模型 Excel 模板失败: " + e.getMessage());
        }
    }

    // ==================== Model Import ====================

    private static final class ParsedTableSpec {
        final int rowNo;
        final String tableName;
        final String cnName;
        final long layerId;
        final String logicalDbName;
        final Long subjectAreaId;
        final String tableType;
        final String dbComment;
        final String bizDescription;
        final List<ModelColumnInput> columns = new ArrayList<>();
        final Set<String> seenColNames = new HashSet<>();
        boolean hasColumnError = false;

        ParsedTableSpec(int rowNo, String tableName, String cnName, long layerId, String logicalDbName,
                        Long subjectAreaId, String tableType, String dbComment, String bizDescription) {
            this.rowNo = rowNo;
            this.tableName = tableName;
            this.cnName = cnName;
            this.layerId = layerId;
            this.logicalDbName = logicalDbName;
            this.subjectAreaId = subjectAreaId;
            this.tableType = tableType;
            this.dbComment = dbComment;
            this.bizDescription = bizDescription;
        }
    }

    public ExcelImportResult importModels(
            RequestContext ctx,
            long workspaceId,
            InputStream inputStream,
            String conflictStrategy,
            boolean autoPublish,
            Long defaultSubjectAreaId
    ) {
        boolean overwrite = "OVERWRITE".equalsIgnoreCase(conflictStrategy);
        DataFormatter formatter = new DataFormatter();

        // Preload workspace dictionaries
        List<LayerView> layers = modelingService.listLayers(ctx.tenantId(), workspaceId);
        Map<String, LayerView> layerByCode = new HashMap<>();
        for (LayerView l : layers) {
            layerByCode.put(l.code().toLowerCase(Locale.ROOT), l);
        }

        List<SubjectAreaView> subjectAreas = modelingService.listSubjectAreas(ctx.tenantId(), workspaceId);
        Map<String, Long> saByCode = new HashMap<>();
        Map<String, Long> saByName = new HashMap<>();
        Set<String> ambiguousSaNames = new HashSet<>();
        for (SubjectAreaView sa : subjectAreas) {
            saByCode.put(sa.code().toLowerCase(Locale.ROOT), sa.id());
            String nameKey = sa.name().toLowerCase(Locale.ROOT);
            if (saByName.containsKey(nameKey)) ambiguousSaNames.add(nameKey);
            else saByName.put(nameKey, sa.id());
        }
        Long resolvedDefaultSaId = (defaultSubjectAreaId != null
                && subjectAreas.stream().anyMatch(s -> s.id() == defaultSubjectAreaId))
                ? defaultSubjectAreaId
                : null;

        List<DataElementSummary> allElements = dataElementService.listDataElements(ctx.tenantId(), null);
        Map<String, DataElementSummary> deByCode = new HashMap<>();
        for (DataElementSummary de : allElements) {
            deByCode.put(de.code().toLowerCase(Locale.ROOT), de);
        }
        Map<Long, DataElementVersionSnapshot> deSnapCache = new HashMap<>();

        try (Workbook wb = openWorkbook(inputStream)) {
            Sheet tableSheet = findSheet(wb, List.of("模型表清单", "表清单", "模型表", "tables"), 0);
            Sheet colSheet = findSheet(wb, List.of("字段清单", "列清单", "字段", "columns"), 1);

            if (tableSheet == null || tableSheet.getPhysicalNumberOfRows() == 0) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "Excel 缺少「模型表清单」页或内容为空");
            }
            if (colSheet == null || colSheet.getPhysicalNumberOfRows() == 0) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "Excel 缺少「字段清单」页（Sheet2）或内容为空");
            }

            // 1. Parse Sheet 1 (Tables)
            Row tHeader = tableSheet.getRow(tableSheet.getFirstRowNum());
            Map<String, Integer> tCols = resolveColumns(tHeader, formatter, Map.of(
                    "tableName", List.of("表名", "物理表名", "模型表名", "table_name", "tablename"),
                    "cnName", List.of("中文名", "中文表名", "表中文名", "cn_name", "cnname"),
                    "layerCode", List.of("分层编码", "数仓分层", "分层", "layer_code", "layer"),
                    "logicalDbName", List.of("逻辑库名", "逻辑库", "logical_db_name", "logicaldb"),
                    "subjectArea", List.of("主题域编码", "所属主题域", "主题域", "subject_area_code", "subject_area"),
                    "tableType", List.of("表类型", "table_type", "tabletype"),
                    "dbComment", List.of("物理注释", "表注释", "db_comment", "comment"),
                    "bizDescription", List.of("业务描述", "业务说明", "biz_description")
            ));

            if (!tCols.containsKey("tableName") || !tCols.containsKey("cnName") || !tCols.containsKey("layerCode")) {
                throw new DomainException(HttpStatus.BAD_REQUEST,
                        "「模型表清单」缺少必要列，请至少包含「表名」「中文名」「分层编码」（建议先下载标准模板）");
            }

            List<ExcelImportError> errors = new ArrayList<>();
            Map<String, ParsedTableSpec> tablesByKey = new LinkedHashMap<>();
            int totalTableRows = 0;

            for (int r = tHeader.getRowNum() + 1; r <= tableSheet.getLastRowNum(); r++) {
                Row row = tableSheet.getRow(r);
                if (isRowBlank(row, formatter)) continue;
                totalTableRows++;
                int excelRowNo = r + 1;

                String tableName = readCell(row, tCols.get("tableName"), formatter);
                String cnName = readCell(row, tCols.get("cnName"), formatter);
                String layerCode = readCell(row, tCols.get("layerCode"), formatter);
                String logicalDb = readCell(row, tCols.get("logicalDbName"), formatter);
                String saRef = readCell(row, tCols.get("subjectArea"), formatter);
                String tableTypeRaw = readCell(row, tCols.get("tableType"), formatter);
                String dbComment = readCell(row, tCols.get("dbComment"), formatter);
                String bizDesc = readCell(row, tCols.get("bizDescription"), formatter);

                String idLabel = !tableName.isEmpty() ? tableName : "表清单#" + excelRowNo;
                if (tableName.isEmpty() || cnName.isEmpty() || layerCode.isEmpty()) {
                    errors.add(new ExcelImportError(excelRowNo, idLabel, "模型表清单：表名、中文名、分层编码均为必填项"));
                    continue;
                }
                if (tableName.length() > 128 || !IDENTIFIER_PATTERN.matcher(tableName).matches()) {
                    errors.add(new ExcelImportError(excelRowNo, tableName, "模型表清单：物理表名格式无效（需字母开头，仅含字母/数字/下划线）"));
                    continue;
                }
                if (cnName.length() > 128) {
                    errors.add(new ExcelImportError(excelRowNo, tableName, "模型表清单：中文名长度不能超过 128 字符"));
                    continue;
                }

                LayerView layer = layerByCode.get(layerCode.toLowerCase(Locale.ROOT));
                if (layer == null) {
                    errors.add(new ExcelImportError(excelRowNo, tableName, "模型表清单：未找到分层编码「" + layerCode + "」"));
                    continue;
                }

                String finalLogicalDb = logicalDb.isEmpty() ? "dw_core" : logicalDb;
                if (finalLogicalDb.length() > 128) {
                    errors.add(new ExcelImportError(excelRowNo, tableName, "模型表清单：逻辑库名长度不能超过 128 字符"));
                    continue;
                }

                Long saId = resolvedDefaultSaId;
                if (!saRef.isEmpty()) {
                    String key = saRef.toLowerCase(Locale.ROOT);
                    saId = saByCode.get(key);
                    if (saId == null) {
                        if (ambiguousSaNames.contains(key)) {
                            errors.add(new ExcelImportError(excelRowNo, tableName, "模型表清单：主题域名称「" + saRef + "」重名，请改填主题域编码"));
                            continue;
                        }
                        saId = saByName.get(key);
                    }
                    if (saId == null) {
                        errors.add(new ExcelImportError(excelRowNo, tableName, "模型表清单：未找到主题域「" + saRef + "」"));
                        continue;
                    }
                }

                String tableType = normalizeTableType(tableTypeRaw);
                if (tableType == null) {
                    errors.add(new ExcelImportError(excelRowNo, tableName, "模型表清单：不支持的表类型「" + tableTypeRaw + "」（可选 NORMAL/DIM/FACT/WIDE）"));
                    continue;
                }

                String tableKey = tableName.toLowerCase(Locale.ROOT);
                if (tablesByKey.containsKey(tableKey)) {
                    errors.add(new ExcelImportError(excelRowNo, tableName, "模型表清单：Excel 内存在重复的表名"));
                    continue;
                }

                tablesByKey.put(tableKey, new ParsedTableSpec(
                        excelRowNo, tableName, cnName, layer.id(), finalLogicalDb, saId,
                        tableType, dbComment.isEmpty() ? cnName : dbComment, bizDesc
                ));
            }

            // 2. Parse Sheet 2 (Columns)
            Row cHeader = colSheet.getRow(colSheet.getFirstRowNum());
            Map<String, Integer> cCols = resolveColumns(cHeader, formatter, Map.ofEntries(
                    Map.entry("tableName", List.of("表名", "物理表名", "模型表名", "table_name", "tablename")),
                    Map.entry("colName", List.of("字段名", "列名", "物理字段名", "col_name", "colname")),
                    Map.entry("cnName", List.of("中文名", "字段中文名", "中文名称", "cn_name", "cnname")),
                    Map.entry("dataElementCode", List.of("绑定数据元编码", "数据元编码", "标准编码", "data_element_code")),
                    Map.entry("physicalType", List.of("物理类型", "字段类型", "数据类型", "physical_type", "type")),
                    Map.entry("lengthVal", List.of("长度/精度", "长度", "精度", "length_val", "length")),
                    Map.entry("scaleVal", List.of("小数位", "标度", "scale_val", "scale")),
                    Map.entry("isPk", List.of("主键", "是否主键", "is_pk", "pk")),
                    Map.entry("nullable", List.of("可空", "是否可空", "允许空", "nullable")),
                    Map.entry("defaultKind", List.of("默认值类型", "default_kind")),
                    Map.entry("defaultValue", List.of("默认值", "default_value")),
                    Map.entry("dbComment", List.of("物理注释", "字段注释", "注释", "db_comment", "comment")),
                    Map.entry("bizDescription", List.of("业务描述", "业务说明", "biz_description")),
                    Map.entry("overrideReason", List.of("豁免原因", "覆盖说明", "override_reason"))
            ));

            if (!cCols.containsKey("tableName") || !cCols.containsKey("colName")) {
                throw new DomainException(HttpStatus.BAD_REQUEST,
                        "「字段清单」缺少必要列，请至少包含「表名」「字段名」（建议先下载标准模板）");
            }

            int parsedColRows = 0;
            for (int r = cHeader.getRowNum() + 1; r <= colSheet.getLastRowNum(); r++) {
                Row row = colSheet.getRow(r);
                if (isRowBlank(row, formatter)) continue;
                parsedColRows++;
                if (parsedColRows > MAX_IMPORT_ROWS) {
                    throw new DomainException(HttpStatus.BAD_REQUEST, "字段清单单次最多支持 " + MAX_IMPORT_ROWS + " 行");
                }

                int excelRowNo = r + 1;
                String tableName = readCell(row, cCols.get("tableName"), formatter);
                String colName = readCell(row, cCols.get("colName"), formatter);
                String cnName = readCell(row, cCols.get("cnName"), formatter);
                String deCode = readCell(row, cCols.get("dataElementCode"), formatter);
                String physicalType = readCell(row, cCols.get("physicalType"), formatter);
                String lengthRaw = readCell(row, cCols.get("lengthVal"), formatter);
                String scaleRaw = readCell(row, cCols.get("scaleVal"), formatter);
                String isPkRaw = readCell(row, cCols.get("isPk"), formatter);
                String nullableRaw = readCell(row, cCols.get("nullable"), formatter);
                String defaultKindRaw = readCell(row, cCols.get("defaultKind"), formatter);
                String defaultValue = readCell(row, cCols.get("defaultValue"), formatter);
                String dbComment = readCell(row, cCols.get("dbComment"), formatter);
                String bizDesc = readCell(row, cCols.get("bizDescription"), formatter);
                String overrideReason = readCell(row, cCols.get("overrideReason"), formatter);

                String colIdLabel = (tableName.isEmpty() ? "?" : tableName) + "." + (colName.isEmpty() ? "行" + excelRowNo : colName);
                if (tableName.isEmpty()) {
                    errors.add(new ExcelImportError(excelRowNo, colIdLabel, "字段清单：表名不能为空"));
                    continue;
                }
                ParsedTableSpec tableSpec = tablesByKey.get(tableName.toLowerCase(Locale.ROOT));
                if (tableSpec == null) {
                    errors.add(new ExcelImportError(excelRowNo, colIdLabel, "字段清单：表「" + tableName + "」未在「模型表清单」中定义或表定义校验失败"));
                    continue;
                }
                if (colName.isEmpty() || colName.length() > 128 || !IDENTIFIER_PATTERN.matcher(colName).matches()) {
                    tableSpec.hasColumnError = true;
                    errors.add(new ExcelImportError(excelRowNo, colIdLabel, "字段清单：字段名不能为空且需为有效英文标识符"));
                    continue;
                }
                if (!tableSpec.seenColNames.add(colName.toLowerCase(Locale.ROOT))) {
                    tableSpec.hasColumnError = true;
                    errors.add(new ExcelImportError(excelRowNo, colIdLabel, "字段清单：同一表内存在重复字段名「" + colName + "」"));
                    continue;
                }

                // Resolve optional bound Data Element & inherit defaults
                Long deId = null;
                Integer deVer = null;
                DataElementVersionSnapshot deSnap = null;
                if (!deCode.isEmpty()) {
                    DataElementSummary de = deByCode.get(deCode.toLowerCase(Locale.ROOT));
                    if (de == null) {
                        tableSpec.hasColumnError = true;
                        errors.add(new ExcelImportError(excelRowNo, colIdLabel, "字段清单：未找到数据元编码「" + deCode + "」"));
                        continue;
                    }
                    if (de.latestVersion() <= 0) {
                        tableSpec.hasColumnError = true;
                        errors.add(new ExcelImportError(excelRowNo, colIdLabel, "字段清单：数据元「" + deCode + "」尚未发布不可变版本，无法绑定"));
                        continue;
                    }
                    deId = de.id();
                    deVer = de.latestVersion();
                    final long snapDeId = deId;
                    final int snapDeVer = deVer;
                    deSnap = deSnapCache.computeIfAbsent(snapDeId, k -> dataElementService.getVersion(ctx.tenantId(), snapDeId, snapDeVer));
                }

                Integer lengthVal;
                Integer scaleVal;
                try {
                    lengthVal = parseOptionalInt(lengthRaw, "长度/精度");
                    scaleVal = parseOptionalInt(scaleRaw, "小数位");
                } catch (IllegalArgumentException ex) {
                    tableSpec.hasColumnError = true;
                    errors.add(new ExcelImportError(excelRowNo, colIdLabel, "字段清单：" + ex.getMessage()));
                    continue;
                }

                // Inherit from Data Element when blank
                if (deSnap != null) {
                    if (cnName.isEmpty()) cnName = deSnap.cnName();
                    if (physicalType.isEmpty()) {
                        physicalType = mapLogicalToMysqlType(deSnap.logicalType());
                    }
                    if (lengthVal == null && deSnap.lengthVal() != null && typeNeedsLength(physicalType)) {
                        lengthVal = deSnap.lengthVal();
                    }
                    if (scaleVal == null && deSnap.scaleVal() != null && "decimal".equalsIgnoreCase(physicalType)) {
                        scaleVal = deSnap.scaleVal();
                    }
                }

                if (physicalType.isEmpty()) {
                    tableSpec.hasColumnError = true;
                    errors.add(new ExcelImportError(excelRowNo, colIdLabel, "字段清单：未绑定数据元时「物理类型」为必填项"));
                    continue;
                }
                if (cnName.isEmpty()) {
                    cnName = colName;
                }

                Boolean isPk = parseOptionalBoolean(isPkRaw, false);
                if (isPk == null) {
                    tableSpec.hasColumnError = true;
                    errors.add(new ExcelImportError(excelRowNo, colIdLabel, "字段清单：主键格式无效（请填 是/否）"));
                    continue;
                }

                boolean defaultNullable = deSnap != null ? deSnap.nullableDefault() : true;
                Boolean nullable = parseOptionalBoolean(nullableRaw, defaultNullable);
                if (nullable == null) {
                    tableSpec.hasColumnError = true;
                    errors.add(new ExcelImportError(excelRowNo, colIdLabel, "字段清单：可空格式无效（请填 是/否）"));
                    continue;
                }
                if (isPk) {
                    nullable = false;
                }

                String defaultKind = defaultKindRaw.isEmpty()
                        ? (defaultValue.isEmpty() ? "NONE" : "LITERAL")
                        : defaultKindRaw.toUpperCase(Locale.ROOT);
                if (!VALID_DEFAULT_KINDS.contains(defaultKind)) {
                    tableSpec.hasColumnError = true;
                    errors.add(new ExcelImportError(excelRowNo, colIdLabel, "字段清单：不支持的默认值类型「" + defaultKindRaw + "」（可选 NONE/LITERAL/CURRENT_TIMESTAMP）"));
                    continue;
                }

                tableSpec.columns.add(new ModelColumnInput(
                        tableSpec.columns.size() + 1,
                        colName.toLowerCase(Locale.ROOT),
                        cnName,
                        physicalType.toLowerCase(Locale.ROOT),
                        lengthVal,
                        scaleVal,
                        false,
                        nullable,
                        isPk,
                        false,
                        defaultKind,
                        "LITERAL".equals(defaultKind) ? defaultValue : null,
                        false,
                        bizDesc,
                        dbComment.isEmpty() ? cnName : dbComment,
                        deId,
                        deVer,
                        null,
                        overrideReason
                ));
            }

            // 3. Persist valid tables through ModelingService
            int created = 0;
            int updated = 0;
            int skipped = 0;

            for (ParsedTableSpec spec : tablesByKey.values()) {
                if (spec.hasColumnError) {
                    continue;
                }
                if (spec.columns.isEmpty()) {
                    errors.add(new ExcelImportError(spec.rowNo, spec.tableName, "模型表在「字段清单」中没有任何字段定义"));
                    continue;
                }
                try {
                    String outcome = importTransaction.execute(status -> {
                        Optional<Long> existingId = modelingService.findTableId(
                                ctx.tenantId(), workspaceId, "MYSQL", spec.logicalDbName, spec.tableName);
                        if (existingId.isPresent()) {
                            if (!overwrite) return "SKIPPED";
                            ModelDraftView cur = modelingService.getDraft(ctx.tenantId(), workspaceId, existingId.get());
                            modelingService.saveDraft(ctx, existingId.get(), spec.subjectAreaId, spec.layerId,
                                    spec.tableName, spec.cnName, spec.tableType, spec.bizDescription, spec.dbComment,
                                    cur.lockVersion(), spec.columns);
                            if (autoPublish && modelingService.hasUnpublishedChanges(ctx.tenantId(), existingId.get())) {
                                modelingService.publishVersion(ctx, existingId.get());
                            }
                            return "UPDATED";
                        }
                        ModelDraftView createdDraft = modelingService.createModelTable(
                                ctx, workspaceId, spec.subjectAreaId, spec.layerId, spec.logicalDbName,
                                spec.tableName, spec.cnName, spec.tableType, spec.bizDescription, spec.dbComment,
                                spec.columns);
                        if (autoPublish) {
                            modelingService.publishVersion(ctx, createdDraft.modelTableId());
                        }
                        return "CREATED";
                    });
                    if ("CREATED".equals(outcome)) created++;
                    else if ("UPDATED".equals(outcome)) updated++;
                    else skipped++;
                } catch (Exception ex) {
                    errors.add(new ExcelImportError(spec.rowNo, spec.tableName,
                            ex.getMessage() != null ? ex.getMessage() : "保存模型失败"));
                }
            }

            return new ExcelImportResult(totalTableRows, created, updated, skipped, errors.size(), errors);
        } catch (DomainException de) {
            throw de;
        } catch (Exception e) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "解析 Excel 文件失败，请确认上传的是有效的 .xlsx/.xls 文件: " + e.getMessage());
        }
    }

    // ==================== Helpers ====================

    private Sheet findSheet(Workbook wb, List<String> names, int fallbackIndex) {
        for (String name : names) {
            Sheet s = wb.getSheet(name);
            if (s != null) return s;
        }
        return wb.getNumberOfSheets() > fallbackIndex ? wb.getSheetAt(fallbackIndex) : null;
    }

    private Workbook openWorkbook(InputStream in) throws IOException {
        if (in == null) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "上传文件为空");
        }
        return WorkbookFactory.create(in);
    }

    private Map<String, Integer> resolveColumns(Row headerRow, DataFormatter formatter, Map<String, List<String>> aliases) {
        Map<String, Integer> result = new HashMap<>();
        if (headerRow == null) return result;
        Map<String, String> aliasToField = new HashMap<>();
        for (Map.Entry<String, List<String>> e : aliases.entrySet()) {
            for (String a : e.getValue()) {
                aliasToField.put(normalizeHeader(a), e.getKey());
            }
        }
        for (int c = 0; c < headerRow.getLastCellNum(); c++) {
            Cell cell = headerRow.getCell(c);
            if (cell == null) continue;
            String field = aliasToField.get(normalizeHeader(formatter.formatCellValue(cell)));
            if (field != null) result.putIfAbsent(field, c);
        }
        return result;
    }

    private String normalizeHeader(String raw) {
        if (raw == null) return "";
        return raw.replace("*", "").replace("＊", "").replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    private boolean isRowBlank(Row row, DataFormatter formatter) {
        if (row == null) return true;
        for (int c = 0; c < row.getLastCellNum(); c++) {
            Cell cell = row.getCell(c);
            if (cell != null && !formatter.formatCellValue(cell).trim().isEmpty()) return false;
        }
        return true;
    }

    private String readCell(Row row, Integer colIdx, DataFormatter formatter) {
        if (row == null || colIdx == null) return "";
        Cell cell = row.getCell(colIdx);
        return cell == null ? "" : formatter.formatCellValue(cell).trim();
    }

    private String normalizeTableType(String raw) {
        if (raw == null || raw.isBlank()) return "NORMAL";
        String trimmed = raw.trim();
        if ("普通表".equals(trimmed)) return "NORMAL";
        if ("维度表".equals(trimmed)) return "DIM";
        if ("事实表".equals(trimmed)) return "FACT";
        if ("汇总宽表".equals(trimmed) || "宽表".equals(trimmed)) return "WIDE";
        String upper = trimmed.toUpperCase(Locale.ROOT);
        return VALID_TABLE_TYPES.contains(upper) ? upper : null;
    }

    private String mapLogicalToMysqlType(String logicalType) {
        return switch (logicalType == null ? "" : logicalType.toUpperCase(Locale.ROOT)) {
            case "STRING" -> "varchar";
            case "TEXT" -> "text";
            case "INT" -> "int";
            case "BIGINT" -> "bigint";
            case "DECIMAL", "NUMERIC" -> "decimal";
            case "DOUBLE" -> "double";
            case "BOOLEAN" -> "tinyint(1)";
            case "DATE" -> "date";
            case "DATETIME" -> "datetime";
            case "TIMESTAMP" -> "timestamp";
            case "JSON" -> "json";
            default -> "varchar";
        };
    }

    private boolean typeNeedsLength(String physicalType) {
        String t = physicalType == null ? "" : physicalType.toLowerCase(Locale.ROOT);
        return t.equals("varchar") || t.equals("decimal") || t.equals("datetime") || t.equals("timestamp");
    }

    private Integer parseOptionalInt(String raw, String label) {
        if (raw == null || raw.isBlank()) return null;
        try {
            double d = Double.parseDouble(raw);
            if (d != Math.rint(d)) throw new IllegalArgumentException(label + "必须为整数：" + raw);
            return (int) d;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(label + "格式无效：" + raw);
        }
    }

    private Boolean parseOptionalBoolean(String raw, boolean defaultVal) {
        if (raw == null || raw.isBlank()) return defaultVal;
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (Set.of("是", "y", "yes", "true", "1", "pk", "可空").contains(s)) return true;
        if (Set.of("否", "n", "no", "false", "0", "非空", "不可空").contains(s)) return false;
        return null;
    }

    private Map<Long, String> buildSubjectAreaPaths(List<SubjectAreaView> list) {
        Map<Long, SubjectAreaView> byId = new HashMap<>();
        for (SubjectAreaView s : list) byId.put(s.id(), s);
        Map<Long, String> paths = new HashMap<>();
        for (SubjectAreaView s : list) {
            LinkedList<String> parts = new LinkedList<>();
            Set<Long> visited = new HashSet<>();
            SubjectAreaView cur = s;
            while (cur != null && visited.add(cur.id())) {
                parts.addFirst(cur.name());
                cur = cur.parentId() == null ? null : byId.get(cur.parentId());
            }
            paths.put(s.id(), String.join(" / ", parts));
        }
        return paths;
    }

    private CellStyle createHeaderStyle(Workbook wb) {
        CellStyle style = wb.createCellStyle();
        Font font = wb.createFont();
        font.setBold(true);
        font.setColor(IndexedColors.WHITE.getIndex());
        style.setFont(font);
        style.setFillForegroundColor(IndexedColors.ROYAL_BLUE.getIndex());
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        style.setAlignment(HorizontalAlignment.LEFT);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        return style;
    }

    private CellStyle createSubHeaderStyle(Workbook wb) {
        CellStyle style = wb.createCellStyle();
        Font font = wb.createFont();
        font.setBold(true);
        style.setFont(font);
        style.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        return style;
    }
}
