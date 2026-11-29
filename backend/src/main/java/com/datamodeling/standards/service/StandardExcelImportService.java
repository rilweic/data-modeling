package com.datamodeling.standards.service;

import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.modeling.service.SubjectAreaQueryService;
import com.datamodeling.modeling.service.SubjectAreaQueryService.SubjectAreaRef;
import com.datamodeling.standards.domain.StandardModels.Classification;
import com.datamodeling.standards.domain.StandardModels.CodeSetDraftView;
import com.datamodeling.standards.domain.StandardModels.CodeSetItemInput;
import com.datamodeling.standards.domain.StandardModels.CodeSetSummary;
import com.datamodeling.standards.domain.StandardModels.DataElementDraftView;
import com.datamodeling.standards.domain.StandardModels.ExcelImportError;
import com.datamodeling.standards.domain.StandardModels.ExcelImportResult;
import com.datamodeling.standards.domain.StandardModels.TranslationResult;
import com.datamodeling.standards.domain.StandardModels.WordRoot;
import com.datamodeling.standards.service.DataElementService.DataElementDraftCommand;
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
 * Excel (.xlsx / .xls) template generation and batch import service for Word Roots and Data Elements.
 * All mutations delegate to {@link WordRootAndClassificationService} and {@link DataElementService}
 * to preserve tenant boundaries, optimistic locks, reference validation, and audit trails.
 */
@Service
public class StandardExcelImportService {

    private static final int MAX_IMPORT_ROWS = 5000;
    private static final Pattern IDENTIFIER_PATTERN = Pattern.compile("^[a-zA-Z][a-zA-Z0-9_]*$");
    private static final Set<String> VALID_LOGICAL_TYPES = Set.of(
            "STRING", "TEXT", "INT", "BIGINT", "DECIMAL", "DOUBLE", "BOOLEAN", "DATE", "DATETIME", "TIMESTAMP", "JSON"
    );
    private static final Set<String> VALID_WORD_ROOT_STATUS = Set.of("PUBLISHED", "DRAFT", "DEPRECATED");

    private final WordRootAndClassificationService wordRootService;
    private final DataElementService dataElementService;
    private final CodeSetService codeSetService;
    private final SubjectAreaQueryService subjectAreaQueryService;
    private final TransactionTemplate importTransaction;

    public StandardExcelImportService(
            WordRootAndClassificationService wordRootService,
            DataElementService dataElementService,
            CodeSetService codeSetService,
            SubjectAreaQueryService subjectAreaQueryService,
            PlatformTransactionManager transactionManager
    ) {
        this.wordRootService = wordRootService;
        this.dataElementService = dataElementService;
        this.codeSetService = codeSetService;
        this.subjectAreaQueryService = subjectAreaQueryService;
        this.importTransaction = new TransactionTemplate(transactionManager);
    }

    // ==================== Templates ====================

    public byte[] generateWordRootTemplate() {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CellStyle headerStyle = createHeaderStyle(wb);
            CellStyle noteHeaderStyle = createSubHeaderStyle(wb);

            Sheet sheet = wb.createSheet("词根导入");
            String[] headers = {"中文词根*", "英文简称*", "英文全称*", "状态"};
            int[] widths = {20, 18, 24, 16};
            Row headerRow = sheet.createRow(0);
            for (int i = 0; i < headers.length; i++) {
                Cell cell = headerRow.createCell(i);
                cell.setCellValue(headers[i]);
                cell.setCellStyle(headerStyle);
                sheet.setColumnWidth(i, widths[i] * 256);
            }
            headerRow.setHeightInPoints(24);

            Object[][] samples = {
                    {"客户", "cust", "customer", "PUBLISHED"},
                    {"支付", "pay", "payment", "PUBLISHED"},
                    {"金额", "amt", "amount", "PUBLISHED"}
            };
            for (int r = 0; r < samples.length; r++) {
                Row row = sheet.createRow(r + 1);
                for (int c = 0; c < samples[r].length; c++) {
                    row.createCell(c).setCellValue(String.valueOf(samples[r][c]));
                }
            }

            Sheet guide = wb.createSheet("填写说明");
            guide.setColumnWidth(0, 22 * 256);
            guide.setColumnWidth(1, 64 * 256);
            Row gh = guide.createRow(0);
            gh.createCell(0).setCellValue("字段名");
            gh.createCell(1).setCellValue("规则与说明");
            gh.getCell(0).setCellStyle(noteHeaderStyle);
            gh.getCell(1).setCellStyle(noteHeaderStyle);

            String[][] notes = {
                    {"中文词根*", "必填，最长 128 字符，例如：订单、客户、创建时间"},
                    {"英文简称*", "必填，租户内唯一，导入时自动转小写；仅支持字母开头及字母/数字/下划线"},
                    {"英文全称*", "必填，最长 128 字符，例如：order、customer"},
                    {"状态", "选填，默认 PUBLISHED（可选：PUBLISHED/已发布、DRAFT/草稿、DEPRECATED/已废弃）"},
                    {"重复处理", "导入时可选择「跳过已存在」或「覆盖更新」，单次最多导入 5000 行"}
            };
            for (int i = 0; i < notes.length; i++) {
                Row row = guide.createRow(i + 1);
                row.createCell(0).setCellValue(notes[i][0]);
                row.createCell(1).setCellValue(notes[i][1]);
            }

            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new DomainException(HttpStatus.INTERNAL_SERVER_ERROR, "生成词根 Excel 模板失败: " + e.getMessage());
        }
    }

    public byte[] generateDataElementTemplate(long tenantId) {
        List<SubjectAreaRef> subjectAreas = loadSubjectAreaRefs(tenantId);
        List<Classification> classifications = wordRootService.listClassifications(tenantId);
        List<CodeSetSummary> codeSets = codeSetService.listCodeSets(tenantId);

        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CellStyle headerStyle = createHeaderStyle(wb);
            CellStyle noteHeaderStyle = createSubHeaderStyle(wb);

            Sheet sheet = wb.createSheet("数据元导入");
            String[] headers = {
                    "标准编码*", "中文名*", "标准英文名", "逻辑类型*", "长度/精度", "小数位",
                    "默认可空", "默认值", "主题域编码", "安全分类编码", "码表编码", "变更说明"
            };
            int[] widths = {20, 18, 22, 14, 12, 10, 12, 14, 18, 18, 18, 28};
            Row headerRow = sheet.createRow(0);
            for (int i = 0; i < headers.length; i++) {
                Cell cell = headerRow.createCell(i);
                cell.setCellValue(headers[i]);
                cell.setCellStyle(headerStyle);
                sheet.setColumnWidth(i, widths[i] * 256);
            }
            headerRow.setHeightInPoints(24);

            String sampleDomainCode = subjectAreas.isEmpty() ? "" : subjectAreas.get(0).code();
            String sampleClassCode = classifications.isEmpty() ? "" : classifications.get(0).code();
            String sampleCodeSetCode = codeSets.stream().filter(c -> c.latestVersion() > 0).map(CodeSetSummary::code).findFirst().orElse("");

            Object[][] samples = {
                    {"DE_PAY_AMT", "支付金额", "pay_amt", "DECIMAL", 18, 2, "否", "0.00", sampleDomainCode, sampleClassCode, "", "Excel 导入示例"},
                    {"DE_ORD_STATUS", "订单状态", "ord_status", "STRING", 32, "", "否", "", sampleDomainCode, sampleClassCode, sampleCodeSetCode, "Excel 导入示例"}
            };
            for (int r = 0; r < samples.length; r++) {
                Row row = sheet.createRow(r + 1);
                for (int c = 0; c < samples[r].length; c++) {
                    Object val = samples[r][c];
                    if (val instanceof Number n) {
                        row.createCell(c).setCellValue(n.doubleValue());
                    } else {
                        row.createCell(c).setCellValue(String.valueOf(val));
                    }
                }
            }

            Sheet guide = wb.createSheet("参考编码与说明");
            guide.setColumnWidth(0, 20 * 256);
            guide.setColumnWidth(1, 24 * 256);
            guide.setColumnWidth(2, 48 * 256);

            int rowIdx = 0;
            Row h0 = guide.createRow(rowIdx++);
            h0.createCell(0).setCellValue("字段说明");
            h0.createCell(1).setCellValue("是否必填");
            h0.createCell(2).setCellValue("填写规则");
            for (int i = 0; i < 3; i++) h0.getCell(i).setCellStyle(noteHeaderStyle);

            String[][] rules = {
                    {"标准编码*", "必填", "租户内唯一，最长 64 字符，例如 DE_ORD_AMT"},
                    {"中文名*", "必填", "最长 128 字符，例如 订单金额"},
                    {"标准英文名", "选填", "留空时将自动使用词根库翻译中文名；若无法完整命中词根，请手工填写"},
                    {"逻辑类型*", "必填", "可选：STRING, TEXT, INT, BIGINT, DECIMAL, DOUBLE, BOOLEAN, DATE, DATETIME, TIMESTAMP, JSON"},
                    {"长度/精度", "选填", "正整数；STRING/DECIMAL 建议填写"},
                    {"小数位", "选填", "非负整数且不能大于精度（主要用于 DECIMAL）"},
                    {"默认可空", "选填", "默认 是；支持 是/否、Y/N、true/false、1/0"},
                    {"主题域编码", "选填", "填写下方可用主题域编码（或唯一主题域名称）"},
                    {"安全分类编码", "选填", "填写下方可用安全分类编码（或唯一分类名称）"},
                    {"码表编码", "选填", "填写下方已发布码表编码，导入时自动绑定其最新已发布版本"}
            };
            for (String[] rule : rules) {
                Row r = guide.createRow(rowIdx++);
                r.createCell(0).setCellValue(rule[0]);
                r.createCell(1).setCellValue(rule[1]);
                r.createCell(2).setCellValue(rule[2]);
            }

            rowIdx++;
            Row saHeader = guide.createRow(rowIdx++);
            saHeader.createCell(0).setCellValue("可用主题域编码");
            saHeader.createCell(1).setCellValue("主题域名称");
            saHeader.createCell(2).setCellValue("树形层级路径");
            for (int i = 0; i < 3; i++) saHeader.getCell(i).setCellStyle(noteHeaderStyle);

            Map<Long, String> pathMap = buildSubjectAreaPaths(subjectAreas);
            for (SubjectAreaRef sa : subjectAreas) {
                Row r = guide.createRow(rowIdx++);
                r.createCell(0).setCellValue(sa.code());
                r.createCell(1).setCellValue(sa.name());
                r.createCell(2).setCellValue(pathMap.getOrDefault(sa.id(), sa.name()));
            }

            rowIdx++;
            Row clsHeader = guide.createRow(rowIdx++);
            clsHeader.createCell(0).setCellValue("可用安全分类编码");
            clsHeader.createCell(1).setCellValue("分类名称");
            clsHeader.createCell(2).setCellValue("安全等级");
            for (int i = 0; i < 3; i++) clsHeader.getCell(i).setCellStyle(noteHeaderStyle);
            for (Classification c : classifications) {
                Row r = guide.createRow(rowIdx++);
                r.createCell(0).setCellValue(c.code());
                r.createCell(1).setCellValue(c.name());
                r.createCell(2).setCellValue("L" + c.securityLevel());
            }

            rowIdx++;
            Row csHeader = guide.createRow(rowIdx++);
            csHeader.createCell(0).setCellValue("可用码表编码");
            csHeader.createCell(1).setCellValue("码表名称");
            csHeader.createCell(2).setCellValue("最新发布版本");
            for (int i = 0; i < 3; i++) csHeader.getCell(i).setCellStyle(noteHeaderStyle);
            for (CodeSetSummary cs : codeSets) {
                if (cs.latestVersion() <= 0) continue;
                Row r = guide.createRow(rowIdx++);
                r.createCell(0).setCellValue(cs.code());
                r.createCell(1).setCellValue(cs.name());
                r.createCell(2).setCellValue("v" + cs.latestVersion());
            }

            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new DomainException(HttpStatus.INTERNAL_SERVER_ERROR, "生成数据元 Excel 模板失败: " + e.getMessage());
        }
    }

    public byte[] generateCodeSetTemplate() {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CellStyle headerStyle = createHeaderStyle(wb);
            CellStyle noteHeaderStyle = createSubHeaderStyle(wb);

            Sheet sheet = wb.createSheet("码表导入");
            String[] headers = {"码表编码*", "码表名称*", "枚举值编码*", "枚举值含义*", "排序号", "变更说明"};
            int[] widths = {20, 20, 18, 24, 10, 28};
            Row headerRow = sheet.createRow(0);
            for (int i = 0; i < headers.length; i++) {
                Cell cell = headerRow.createCell(i);
                cell.setCellValue(headers[i]);
                cell.setCellStyle(headerStyle);
                sheet.setColumnWidth(i, widths[i] * 256);
            }
            headerRow.setHeightInPoints(24);

            Object[][] samples = {
                    {"CS_CURRENCY", "币种代码", "CNY", "人民币", 1, "Excel 导入示例"},
                    {"CS_CURRENCY", "币种代码", "USD", "美元", 2, ""},
                    {"CS_CURRENCY", "币种代码", "EUR", "欧元", 3, ""},
                    {"CS_GENDER", "性别代码", "M", "男", 1, "Excel 导入示例"},
                    {"CS_GENDER", "性别代码", "F", "女", 2, ""},
                    {"CS_GENDER", "性别代码", "U", "未知", 3, ""}
            };
            for (int r = 0; r < samples.length; r++) {
                Row row = sheet.createRow(r + 1);
                for (int c = 0; c < samples[r].length; c++) {
                    Object val = samples[r][c];
                    if (val instanceof Number n) {
                        row.createCell(c).setCellValue(n.doubleValue());
                    } else {
                        row.createCell(c).setCellValue(String.valueOf(val));
                    }
                }
            }

            Sheet guide = wb.createSheet("填写说明");
            guide.setColumnWidth(0, 20 * 256);
            guide.setColumnWidth(1, 68 * 256);
            Row gh = guide.createRow(0);
            gh.createCell(0).setCellValue("字段名");
            gh.createCell(1).setCellValue("规则与说明");
            gh.getCell(0).setCellStyle(noteHeaderStyle);
            gh.getCell(1).setCellStyle(noteHeaderStyle);

            String[][] notes = {
                    {"码表编码*", "必填，租户内唯一，最长 64 字符。同一个码表的多个枚举项填相同的码表编码即可自动归组"},
                    {"码表名称*", "同一码表的首行必填，最长 128 字符；后续同行若留空将自动继承首行名称"},
                    {"枚举值编码*", "必填，同一码表内唯一，最长 64 字符（如 CNY、1、PAID）"},
                    {"枚举值含义*", "必填，最长 255 字符（如 人民币、已支付）"},
                    {"排序号", "选填，整数；留空时按 Excel 行顺序自动从 1 递增编号"},
                    {"变更说明", "选填，同一码表取首条非空说明，默认「Excel 批量导入」"},
                    {"原子性校验", "若某个码表存在非法行或重复枚举值编码，该码表整组跳过并列出具体行号，避免写入残缺码表"}
            };
            for (int i = 0; i < notes.length; i++) {
                Row row = guide.createRow(i + 1);
                row.createCell(0).setCellValue(notes[i][0]);
                row.createCell(1).setCellValue(notes[i][1]);
            }

            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new DomainException(HttpStatus.INTERNAL_SERVER_ERROR, "生成码表 Excel 模板失败: " + e.getMessage());
        }
    }

    // ==================== Word Root Import ====================

    public ExcelImportResult importWordRoots(RequestContext ctx, InputStream inputStream, String conflictStrategy) {
        boolean overwrite = "OVERWRITE".equalsIgnoreCase(conflictStrategy);
        DataFormatter formatter = new DataFormatter();

        try (Workbook wb = openWorkbook(inputStream)) {
            Sheet sheet = wb.getSheetAt(0);
            if (sheet == null || sheet.getPhysicalNumberOfRows() == 0) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "Excel 文件内容为空");
            }

            Row headerRow = sheet.getRow(sheet.getFirstRowNum());
            Map<String, Integer> colMap = resolveColumns(headerRow, formatter, Map.of(
                    "cnName", List.of("中文词根", "中文名", "cn_name", "cnname"),
                    "enAbbr", List.of("英文简称", "简称", "词根简称", "en_abbr", "enabbr"),
                    "enFull", List.of("英文全称", "全称", "en_full", "enfull"),
                    "status", List.of("状态", "status")
            ));

            if (!colMap.containsKey("cnName") || !colMap.containsKey("enAbbr") || !colMap.containsKey("enFull")) {
                throw new DomainException(HttpStatus.BAD_REQUEST,
                        "表头缺少必要列，请至少包含「中文词根」「英文简称」「英文全称」（建议先下载标准模板）");
            }

            int totalRows = 0;
            int created = 0;
            int updated = 0;
            int skipped = 0;
            List<ExcelImportError> errors = new ArrayList<>();
            Set<String> seenAbbrs = new HashSet<>();
            Set<String> seenCnNames = new HashSet<>();
            Set<String> seenEnFulls = new HashSet<>();

            int lastRow = sheet.getLastRowNum();
            for (int r = headerRow.getRowNum() + 1; r <= lastRow; r++) {
                Row row = sheet.getRow(r);
                if (isRowBlank(row, formatter)) continue;

                totalRows++;
                if (totalRows > MAX_IMPORT_ROWS) {
                    throw new DomainException(HttpStatus.BAD_REQUEST, "单次导入最多支持 " + MAX_IMPORT_ROWS + " 行数据");
                }

                int excelRowNo = r + 1;
                String cnName = readCell(row, colMap.get("cnName"), formatter);
                String enAbbrRaw = readCell(row, colMap.get("enAbbr"), formatter);
                String enFull = readCell(row, colMap.get("enFull"), formatter);
                String statusRaw = readCell(row, colMap.get("status"), formatter);
                String identifier = !enAbbrRaw.isEmpty() ? enAbbrRaw : (!cnName.isEmpty() ? cnName : "第" + excelRowNo + "行");

                if (cnName.isEmpty() || enAbbrRaw.isEmpty() || enFull.isEmpty()) {
                    errors.add(new ExcelImportError(excelRowNo, identifier, "中文词根、英文简称、英文全称均为必填项"));
                    continue;
                }
                if (cnName.length() > 128 || enAbbrRaw.length() > 64 || enFull.length() > 128) {
                    errors.add(new ExcelImportError(excelRowNo, identifier, "字段长度超出限制（中文词根/英文全称<=128，英文简称<=64）"));
                    continue;
                }
                String enAbbr = enAbbrRaw.toLowerCase(Locale.ROOT);
                if (!IDENTIFIER_PATTERN.matcher(enAbbr).matches()) {
                    errors.add(new ExcelImportError(excelRowNo, enAbbr, "英文简称仅允许字母开头，且仅包含字母、数字和下划线"));
                    continue;
                }
                String status = normalizeWordRootStatus(statusRaw);
                if (status == null) {
                    errors.add(new ExcelImportError(excelRowNo, enAbbr, "无效的状态值：" + statusRaw + "（可选 PUBLISHED/DRAFT/DEPRECATED）"));
                    continue;
                }
                if (!seenAbbrs.add(enAbbr)) {
                    errors.add(new ExcelImportError(excelRowNo, enAbbr, "Excel 文件内存在重复的英文简称"));
                    continue;
                }
                if (!seenCnNames.add(cnName.toLowerCase(Locale.ROOT))) {
                    errors.add(new ExcelImportError(excelRowNo, enAbbr, "Excel 文件内存在重复的中文词根：" + cnName));
                    continue;
                }
                if (!seenEnFulls.add(enFull.toLowerCase(Locale.ROOT))) {
                    errors.add(new ExcelImportError(excelRowNo, enAbbr, "Excel 文件内存在重复的英文全称：" + enFull));
                    continue;
                }

                try {
                    Optional<WordRoot> existing = wordRootService.findWordRootByAbbr(ctx.tenantId(), enAbbr);
                    if (existing.isPresent()) {
                        if (overwrite) {
                            wordRootService.updateWordRoot(ctx, existing.get().id(), cnName, enFull, status);
                            updated++;
                        } else {
                            skipped++;
                        }
                    } else {
                        wordRootService.createWordRoot(ctx, cnName, enAbbr, enFull, status);
                        created++;
                    }
                } catch (Exception ex) {
                    errors.add(new ExcelImportError(excelRowNo, enAbbr, ex.getMessage() != null ? ex.getMessage() : "导入失败"));
                }
            }

            return new ExcelImportResult(totalRows, created, updated, skipped, errors.size(), errors);
        } catch (DomainException de) {
            throw de;
        } catch (Exception e) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "解析 Excel 文件失败，请确认上传的是有效的 .xlsx/.xls 文件: " + e.getMessage());
        }
    }

    // ==================== Data Element Import ====================

    public ExcelImportResult importDataElements(
            RequestContext ctx,
            InputStream inputStream,
            String conflictStrategy,
            boolean autoPublish
    ) {
        boolean overwrite = "OVERWRITE".equalsIgnoreCase(conflictStrategy);
        DataFormatter formatter = new DataFormatter();

        // Preload tenant reference dictionaries
        List<SubjectAreaRef> subjectAreas = loadSubjectAreaRefs(ctx.tenantId());
        Map<String, Long> saByCode = new HashMap<>();
        Map<String, Long> saByName = new HashMap<>();
        Set<String> ambiguousSaNames = new HashSet<>();
        for (SubjectAreaRef sa : subjectAreas) {
            saByCode.put(sa.code().toLowerCase(Locale.ROOT), sa.id());
            String nameKey = sa.name().toLowerCase(Locale.ROOT);
            if (saByName.containsKey(nameKey)) {
                ambiguousSaNames.add(nameKey);
            } else {
                saByName.put(nameKey, sa.id());
            }
        }

        List<Classification> classifications = wordRootService.listClassifications(ctx.tenantId());
        Map<String, Long> clsByCode = new HashMap<>();
        Map<String, Long> clsByName = new HashMap<>();
        for (Classification c : classifications) {
            clsByCode.put(c.code().toLowerCase(Locale.ROOT), c.id());
            clsByName.putIfAbsent(c.name().toLowerCase(Locale.ROOT), c.id());
        }

        List<CodeSetSummary> codeSets = codeSetService.listCodeSets(ctx.tenantId());
        Map<String, CodeSetSummary> csByCode = new HashMap<>();
        Map<String, CodeSetSummary> csByName = new HashMap<>();
        for (CodeSetSummary cs : codeSets) {
            csByCode.put(cs.code().toLowerCase(Locale.ROOT), cs);
            csByName.putIfAbsent(cs.name().toLowerCase(Locale.ROOT), cs);
        }

        try (Workbook wb = openWorkbook(inputStream)) {
            Sheet sheet = wb.getSheetAt(0);
            if (sheet == null || sheet.getPhysicalNumberOfRows() == 0) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "Excel 文件内容为空");
            }

            Row headerRow = sheet.getRow(sheet.getFirstRowNum());
            Map<String, Integer> colMap = resolveColumns(headerRow, formatter, Map.ofEntries(
                    Map.entry("code", List.of("标准编码", "数据元编码", "编码", "code")),
                    Map.entry("cnName", List.of("中文名", "中文名称", "数据元名称", "cn_name", "cnname")),
                    Map.entry("enName", List.of("标准英文名", "英文名", "英文名称", "en_name", "enname")),
                    Map.entry("logicalType", List.of("逻辑类型", "数据类型", "类型", "logical_type", "logicaltype")),
                    Map.entry("lengthVal", List.of("长度/精度", "长度", "精度", "length_val", "length")),
                    Map.entry("scaleVal", List.of("小数位", "标度", "scale_val", "scale")),
                    Map.entry("nullableDefault", List.of("默认可空", "可空", "是否可空", "nullable_default", "nullable")),
                    Map.entry("defaultValue", List.of("默认值", "default_value", "defaultvalue")),
                    Map.entry("subjectArea", List.of("主题域编码", "所属主题域", "主题域", "subject_area_code", "subject_area")),
                    Map.entry("classification", List.of("安全分类编码", "安全分类分级", "分类编码", "分类分级", "classification_code", "classification")),
                    Map.entry("codeSet", List.of("码表编码", "关联码表", "码表", "code_set_code", "codeset")),
                    Map.entry("changeSummary", List.of("变更说明", "备注", "说明", "change_summary"))
            ));

            if (!colMap.containsKey("code") || !colMap.containsKey("cnName") || !colMap.containsKey("logicalType")) {
                throw new DomainException(HttpStatus.BAD_REQUEST,
                        "表头缺少必要列，请至少包含「标准编码」「中文名」「逻辑类型」（建议先下载标准模板）");
            }

            int totalRows = 0;
            int created = 0;
            int updated = 0;
            int skipped = 0;
            List<ExcelImportError> errors = new ArrayList<>();
            Set<String> seenCodes = new HashSet<>();
            Set<String> seenDeCnNames = new HashSet<>();
            Set<String> seenDeEnNames = new HashSet<>();

            int lastRow = sheet.getLastRowNum();
            for (int r = headerRow.getRowNum() + 1; r <= lastRow; r++) {
                Row row = sheet.getRow(r);
                if (isRowBlank(row, formatter)) continue;

                totalRows++;
                if (totalRows > MAX_IMPORT_ROWS) {
                    throw new DomainException(HttpStatus.BAD_REQUEST, "单次导入最多支持 " + MAX_IMPORT_ROWS + " 行数据");
                }

                int excelRowNo = r + 1;
                String code = readCell(row, colMap.get("code"), formatter);
                String cnName = readCell(row, colMap.get("cnName"), formatter);
                String enName = readCell(row, colMap.get("enName"), formatter);
                String logicalTypeRaw = readCell(row, colMap.get("logicalType"), formatter);
                String lengthRaw = readCell(row, colMap.get("lengthVal"), formatter);
                String scaleRaw = readCell(row, colMap.get("scaleVal"), formatter);
                String nullableRaw = readCell(row, colMap.get("nullableDefault"), formatter);
                String defaultValue = readCell(row, colMap.get("defaultValue"), formatter);
                String subjectAreaRef = readCell(row, colMap.get("subjectArea"), formatter);
                String classificationRef = readCell(row, colMap.get("classification"), formatter);
                String codeSetRef = readCell(row, colMap.get("codeSet"), formatter);
                String changeSummary = readCell(row, colMap.get("changeSummary"), formatter);

                String identifier = !code.isEmpty() ? code : (!cnName.isEmpty() ? cnName : "第" + excelRowNo + "行");

                if (code.isEmpty() || cnName.isEmpty() || logicalTypeRaw.isEmpty()) {
                    errors.add(new ExcelImportError(excelRowNo, identifier, "标准编码、中文名、逻辑类型均为必填项"));
                    continue;
                }
                if (code.length() > 64 || cnName.length() > 128) {
                    errors.add(new ExcelImportError(excelRowNo, code, "字段长度超出限制（标准编码<=64，中文名<=128）"));
                    continue;
                }
                if (!seenCodes.add(code.toLowerCase(Locale.ROOT))) {
                    errors.add(new ExcelImportError(excelRowNo, code, "Excel 文件内存在重复的标准编码"));
                    continue;
                }

                // Auto-translate enName via Word Roots if left blank (prefer full name for Data Elements)
                if (enName.isEmpty()) {
                    TranslationResult tr = wordRootService.translatePhrase(ctx.tenantId(), cnName);
                    String preferred = (tr.enFullName() != null && !tr.enFullName().isBlank()) ? tr.enFullName() : tr.enName();
                    if (preferred != null && !preferred.isBlank() && tr.unmatchedSegments().isEmpty()) {
                        enName = preferred;
                    } else {
                        errors.add(new ExcelImportError(excelRowNo, code,
                                "标准英文名为空且词根库未能完整翻译「" + cnName + "」，请手动填写标准英文名"));
                        continue;
                    }
                }
                if (enName.length() > 128 || !IDENTIFIER_PATTERN.matcher(enName).matches()) {
                    errors.add(new ExcelImportError(excelRowNo, code, "标准英文名格式无效：" + enName + "（需字母开头，仅含字母/数字/下划线）"));
                    continue;
                }
                if (!seenDeCnNames.add(cnName.toLowerCase(Locale.ROOT))) {
                    errors.add(new ExcelImportError(excelRowNo, code, "Excel 文件内存在重复的中文名：" + cnName));
                    continue;
                }
                if (!seenDeEnNames.add(enName.toLowerCase(Locale.ROOT))) {
                    errors.add(new ExcelImportError(excelRowNo, code, "Excel 文件内存在重复的标准英文名：" + enName));
                    continue;
                }

                String logicalType = logicalTypeRaw.toUpperCase(Locale.ROOT);
                if (!VALID_LOGICAL_TYPES.contains(logicalType)) {
                    errors.add(new ExcelImportError(excelRowNo, code, "不支持的逻辑类型：" + logicalTypeRaw));
                    continue;
                }

                Integer lengthVal;
                Integer scaleVal;
                try {
                    lengthVal = parseOptionalInt(lengthRaw, "长度/精度");
                    scaleVal = parseOptionalInt(scaleRaw, "小数位");
                } catch (IllegalArgumentException ex) {
                    errors.add(new ExcelImportError(excelRowNo, code, ex.getMessage()));
                    continue;
                }

                if (lengthVal != null && lengthVal < 0) {
                    errors.add(new ExcelImportError(excelRowNo, code, "长度/精度不能为负数"));
                    continue;
                }
                if ("DECIMAL".equals(logicalType)) {
                    int p = lengthVal == null ? 10 : lengthVal;
                    int s = scaleVal == null ? 0 : scaleVal;
                    if (p <= 0 || s < 0 || s > p) {
                        errors.add(new ExcelImportError(excelRowNo, code, "DECIMAL 精度/小数位无效：(" + p + "," + s + ")"));
                        continue;
                    }
                }

                Boolean nullableDefault = parseOptionalBoolean(nullableRaw, true);
                if (nullableDefault == null) {
                    errors.add(new ExcelImportError(excelRowNo, code, "默认可空格式无效：" + nullableRaw + "（请填 是/否）"));
                    continue;
                }

                // Resolve subjectArea
                Long subjectAreaId = null;
                if (!subjectAreaRef.isEmpty()) {
                    String key = subjectAreaRef.toLowerCase(Locale.ROOT);
                    subjectAreaId = saByCode.get(key);
                    if (subjectAreaId == null) {
                        if (ambiguousSaNames.contains(key)) {
                            errors.add(new ExcelImportError(excelRowNo, code, "主题域名称「" + subjectAreaRef + "」存在重名，请改用主题域编码"));
                            continue;
                        }
                        subjectAreaId = saByName.get(key);
                    }
                    if (subjectAreaId == null) {
                        errors.add(new ExcelImportError(excelRowNo, code, "未找到对应的主题域：" + subjectAreaRef));
                        continue;
                    }
                }

                // Resolve classification
                Long classificationId = null;
                if (!classificationRef.isEmpty()) {
                    String key = classificationRef.toLowerCase(Locale.ROOT);
                    classificationId = clsByCode.getOrDefault(key, clsByName.get(key));
                    if (classificationId == null) {
                        errors.add(new ExcelImportError(excelRowNo, code, "未找到对应的安全分类分级：" + classificationRef));
                        continue;
                    }
                }

                // Resolve codeSet
                Long codeSetId = null;
                Integer codeSetVersion = null;
                if (!codeSetRef.isEmpty()) {
                    String key = codeSetRef.toLowerCase(Locale.ROOT);
                    CodeSetSummary cs = csByCode.getOrDefault(key, csByName.get(key));
                    if (cs == null) {
                        errors.add(new ExcelImportError(excelRowNo, code, "未找到对应的码表：" + codeSetRef));
                        continue;
                    }
                    if (cs.latestVersion() <= 0) {
                        errors.add(new ExcelImportError(excelRowNo, code, "码表「" + cs.code() + "」尚未发布不可变版本，无法关联"));
                        continue;
                    }
                    codeSetId = cs.id();
                    codeSetVersion = cs.latestVersion();
                }

                DataElementDraftCommand cmd = new DataElementDraftCommand(
                        subjectAreaId,
                        cnName,
                        enName.toLowerCase(Locale.ROOT),
                        logicalType,
                        lengthVal,
                        scaleVal,
                        nullableDefault,
                        defaultValue.isEmpty() ? null : defaultValue,
                        codeSetId,
                        codeSetVersion,
                        classificationId,
                        changeSummary.isEmpty() ? "Excel 批量导入" : changeSummary
                );

                try {
                    String outcome = importTransaction.execute(status -> {
                        Optional<Long> existingId = dataElementService.findIdByCode(ctx.tenantId(), code);
                        if (existingId.isPresent()) {
                            if (!overwrite) return "SKIPPED";
                            DataElementDraftView current = dataElementService.getDraft(ctx.tenantId(), existingId.get());
                            dataElementService.saveDraft(ctx, existingId.get(), cmd, current.lockVersion());
                            if (autoPublish) dataElementService.publish(ctx, existingId.get());
                            return "UPDATED";
                        }
                        DataElementDraftView draft = dataElementService.createDataElement(ctx, code, cmd);
                        if (autoPublish) dataElementService.publish(ctx, draft.dataElementId());
                        return "CREATED";
                    });
                    if ("CREATED".equals(outcome)) created++;
                    else if ("UPDATED".equals(outcome)) updated++;
                    else skipped++;
                } catch (Exception ex) {
                    errors.add(new ExcelImportError(excelRowNo, code, ex.getMessage() != null ? ex.getMessage() : "导入失败"));
                }
            }

            return new ExcelImportResult(totalRows, created, updated, skipped, errors.size(), errors);
        } catch (DomainException de) {
            throw de;
        } catch (Exception e) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "解析 Excel 文件失败，请确认上传的是有效的 .xlsx/.xls 文件: " + e.getMessage());
        }
    }

    // ==================== Code Set Import ====================

    private static final class CodeSetGroupBuilder {
        final String code;
        final int firstRowNo;
        String name = "";
        String changeSummary = "";
        final List<CodeSetItemInput> items = new ArrayList<>();
        final Set<String> seenItemCodes = new HashSet<>();
        boolean hasRowError = false;

        CodeSetGroupBuilder(String code, int firstRowNo) {
            this.code = code;
            this.firstRowNo = firstRowNo;
        }
    }

    public ExcelImportResult importCodeSets(
            RequestContext ctx,
            InputStream inputStream,
            String conflictStrategy,
            boolean autoPublish
    ) {
        boolean overwrite = "OVERWRITE".equalsIgnoreCase(conflictStrategy);
        DataFormatter formatter = new DataFormatter();

        try (Workbook wb = openWorkbook(inputStream)) {
            Sheet sheet = wb.getSheetAt(0);
            if (sheet == null || sheet.getPhysicalNumberOfRows() == 0) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "Excel 文件内容为空");
            }

            Row headerRow = sheet.getRow(sheet.getFirstRowNum());
            Map<String, Integer> colMap = resolveColumns(headerRow, formatter, Map.of(
                    "code", List.of("码表编码", "编码", "code_set_code", "code"),
                    "name", List.of("码表名称", "名称", "code_set_name", "name"),
                    "itemCode", List.of("枚举值编码", "代码值", "枚举值", "码值", "item_code", "itemcode"),
                    "itemLabel", List.of("枚举值含义", "业务含义", "枚举含义", "码值名称", "item_label", "itemlabel"),
                    "sortOrder", List.of("排序号", "排序", "sort_order", "sortorder"),
                    "changeSummary", List.of("变更说明", "说明", "备注", "change_summary")
            ));

            if (!colMap.containsKey("code") || !colMap.containsKey("itemCode") || !colMap.containsKey("itemLabel")) {
                throw new DomainException(HttpStatus.BAD_REQUEST,
                        "表头缺少必要列，请至少包含「码表编码」「码表名称」「枚举值编码」「枚举值含义」（建议先下载标准模板）");
            }

            int parsedDataRows = 0;
            List<ExcelImportError> errors = new ArrayList<>();
            Map<String, CodeSetGroupBuilder> groups = new LinkedHashMap<>();

            int lastRow = sheet.getLastRowNum();
            for (int r = headerRow.getRowNum() + 1; r <= lastRow; r++) {
                Row row = sheet.getRow(r);
                if (isRowBlank(row, formatter)) continue;

                parsedDataRows++;
                if (parsedDataRows > MAX_IMPORT_ROWS) {
                    throw new DomainException(HttpStatus.BAD_REQUEST, "单次导入最多支持 " + MAX_IMPORT_ROWS + " 行数据");
                }

                int excelRowNo = r + 1;
                String code = readCell(row, colMap.get("code"), formatter);
                String name = readCell(row, colMap.get("name"), formatter);
                String itemCode = readCell(row, colMap.get("itemCode"), formatter);
                String itemLabel = readCell(row, colMap.get("itemLabel"), formatter);
                String sortRaw = readCell(row, colMap.get("sortOrder"), formatter);
                String summary = readCell(row, colMap.get("changeSummary"), formatter);

                if (code.isEmpty()) {
                    errors.add(new ExcelImportError(excelRowNo, "第" + excelRowNo + "行", "码表编码不能为空"));
                    continue;
                }
                if (code.length() > 64) {
                    errors.add(new ExcelImportError(excelRowNo, code, "码表编码长度不能超过 64 字符"));
                    continue;
                }

                String groupKey = code.toLowerCase(Locale.ROOT);
                CodeSetGroupBuilder group = groups.computeIfAbsent(groupKey, k -> new CodeSetGroupBuilder(code, excelRowNo));

                if (!name.isEmpty()) {
                    if (name.length() > 128) {
                        group.hasRowError = true;
                        errors.add(new ExcelImportError(excelRowNo, code, "码表名称长度不能超过 128 字符"));
                        continue;
                    }
                    if (group.name.isEmpty()) {
                        group.name = name;
                    }
                }
                if (!summary.isEmpty() && group.changeSummary.isEmpty()) {
                    group.changeSummary = summary;
                }

                if (itemCode.isEmpty() || itemLabel.isEmpty()) {
                    group.hasRowError = true;
                    errors.add(new ExcelImportError(excelRowNo, code, "枚举值编码和枚举值含义均为必填项"));
                    continue;
                }
                if (itemCode.length() > 64 || itemLabel.length() > 255) {
                    group.hasRowError = true;
                    errors.add(new ExcelImportError(excelRowNo, code + ":" + itemCode, "枚举值编码(<=64)或含义(<=255)超出长度限制"));
                    continue;
                }
                if (!group.seenItemCodes.add(itemCode)) {
                    group.hasRowError = true;
                    errors.add(new ExcelImportError(excelRowNo, code + ":" + itemCode, "同一码表内存在重复的枚举值编码：" + itemCode));
                    continue;
                }

                Integer sortOrder;
                try {
                    sortOrder = parseOptionalInt(sortRaw, "排序号");
                } catch (IllegalArgumentException ex) {
                    group.hasRowError = true;
                    errors.add(new ExcelImportError(excelRowNo, code + ":" + itemCode, ex.getMessage()));
                    continue;
                }
                group.items.add(new CodeSetItemInput(itemCode, itemLabel, sortOrder != null ? sortOrder : group.items.size() + 1));
            }

            int created = 0;
            int updated = 0;
            int skipped = 0;

            for (CodeSetGroupBuilder group : groups.values()) {
                if (group.hasRowError) {
                    continue;
                }
                if (group.name.isEmpty()) {
                    errors.add(new ExcelImportError(group.firstRowNo, group.code, "码表名称不能为空"));
                    continue;
                }
                if (group.items.isEmpty()) {
                    errors.add(new ExcelImportError(group.firstRowNo, group.code, "码表至少需要包含一个有效枚举项"));
                    continue;
                }

                String finalSummary = group.changeSummary.isEmpty() ? "Excel 批量导入" : group.changeSummary;
                try {
                    String outcome = importTransaction.execute(status -> {
                        Optional<Long> existingId = codeSetService.findIdByCode(ctx.tenantId(), group.code);
                        if (existingId.isPresent()) {
                            if (!overwrite) return "SKIPPED";
                            CodeSetDraftView current = codeSetService.getDraft(ctx.tenantId(), existingId.get());
                            codeSetService.saveDraft(ctx, existingId.get(), group.name, group.items, finalSummary, current.lockVersion());
                            if (autoPublish) codeSetService.publish(ctx, existingId.get());
                            return "UPDATED";
                        }
                        CodeSetDraftView draft = codeSetService.createCodeSet(ctx, group.code, group.name, group.items, finalSummary);
                        if (autoPublish) codeSetService.publish(ctx, draft.codeSetId());
                        return "CREATED";
                    });
                    if ("CREATED".equals(outcome)) created++;
                    else if ("UPDATED".equals(outcome)) updated++;
                    else skipped++;
                } catch (Exception ex) {
                    errors.add(new ExcelImportError(group.firstRowNo, group.code, ex.getMessage() != null ? ex.getMessage() : "导入失败"));
                }
            }

            return new ExcelImportResult(parsedDataRows, created, updated, skipped, errors.size(), errors);
        } catch (DomainException de) {
            throw de;
        } catch (Exception e) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "解析 Excel 文件失败，请确认上传的是有效的 .xlsx/.xls 文件: " + e.getMessage());
        }
    }

    // ==================== Helpers ====================

    private List<SubjectAreaRef> loadSubjectAreaRefs(long tenantId) {
        return subjectAreaQueryService.listOrderedByParent(tenantId);
    }

    private Map<Long, String> buildSubjectAreaPaths(List<SubjectAreaRef> list) {
        Map<Long, SubjectAreaRef> byId = new HashMap<>();
        for (SubjectAreaRef ref : list) byId.put(ref.id(), ref);

        Map<Long, String> paths = new HashMap<>();
        for (SubjectAreaRef ref : list) {
            LinkedList<String> parts = new LinkedList<>();
            Set<Long> visited = new HashSet<>();
            SubjectAreaRef cur = ref;
            while (cur != null && visited.add(cur.id())) {
                parts.addFirst(cur.name());
                cur = cur.parentId() == null ? null : byId.get(cur.parentId());
            }
            paths.put(ref.id(), String.join(" / ", parts));
        }
        return paths;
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
        for (Map.Entry<String, List<String>> entry : aliases.entrySet()) {
            for (String alias : entry.getValue()) {
                aliasToField.put(normalizeHeader(alias), entry.getKey());
            }
        }

        short lastCell = headerRow.getLastCellNum();
        for (int c = 0; c < lastCell; c++) {
            Cell cell = headerRow.getCell(c);
            if (cell == null) continue;
            String normalized = normalizeHeader(formatter.formatCellValue(cell));
            String field = aliasToField.get(normalized);
            if (field != null) {
                result.putIfAbsent(field, c);
            }
        }
        return result;
    }

    private String normalizeHeader(String raw) {
        if (raw == null) return "";
        return raw.replace("*", "").replace("＊", "").replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    private boolean isRowBlank(Row row, DataFormatter formatter) {
        if (row == null) return true;
        short lastCell = row.getLastCellNum();
        for (int c = 0; c < lastCell; c++) {
            Cell cell = row.getCell(c);
            if (cell != null && !formatter.formatCellValue(cell).trim().isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private String readCell(Row row, Integer colIdx, DataFormatter formatter) {
        if (row == null || colIdx == null) return "";
        Cell cell = row.getCell(colIdx);
        if (cell == null) return "";
        return formatter.formatCellValue(cell).trim();
    }

    private String normalizeWordRootStatus(String raw) {
        if (raw == null || raw.isBlank()) return "PUBLISHED";
        String val = raw.trim().toUpperCase(Locale.ROOT);
        if ("已发布".equals(raw.trim())) return "PUBLISHED";
        if ("草稿".equals(raw.trim())) return "DRAFT";
        if ("已废弃".equals(raw.trim()) || "废弃".equals(raw.trim())) return "DEPRECATED";
        return VALID_WORD_ROOT_STATUS.contains(val) ? val : null;
    }

    private Integer parseOptionalInt(String raw, String fieldLabel) {
        if (raw == null || raw.isBlank()) return null;
        try {
            double d = Double.parseDouble(raw);
            if (d != Math.rint(d)) {
                throw new IllegalArgumentException(fieldLabel + "必须为整数：" + raw);
            }
            return (int) d;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(fieldLabel + "格式无效：" + raw);
        }
    }

    private Boolean parseOptionalBoolean(String raw, boolean defaultVal) {
        if (raw == null || raw.isBlank()) return defaultVal;
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (Set.of("是", "y", "yes", "true", "1", "可空").contains(s)) return true;
        if (Set.of("否", "n", "no", "false", "0", "非空", "不可空").contains(s)) return false;
        return null;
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
