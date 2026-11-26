package com.datamodeling.standards.api;

import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.standards.domain.StandardModels.*;
import com.datamodeling.standards.service.CodeSetService;
import com.datamodeling.standards.service.DataElementService;
import com.datamodeling.standards.service.DataElementService.DataElementDraftCommand;
import com.datamodeling.standards.service.StandardExcelImportService;
import com.datamodeling.standards.service.StandardUpgradeService;
import com.datamodeling.standards.service.StandardUpgradeService.BatchUpgradeResult;
import com.datamodeling.standards.service.StandardUpgradeService.ImpactedModelColumn;
import com.datamodeling.standards.service.WordRootAndClassificationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

@RestController
@RequestMapping("/api/v1/standards")
public class StandardsController {

    private static final MediaType XLSX_MEDIA_TYPE =
            MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private final WordRootAndClassificationService rootAndClassService;
    private final CodeSetService codeSetService;
    private final DataElementService dataElementService;
    private final StandardUpgradeService standardUpgradeService;
    private final StandardExcelImportService excelImportService;

    public StandardsController(
            WordRootAndClassificationService rootAndClassService,
            CodeSetService codeSetService,
            DataElementService dataElementService,
            StandardUpgradeService standardUpgradeService,
            StandardExcelImportService excelImportService
    ) {
        this.rootAndClassService = rootAndClassService;
        this.codeSetService = codeSetService;
        this.dataElementService = dataElementService;
        this.standardUpgradeService = standardUpgradeService;
        this.excelImportService = excelImportService;
    }

    // ==================== Word Roots ====================

    public record CreateWordRootReq(@NotBlank String cnName, @NotBlank String enAbbr, @NotBlank String enFull, String status) {}
    public record UpdateStatusReq(@NotBlank String status) {}
    public record TranslateReq(@NotBlank String chinesePhrase) {}

    @GetMapping("/word-roots")
    public List<WordRoot> listWordRoots(HttpServletRequest req, @RequestParam(required = false) String keyword) {
        return rootAndClassService.listWordRoots(RequestContext.from(req).tenantId(), keyword);
    }

    @PostMapping("/word-roots")
    public WordRoot createWordRoot(HttpServletRequest req, @Valid @RequestBody CreateWordRootReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return rootAndClassService.createWordRoot(ctx, body.cnName(), body.enAbbr(), body.enFull(), body.status());
    }

    @PatchMapping("/word-roots/{id}/status")
    public WordRoot updateWordRootStatus(HttpServletRequest req, @PathVariable long id, @Valid @RequestBody UpdateStatusReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return rootAndClassService.updateWordRootStatus(ctx, id, body.status());
    }

    @PostMapping("/word-roots/translate")
    public TranslationResult translatePhrase(HttpServletRequest req, @Valid @RequestBody TranslateReq body) {
        return rootAndClassService.translatePhrase(RequestContext.from(req).tenantId(), body.chinesePhrase());
    }

    @GetMapping("/word-roots/import-template")
    public ResponseEntity<byte[]> downloadWordRootTemplate() {
        byte[] bytes = excelImportService.generateWordRootTemplate();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(XLSX_MEDIA_TYPE);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename("word-roots-import-template.xlsx", StandardCharsets.UTF_8)
                .build());
        return ResponseEntity.ok().headers(headers).body(bytes);
    }

    @PostMapping(value = "/word-roots/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ExcelImportResult importWordRoots(
            HttpServletRequest req,
            @RequestPart("file") MultipartFile file,
            @RequestParam(defaultValue = "SKIP") String conflictStrategy
    ) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        validateExcelFile(file);
        try {
            return excelImportService.importWordRoots(ctx, file.getInputStream(), conflictStrategy);
        } catch (IOException e) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "读取上传文件失败: " + e.getMessage());
        }
    }

    // ==================== Classifications ====================

    public record CreateClassificationReq(Long parentId, @NotBlank String code, @NotBlank String name, @Min(1) @Max(4) int securityLevel) {}

    @GetMapping("/classifications")
    public List<Classification> listClassifications(HttpServletRequest req) {
        return rootAndClassService.listClassifications(RequestContext.from(req).tenantId());
    }

    @PostMapping("/classifications")
    public Classification createClassification(HttpServletRequest req, @Valid @RequestBody CreateClassificationReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return rootAndClassService.createClassification(ctx, body.parentId(), body.code(), body.name(), body.securityLevel());
    }

    // ==================== Code Sets ====================

    public record CreateCodeSetReq(@NotBlank String code, @NotBlank String name, List<CodeSetItemInput> items, String changeSummary) {}
    public record SaveCodeSetDraftReq(@NotBlank String name, List<CodeSetItemInput> items, String changeSummary, @NotNull Integer lockVersion) {}
    public record DeprecateReq(String reason) {}

    @GetMapping("/code-sets")
    public List<CodeSetSummary> listCodeSets(HttpServletRequest req) {
        return codeSetService.listCodeSets(RequestContext.from(req).tenantId());
    }

    @PostMapping("/code-sets")
    public CodeSetDraftView createCodeSet(HttpServletRequest req, @Valid @RequestBody CreateCodeSetReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return codeSetService.createCodeSet(ctx, body.code(), body.name(), body.items(), body.changeSummary());
    }

    @GetMapping("/code-sets/{id}/draft")
    public CodeSetDraftView getCodeSetDraft(HttpServletRequest req, @PathVariable long id) {
        return codeSetService.getDraft(RequestContext.from(req).tenantId(), id);
    }

    @PutMapping("/code-sets/{id}/draft")
    public CodeSetDraftView saveCodeSetDraft(HttpServletRequest req, @PathVariable long id, @Valid @RequestBody SaveCodeSetDraftReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return codeSetService.saveDraft(ctx, id, body.name(), body.items(), body.changeSummary(), body.lockVersion());
    }

    @PostMapping("/code-sets/{id}/publish")
    public CodeSetVersionSnapshot publishCodeSet(HttpServletRequest req, @PathVariable long id) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return codeSetService.publish(ctx, id);
    }

    @GetMapping("/code-sets/{id}/versions")
    public List<CodeSetVersionSnapshot> listCodeSetVersions(HttpServletRequest req, @PathVariable long id) {
        return codeSetService.listVersions(RequestContext.from(req).tenantId(), id);
    }

    @PostMapping("/code-sets/{id}/deprecate")
    public void deprecateCodeSet(HttpServletRequest req, @PathVariable long id, @RequestBody(required = false) DeprecateReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        codeSetService.deprecate(ctx, id, body == null ? null : body.reason());
    }

    @GetMapping("/code-sets/import-template")
    public ResponseEntity<byte[]> downloadCodeSetTemplate() {
        byte[] bytes = excelImportService.generateCodeSetTemplate();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(XLSX_MEDIA_TYPE);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename("code-sets-import-template.xlsx", StandardCharsets.UTF_8)
                .build());
        return ResponseEntity.ok().headers(headers).body(bytes);
    }

    @PostMapping(value = "/code-sets/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ExcelImportResult importCodeSets(
            HttpServletRequest req,
            @RequestPart("file") MultipartFile file,
            @RequestParam(defaultValue = "SKIP") String conflictStrategy,
            @RequestParam(defaultValue = "false") boolean autoPublish
    ) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        validateExcelFile(file);
        try {
            return excelImportService.importCodeSets(ctx, file.getInputStream(), conflictStrategy, autoPublish);
        } catch (IOException e) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "读取上传文件失败: " + e.getMessage());
        }
    }

    // ==================== Data Elements ====================

    public record CreateDataElementReq(
            @NotBlank String code,
            Long subjectAreaId,
            @NotBlank String cnName,
            @NotBlank String enName,
            @NotBlank String logicalType,
            Integer lengthVal,
            Integer scaleVal,
            boolean nullableDefault,
            String defaultValue,
            Long codeSetId,
            Integer codeSetVersion,
            Long classificationId,
            String changeSummary
    ) {}

    public record SaveDataElementDraftReq(
            Long subjectAreaId,
            @NotBlank String cnName,
            @NotBlank String enName,
            @NotBlank String logicalType,
            Integer lengthVal,
            Integer scaleVal,
            boolean nullableDefault,
            String defaultValue,
            Long codeSetId,
            Integer codeSetVersion,
            Long classificationId,
            String changeSummary,
            @NotNull Integer lockVersion
    ) {}

    @GetMapping("/data-elements")
    public List<DataElementSummary> listDataElements(HttpServletRequest req, @RequestParam(required = false) String keyword) {
        return dataElementService.listDataElements(RequestContext.from(req).tenantId(), keyword);
    }

    @PostMapping("/data-elements")
    public DataElementDraftView createDataElement(HttpServletRequest req, @Valid @RequestBody CreateDataElementReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return dataElementService.createDataElement(ctx, body.code(), new DataElementDraftCommand(
                body.subjectAreaId(), body.cnName(), body.enName(), body.logicalType(),
                body.lengthVal(), body.scaleVal(), body.nullableDefault(), body.defaultValue(),
                body.codeSetId(), body.codeSetVersion(), body.classificationId(), body.changeSummary()
        ));
    }

    @GetMapping("/data-elements/{id}/draft")
    public DataElementDraftView getDataElementDraft(HttpServletRequest req, @PathVariable long id) {
        return dataElementService.getDraft(RequestContext.from(req).tenantId(), id);
    }

    @PutMapping("/data-elements/{id}/draft")
    public DataElementDraftView saveDataElementDraft(HttpServletRequest req, @PathVariable long id, @Valid @RequestBody SaveDataElementDraftReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return dataElementService.saveDraft(ctx, id, new DataElementDraftCommand(
                body.subjectAreaId(), body.cnName(), body.enName(), body.logicalType(),
                body.lengthVal(), body.scaleVal(), body.nullableDefault(), body.defaultValue(),
                body.codeSetId(), body.codeSetVersion(), body.classificationId(), body.changeSummary()
        ), body.lockVersion());
    }

    @PostMapping("/data-elements/{id}/publish")
    public DataElementVersionSnapshot publishDataElement(HttpServletRequest req, @PathVariable long id) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return dataElementService.publish(ctx, id);
    }

    @GetMapping("/data-elements/{id}/versions")
    public List<DataElementVersionSnapshot> listDataElementVersions(HttpServletRequest req, @PathVariable long id) {
        return dataElementService.listVersions(RequestContext.from(req).tenantId(), id);
    }

    @PostMapping("/data-elements/{id}/deprecate")
    public void deprecateDataElement(HttpServletRequest req, @PathVariable long id, @RequestBody(required = false) DeprecateReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        dataElementService.deprecate(ctx, id, body == null ? null : body.reason());
    }

    public record BatchUpgradeReq(List<Long> modelTableIds) {}

    @GetMapping("/data-elements/{id}/impact")
    public List<ImpactedModelColumn> analyzeDataElementImpact(HttpServletRequest req, @PathVariable long id) {
        return standardUpgradeService.analyzeImpact(RequestContext.from(req).tenantId(), id);
    }

    @PostMapping("/data-elements/{id}/batch-upgrade")
    public BatchUpgradeResult batchUpgradeDataElement(HttpServletRequest req, @PathVariable long id, @RequestBody BatchUpgradeReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        return standardUpgradeService.batchUpgrade(ctx, id, body.modelTableIds());
    }

    @GetMapping("/data-elements/import-template")
    public ResponseEntity<byte[]> downloadDataElementTemplate(HttpServletRequest req) {
        long tenantId = RequestContext.from(req).tenantId();
        byte[] bytes = excelImportService.generateDataElementTemplate(tenantId);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(XLSX_MEDIA_TYPE);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename("data-elements-import-template.xlsx", StandardCharsets.UTF_8)
                .build());
        return ResponseEntity.ok().headers(headers).body(bytes);
    }

    @PostMapping(value = "/data-elements/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ExcelImportResult importDataElements(
            HttpServletRequest req,
            @RequestPart("file") MultipartFile file,
            @RequestParam(defaultValue = "SKIP") String conflictStrategy,
            @RequestParam(defaultValue = "false") boolean autoPublish
    ) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        validateExcelFile(file);
        try {
            return excelImportService.importDataElements(ctx, file.getInputStream(), conflictStrategy, autoPublish);
        } catch (IOException e) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "读取上传文件失败: " + e.getMessage());
        }
    }

    private void validateExcelFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "请先选择要上传的 Excel 文件");
        }
        String name = file.getOriginalFilename();
        if (name != null) {
            String lower = name.toLowerCase();
            if (!lower.endsWith(".xlsx") && !lower.endsWith(".xls")) {
                throw new DomainException(HttpStatus.BAD_REQUEST, "仅支持 .xlsx 或 .xls 格式的 Excel 文件");
            }
        }
    }
}
