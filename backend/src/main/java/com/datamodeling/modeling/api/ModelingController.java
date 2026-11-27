package com.datamodeling.modeling.api;

import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.modeling.service.ModelExcelImportService;
import com.datamodeling.modeling.service.ModelingService;
import com.datamodeling.modeling.service.ModelingService.*;
import com.datamodeling.modeling.service.ReverseAndRelationService;
import com.datamodeling.modeling.service.ReverseAndRelationService.*;
import com.datamodeling.standards.domain.StandardModels.ExcelImportResult;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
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
@RequestMapping("/api/v1/modeling")
public class ModelingController {

    private static final MediaType XLSX_MEDIA_TYPE =
            MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private final ModelingService modelingService;
    private final ReverseAndRelationService reverseAndRelationService;
    private final ModelExcelImportService modelExcelImportService;

    public ModelingController(
            ModelingService modelingService,
            ReverseAndRelationService reverseAndRelationService,
            ModelExcelImportService modelExcelImportService
    ) {
        this.modelingService = modelingService;
        this.reverseAndRelationService = reverseAndRelationService;
        this.modelExcelImportService = modelExcelImportService;
    }

    public record ReverseIngestReq(
            @NotNull Long datasourceId,
            @NotNull Long environmentId,
            @NotBlank String physicalSchema,
            @NotBlank String tableName,
            @NotNull Long layerId,
            Long subjectAreaId,
            @NotBlank String logicalDbName
    ) {}

    public record CreateRelationReq(
            @NotNull Long sourceTableId,
            @NotBlank String sourceColName,
            @NotNull Long targetTableId,
            @NotBlank String targetColName,
            String relationType
    ) {}

    public record CreateModelReq(
            Long subjectAreaId,
            @NotNull Long layerId,
            @NotBlank String logicalDbName,
            @NotBlank String tableName,
            @NotBlank String cnName,
            String tableType,
            String bizDescription,
            String dbComment,
            @NotNull List<ModelColumnInput> columns,
            List<ModelIndexInput> indexes
    ) {}

    public record SaveModelDraftReq(
            Long subjectAreaId,
            @NotNull Long layerId,
            @NotBlank String tableName,
            @NotBlank String cnName,
            @NotBlank String tableType,
            String bizDescription,
            String dbComment,
            @NotNull Integer lockVersion,
            @NotNull List<ModelColumnInput> columns,
            List<ModelIndexInput> indexes
    ) {}

    public record CreateSubjectAreaReq(Long parentId, @NotBlank String code, @NotBlank String name, String ownerId) {}
    public record UpdateSubjectAreaReq(Long parentId, @NotBlank String name, String ownerId) {}
    public record CreateLayerReq(@NotBlank String code, @NotBlank String name, @NotBlank String enforcementLevel, String namingTemplate, boolean requireWordRoot) {}
    public record UpdateLayerReq(@NotBlank String name, @NotBlank String enforcementLevel, String namingTemplate, boolean requireWordRoot) {}

    @GetMapping("/layers")
    public List<LayerView> listLayers(HttpServletRequest req, @RequestParam(required = false) Long workspaceId) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return modelingService.listLayers(ctx.tenantId(), ctx.workspaceId());
    }

    @PostMapping("/layers")
    public LayerView createLayer(HttpServletRequest req, @RequestParam(required = false) Long workspaceId, @Valid @RequestBody CreateLayerReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return modelingService.createLayer(ctx, ctx.workspaceId(), body.code(), body.name(), body.enforcementLevel(), body.namingTemplate(), body.requireWordRoot());
    }

    @PutMapping("/layers/{id}")
    public LayerView updateLayer(HttpServletRequest req, @PathVariable long id, @Valid @RequestBody UpdateLayerReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        return modelingService.updateLayer(ctx, id, body.name(), body.enforcementLevel(), body.namingTemplate(), body.requireWordRoot());
    }

    @GetMapping("/subject-areas")
    public List<SubjectAreaView> listSubjectAreas(HttpServletRequest req, @RequestParam(required = false) Long workspaceId) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return modelingService.listSubjectAreas(ctx.tenantId(), ctx.workspaceId());
    }

    @PostMapping("/subject-areas")
    public SubjectAreaView createSubjectArea(HttpServletRequest req, @RequestParam(required = false) Long workspaceId, @Valid @RequestBody CreateSubjectAreaReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return modelingService.createSubjectArea(ctx, ctx.workspaceId(), body.parentId(), body.code(), body.name(), body.ownerId());
    }

    @PutMapping("/subject-areas/{id}")
    public SubjectAreaView updateSubjectArea(HttpServletRequest req, @RequestParam(required = false) Long workspaceId, @PathVariable long id, @Valid @RequestBody UpdateSubjectAreaReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return modelingService.updateSubjectArea(ctx, ctx.workspaceId(), id, body.parentId(), body.name(), body.ownerId());
    }

    @DeleteMapping("/subject-areas/{id}")
    public void deleteSubjectArea(HttpServletRequest req, @PathVariable long id) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN);
        modelingService.deleteSubjectArea(ctx, id);
    }

    @GetMapping("/tables")
    public List<ModelTableSummary> listTables(HttpServletRequest req, @RequestParam(required = false) Long workspaceId) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return modelingService.listModelTables(ctx.tenantId(), ctx.workspaceId());
    }

    @PostMapping("/tables")
    public ModelDraftView createTable(HttpServletRequest req,
                                      @RequestParam(required = false) Long workspaceId,
                                      @Valid @RequestBody CreateModelReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return modelingService.createModelTable(ctx, ctx.workspaceId(),
                body.subjectAreaId(), body.layerId(), body.logicalDbName(), body.tableName(), body.cnName(),
                body.tableType(), body.bizDescription(), body.dbComment(), body.columns(),
                body.indexes() == null ? List.of() : body.indexes());
    }

    @GetMapping("/tables/{id}/draft")
    public ModelDraftView getDraft(HttpServletRequest req, @PathVariable long id) {
        RequestContext ctx = RequestContext.from(req);
        return modelingService.getDraft(ctx.tenantId(), ctx.workspaceId(), id);
    }

    @PutMapping("/tables/{id}/draft")
    public ModelDraftView saveDraft(HttpServletRequest req, @PathVariable long id, @Valid @RequestBody SaveModelDraftReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        return modelingService.saveDraft(ctx, id, body.subjectAreaId(), body.layerId(),
                body.tableName(), body.cnName(), body.tableType(), body.bizDescription(), body.dbComment(),
                body.lockVersion(), body.columns(),
                body.indexes() == null ? List.of() : body.indexes());
    }

    @PostMapping("/tables/{id}/publish")
    public ModelVersionSnapshot publishVersion(HttpServletRequest req, @PathVariable long id) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        return modelingService.publishVersion(ctx, id);
    }

    @GetMapping("/tables/{id}/versions")
    public List<ModelVersionSnapshot> listVersions(HttpServletRequest req, @PathVariable long id) {
        RequestContext ctx = RequestContext.from(req);
        return modelingService.listVersions(ctx.tenantId(), ctx.workspaceId(), id);
    }

    @GetMapping("/tables/{id}/ddl")
    public DdlPreviewView previewDdl(HttpServletRequest req,
                                     @PathVariable long id,
                                     @RequestParam(required = false) Integer versionNo) {
        RequestContext ctx = RequestContext.from(req);
        return modelingService.previewCreateDdl(ctx.tenantId(), ctx.workspaceId(), id, versionNo);
    }

    @GetMapping("/tables/import-template")
    public ResponseEntity<byte[]> downloadModelTemplate(
            HttpServletRequest req,
            @RequestParam(required = false) Long workspaceId
    ) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        byte[] bytes = modelExcelImportService.generateModelTemplate(ctx.tenantId(), ctx.workspaceId());
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(XLSX_MEDIA_TYPE);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename("models-import-template.xlsx", StandardCharsets.UTF_8)
                .build());
        return ResponseEntity.ok().headers(headers).body(bytes);
    }

    @PostMapping(value = "/tables/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ExcelImportResult importModels(
            HttpServletRequest req,
            @RequestParam(required = false) Long workspaceId,
            @RequestPart("file") MultipartFile file,
            @RequestParam(defaultValue = "SKIP") String conflictStrategy,
            @RequestParam(defaultValue = "false") boolean autoPublish,
            @RequestParam(required = false) Long defaultSubjectAreaId
    ) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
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
        try {
            return modelExcelImportService.importModels(
                    ctx, ctx.workspaceId(), file.getInputStream(), conflictStrategy, autoPublish, defaultSubjectAreaId);
        } catch (IOException e) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "读取上传文件失败: " + e.getMessage());
        }
    }

    @GetMapping("/reverse/tables")
    public List<CandidateTableView> listReverseTables(HttpServletRequest req,
                                                      @RequestParam long datasourceId,
                                                      @RequestParam String physicalSchema) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        return reverseAndRelationService.listCandidateTables(ctx.tenantId(), ctx.workspaceId(), datasourceId, physicalSchema);
    }

    @PostMapping("/reverse/ingest")
    public ReverseIngestResult reverseIngest(HttpServletRequest req,
                                             @RequestParam(required = false) Long workspaceId,
                                             @Valid @RequestBody ReverseIngestReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return reverseAndRelationService.reverseIngestTable(ctx, ctx.workspaceId(),
                body.datasourceId(), body.environmentId(), body.physicalSchema(), body.tableName(),
                body.layerId(), body.subjectAreaId(), body.logicalDbName());
    }

    @GetMapping("/relations")
    public List<TableRelationView> listRelations(HttpServletRequest req, @RequestParam(required = false) Long workspaceId) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return reverseAndRelationService.listRelations(ctx.tenantId(), ctx.workspaceId());
    }

    @PostMapping("/relations")
    public TableRelationView createRelation(HttpServletRequest req,
                                            @RequestParam(required = false) Long workspaceId,
                                            @Valid @RequestBody CreateRelationReq body) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        RoleGuard.requireMatchingWorkspace(ctx, workspaceId);
        return reverseAndRelationService.createRelation(ctx, ctx.workspaceId(),
                body.sourceTableId(), body.sourceColName(), body.targetTableId(), body.targetColName(), body.relationType());
    }

    @DeleteMapping("/relations/{id}")
    public void deleteRelation(HttpServletRequest req, @PathVariable long id) {
        RequestContext ctx = RequestContext.from(req);
        RoleGuard.requireAny(ctx, RoleGuard.TENANT_ADMIN, RoleGuard.WORKSPACE_ADMIN, RoleGuard.DW_DEVELOPER);
        reverseAndRelationService.deleteRelation(ctx.tenantId(), ctx.workspaceId(), id);
    }
}
