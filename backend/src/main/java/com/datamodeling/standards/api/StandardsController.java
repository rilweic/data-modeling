package com.datamodeling.standards.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonSetter;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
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
import com.datamodeling.standards.service.WordRootCategoryService;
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

@RequiredArgsConstructor
@RestController
@RequestMapping("/api/v1/standards")
public class StandardsController {

    private static final MediaType XLSX_MEDIA_TYPE =
            MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private final WordRootAndClassificationService rootAndClassService;
    private final WordRootCategoryService wordRootCategoryService;
    private final CodeSetService codeSetService;
    private final DataElementService dataElementService;
    private final StandardUpgradeService standardUpgradeService;
    private final StandardExcelImportService excelImportService;

    // ==================== Word Roots ====================

    public record CreateWordRootReq(@NotBlank String cnName, @NotBlank String enAbbr, @NotBlank String enFull, String category, String status) {}
    public record UpdateWordRootReq(@NotBlank String cnName, String enAbbr, @NotBlank String enFull, String category) {}
    public record UpdateStatusReq(@NotBlank String status) {}
    public record UpdateWordRootCategoryAssignmentReq(@NotBlank String category) {}
    public record CreateWordRootCategoryReq(@NotBlank String code, @NotBlank String name, Integer sortOrder) {}
    public record UpdateWordRootCategoryReq(@NotBlank String name, Integer sortOrder) {}
    public record WordRootCategoryOrderReq(@NotNull List<Long> ids) {}
    public record TranslateReq(@NotBlank String chinesePhrase) {}
    public record BatchIdsReq(@NotNull List<Long> ids) {}

    @GetMapping("/word-root-categories")
    public List<WordRootCategory> listWordRootCategories(HttpServletRequest req) {
        return wordRootCategoryService.list(RequestContext.from(req).tenantId());
    }

    @PostMapping("/word-root-categories/defaults")
    public List<WordRootCategory> initializeWordRootCategories(HttpServletRequest req) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return wordRootCategoryService.initializeDefaults(ctx);
    }

    @PutMapping("/word-root-categories/order")
    public void reorderWordRootCategories(HttpServletRequest req, @Valid @RequestBody WordRootCategoryOrderReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        wordRootCategoryService.reorder(ctx, body.ids());
    }

    @PostMapping("/word-root-categories")
    public WordRootCategory createWordRootCategory(HttpServletRequest req, @Valid @RequestBody CreateWordRootCategoryReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return wordRootCategoryService.create(ctx, body.code(), body.name(), body.sortOrder());
    }

    @PutMapping("/word-root-categories/{id}")
    public WordRootCategory updateWordRootCategory(HttpServletRequest req, @PathVariable long id, @Valid @RequestBody UpdateWordRootCategoryReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return wordRootCategoryService.update(ctx, id, body.name(), body.sortOrder());
    }

    @DeleteMapping("/word-root-categories/{id}")
    public void deleteWordRootCategory(HttpServletRequest req, @PathVariable long id,
                                       @RequestParam(required = false) String reassignTo) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        wordRootCategoryService.delete(ctx, id, reassignTo);
    }

    @GetMapping("/word-roots")
    public List<WordRoot> listWordRoots(HttpServletRequest req,
                                        @RequestParam(required = false) String keyword,
                                        @RequestParam(required = false) String category,
                                        @RequestParam(required = false) String status) {
        return rootAndClassService.listWordRoots(RequestContext.from(req).tenantId(), keyword, category, status);
    }

    @GetMapping("/word-roots/page")
    public WordRootPageResult pageWordRoots(HttpServletRequest req,
                                            @RequestParam(required = false) String keyword,
                                            @RequestParam(required = false) String category,
                                            @RequestParam(required = false) String status,
                                            @RequestParam(required = false) Integer page,
                                            @RequestParam(required = false) Integer size) {
        return rootAndClassService.pageWordRoots(
                RequestContext.from(req).tenantId(), keyword, category, status, page, size);
    }

    @PostMapping("/word-roots")
    public WordRoot createWordRoot(HttpServletRequest req, @Valid @RequestBody CreateWordRootReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return rootAndClassService.createWordRoot(ctx, body.cnName(), body.enAbbr(), body.enFull(), body.category(), body.status());
    }

    @PutMapping("/word-roots/{id}")
    public WordRoot updateWordRoot(HttpServletRequest req, @PathVariable long id, @Valid @RequestBody UpdateWordRootReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return rootAndClassService.updateWordRoot(ctx, id, body.cnName(), body.enAbbr(), body.enFull(), body.category(), null);
    }

    @DeleteMapping("/word-roots/{id}")
    public void deleteWordRoot(HttpServletRequest req, @PathVariable long id) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        rootAndClassService.deleteWordRoot(ctx, id);
    }

    @PatchMapping("/word-roots/{id}/status")
    public WordRoot updateWordRootStatus(HttpServletRequest req, @PathVariable long id, @Valid @RequestBody UpdateStatusReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return rootAndClassService.updateWordRootStatus(ctx, id, body.status());
    }

    @PatchMapping("/word-roots/{id}/category")
    public WordRoot updateWordRootCategoryAssignment(HttpServletRequest req, @PathVariable long id,
                                                     @Valid @RequestBody UpdateWordRootCategoryAssignmentReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return rootAndClassService.updateWordRootCategoryAssignment(ctx, id, body.category());
    }

    @PostMapping("/word-roots/batch-publish")
    public BatchStandardPublishResult batchPublishWordRoots(HttpServletRequest req, @Valid @RequestBody BatchIdsReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return rootAndClassService.batchPublishWordRoots(ctx, body.ids());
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

    // ==================== Code Set Categories ====================

    public record CreateCodeSetCategoryReq(Long parentId, @NotBlank String code, @NotBlank String name, Integer sortOrder) {}
    public record UpdateCodeSetCategoryReq(Long parentId, @NotBlank String name, Integer sortOrder) {}

    @GetMapping("/code-set-categories")
    public List<CodeSetCategory> listCodeSetCategories(HttpServletRequest req) {
        return rootAndClassService.listCodeSetCategories(RequestContext.from(req).tenantId());
    }

    @PostMapping("/code-set-categories")
    public CodeSetCategory createCodeSetCategory(HttpServletRequest req, @Valid @RequestBody CreateCodeSetCategoryReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return rootAndClassService.createCodeSetCategory(ctx, body.parentId(), body.code(), body.name(), body.sortOrder());
    }

    @PutMapping("/code-set-categories/{id}")
    public CodeSetCategory updateCodeSetCategory(HttpServletRequest req, @PathVariable long id, @Valid @RequestBody UpdateCodeSetCategoryReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return rootAndClassService.updateCodeSetCategory(ctx, id, body.parentId(), body.name(), body.sortOrder());
    }

    @DeleteMapping("/code-set-categories/{id}")
    public void deleteCodeSetCategory(HttpServletRequest req, @PathVariable long id) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        rootAndClassService.deleteCodeSetCategory(ctx, id);
    }

    // ==================== Code Sets ====================

    public record CreateCodeSetReq(Long categoryId, @NotBlank String code, @NotBlank String name, List<CodeSetItemInput> items, String changeSummary) {}

    @Getter
    @Setter
    public static class SaveCodeSetDraftReq {
        private Long categoryId;
        /** 兼容存量请求：仅当 JSON 中显式出现 categoryId（含 null）时才更新分类，缺省则保留原值。 */
        @JsonIgnore
        private boolean categoryIdSpecified;
        @NotBlank
        private String name;
        private List<CodeSetItemInput> items;
        private String changeSummary;
        @NotNull
        private Integer lockVersion;

        @JsonSetter("categoryId")
        public void setCategoryId(Long categoryId) {
            this.categoryId = categoryId;
            this.categoryIdSpecified = true;
        }
    }

    public record DeprecateReq(String reason) {}

    @GetMapping("/code-sets")
    public List<CodeSetSummary> listCodeSets(HttpServletRequest req) {
        return codeSetService.listCodeSets(RequestContext.from(req).tenantId());
    }

    @PostMapping("/code-sets")
    public CodeSetDraftView createCodeSet(HttpServletRequest req, @Valid @RequestBody CreateCodeSetReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return codeSetService.createCodeSet(ctx, body.categoryId(), body.code(), body.name(), body.items(), body.changeSummary());
    }

    @GetMapping("/code-sets/{id}/draft")
    public CodeSetDraftView getCodeSetDraft(HttpServletRequest req, @PathVariable long id) {
        return codeSetService.getDraft(RequestContext.from(req).tenantId(), id);
    }

    @PutMapping("/code-sets/{id}/draft")
    public CodeSetDraftView saveCodeSetDraft(HttpServletRequest req, @PathVariable long id, @Valid @RequestBody SaveCodeSetDraftReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return codeSetService.saveDraft(ctx, id, body.getCategoryId(), body.isCategoryIdSpecified(),
                body.getName(), body.getItems(), body.getChangeSummary(), body.getLockVersion());
    }

    @PostMapping("/code-sets/{id}/publish")
    public CodeSetVersionSnapshot publishCodeSet(HttpServletRequest req, @PathVariable long id) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return codeSetService.publish(ctx, id);
    }

    @PostMapping("/code-sets/batch-publish")
    public BatchStandardPublishResult batchPublishCodeSets(HttpServletRequest req, @Valid @RequestBody BatchIdsReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return codeSetService.batchPublish(ctx, body.ids());
    }

    @GetMapping("/code-sets/{id}/versions")
    public List<CodeSetVersionSnapshot> listCodeSetVersions(HttpServletRequest req, @PathVariable long id) {
        return codeSetService.listVersions(RequestContext.from(req).tenantId(), id);
    }

    @GetMapping("/code-sets/{id}/references")
    public List<CodeSetReferenceView> listCodeSetReferences(HttpServletRequest req, @PathVariable long id) {
        return codeSetService.listReferencingDataElements(RequestContext.from(req).tenantId(), id);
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

    @PostMapping("/data-elements/batch-publish")
    public BatchStandardPublishResult batchPublishDataElements(HttpServletRequest req, @Valid @RequestBody BatchIdsReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.STANDARD_ADMIN);
        return dataElementService.batchPublish(ctx, body.ids());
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
