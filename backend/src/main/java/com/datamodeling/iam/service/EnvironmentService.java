package com.datamodeling.iam.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.common.SecretCipher;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector.ProbeResult;
import com.datamodeling.engine.spi.EngineDialect.CaseSensitivityMode;
import com.datamodeling.iam.mapper.EnvDatasourceMapper;
import com.datamodeling.iam.mapper.EnvDatasourceMapper.DatasourceSecretRow;
import com.datamodeling.iam.mapper.EnvDbMappingMapper;
import com.datamodeling.iam.mapper.EnvEnvironmentMapper;
import com.datamodeling.iam.mapper.EnvPhysicalInstanceMapper;
import com.datamodeling.iam.mapper.IamWorkspaceMapper;
import com.datamodeling.iam.model.entity.EnvDatasourceEntity;
import com.datamodeling.iam.model.entity.EnvDbMappingEntity;
import com.datamodeling.iam.model.entity.EnvEnvironmentEntity;
import com.datamodeling.iam.model.entity.EnvPhysicalInstanceEntity;
import com.datamodeling.iam.model.entity.IamWorkspaceEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;

@Service
public class EnvironmentService {

    private final IamWorkspaceMapper workspaceMapper;
    private final EnvPhysicalInstanceMapper physicalInstanceMapper;
    private final EnvDatasourceMapper datasourceMapper;
    private final EnvEnvironmentMapper environmentMapper;
    private final EnvDbMappingMapper dbMappingMapper;
    private final SecretCipher secretCipher;
    private final Mysql8JdbcIntrospector introspector;
    private final AuditAndOutboxWriter auditWriter;
    private final ObjectMapper objectMapper;

    public EnvironmentService(
            IamWorkspaceMapper workspaceMapper,
            EnvPhysicalInstanceMapper physicalInstanceMapper,
            EnvDatasourceMapper datasourceMapper,
            EnvEnvironmentMapper environmentMapper,
            EnvDbMappingMapper dbMappingMapper,
            SecretCipher secretCipher,
            Mysql8JdbcIntrospector introspector,
            AuditAndOutboxWriter auditWriter,
            ObjectMapper objectMapper
    ) {
        this.workspaceMapper = workspaceMapper;
        this.physicalInstanceMapper = physicalInstanceMapper;
        this.datasourceMapper = datasourceMapper;
        this.environmentMapper = environmentMapper;
        this.dbMappingMapper = dbMappingMapper;
        this.secretCipher = secretCipher;
        this.introspector = introspector;
        this.auditWriter = auditWriter;
        this.objectMapper = objectMapper;
    }

    public record DatasourceView(
            long id,
            long workspaceId,
            long physicalInstanceId,
            String engineType,
            String instanceKey,
            String caseSensitivityMode,
            String name,
            String host,
            int port,
            String username
    ) {}

    public record DatasourceWithSecret(
            long id,
            long physicalInstanceId,
            String engineType,
            CaseSensitivityMode caseSensitivityMode,
            String host,
            int port,
            String username,
            String password
    ) {}

    public static final String MODE_DIRECT = "DIRECT";
    public static final String MODE_CONTROLLED_EXPORT_ONLY = "CONTROLLED_EXPORT_ONLY";
    public static final String MODE_CONTROLLED_ALLOW_SAFE_DIRECT = "CONTROLLED_ALLOW_SAFE_DIRECT";

    public record EnvironmentView(
            long id,
            long workspaceId,
            String envCode,
            String envName,
            int sortOrder,
            String controlMode,
            String highRiskPolicy,
            String description
    ) {}

    public record DbMappingView(
            long id,
            long environmentId,
            String envCode,
            String engineType,
            String logicalDbName,
            long datasourceId,
            String datasourceName,
            String physicalSchema,
            int mappingVersion
    ) {}

    public record ApprovalConfigView(
            boolean requirePublishApproval,
            boolean requireApprovalForControlled,
            boolean requireApprovalForProd,
            boolean requireStandardApproval
    ) {}

    public String findWorkspaceApprovalConfig(long tenantId, long workspaceId) {
        IamWorkspaceEntity ws = workspaceMapper.selectOne(Wrappers.<IamWorkspaceEntity>lambdaQuery()
                .select(IamWorkspaceEntity::getApprovalConfigJson)
                .eq(IamWorkspaceEntity::getTenantId, tenantId)
                .eq(IamWorkspaceEntity::getId, workspaceId)
                .last("LIMIT 1"));
        return ws == null ? null : ws.getApprovalConfigJson();
    }

    public ApprovalConfigView getApprovalConfig(long tenantId, long workspaceId) {
        String raw = findWorkspaceApprovalConfig(tenantId, workspaceId);
        if (raw == null || raw.isBlank()) {
            return new ApprovalConfigView(false, false, false, false);
        }
        try {
            var node = objectMapper.readTree(raw);
            return new ApprovalConfigView(
                    node.path("requirePublishApproval").asBoolean(false),
                    node.path("requireApprovalForControlled").asBoolean(false),
                    node.path("requireApprovalForProd").asBoolean(false),
                    node.path("requireStandardApproval").asBoolean(false)
            );
        } catch (Exception e) {
            // Fail closed on malformed JSON
            return new ApprovalConfigView(true, true, true, true);
        }
    }

    @Transactional
    public ApprovalConfigView updateApprovalConfig(RequestContext ctx, long workspaceId, ApprovalConfigView config) {
        ApprovalConfigView before = getApprovalConfig(ctx.tenantId(), workspaceId);
        String json;
        try {
            json = objectMapper.writeValueAsString(config);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize approval config", e);
        }
        int updated = workspaceMapper.update(null, Wrappers.<IamWorkspaceEntity>lambdaUpdate()
                .set(IamWorkspaceEntity::getApprovalConfigJson, json)
                .set(IamWorkspaceEntity::getUpdatedBy, ctx.actorId())
                .eq(IamWorkspaceEntity::getTenantId, ctx.tenantId())
                .eq(IamWorkspaceEntity::getId, workspaceId));
        if (updated == 0) {
            throw new DomainException(HttpStatus.NOT_FOUND, "工作空间不存在: " + workspaceId);
        }
        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "UPDATE_APPROVAL_CONFIG",
                "WORKSPACE", String.valueOf(workspaceId), before, config, null);
        return getApprovalConfig(ctx.tenantId(), workspaceId);
    }

    public List<EnvironmentView> listEnvironments(long tenantId, long workspaceId) {
        return environmentMapper.selectList(Wrappers.<EnvEnvironmentEntity>lambdaQuery()
                .eq(EnvEnvironmentEntity::getTenantId, tenantId)
                .eq(EnvEnvironmentEntity::getWorkspaceId, workspaceId)
                .orderByAsc(EnvEnvironmentEntity::getSortOrder)
                .orderByAsc(EnvEnvironmentEntity::getId))
                .stream()
                .map(this::toEnvironmentView)
                .toList();
    }

    public EnvironmentView getEnvironment(long tenantId, long environmentId) {
        EnvEnvironmentEntity e = environmentMapper.selectOne(Wrappers.<EnvEnvironmentEntity>lambdaQuery()
                .eq(EnvEnvironmentEntity::getTenantId, tenantId)
                .eq(EnvEnvironmentEntity::getId, environmentId)
                .last("LIMIT 1"));
        if (e == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "逻辑环境不存在: " + environmentId);
        }
        return toEnvironmentView(e);
    }

    public EnvironmentView getEnvironment(long tenantId, long workspaceId, long environmentId) {
        EnvEnvironmentEntity e = environmentMapper.selectOne(Wrappers.<EnvEnvironmentEntity>lambdaQuery()
                .eq(EnvEnvironmentEntity::getTenantId, tenantId)
                .eq(EnvEnvironmentEntity::getWorkspaceId, workspaceId)
                .eq(EnvEnvironmentEntity::getId, environmentId)
                .last("LIMIT 1"));
        if (e == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "逻辑环境不存在或不属于当前工作空间: " + environmentId);
        }
        return toEnvironmentView(e);
    }

    @Transactional
    public EnvironmentView createEnvironment(RequestContext ctx, long workspaceId, String envCode, String envName,
                                             int sortOrder, String controlMode, String description) {
        String normCode = envCode.trim().toUpperCase(Locale.ROOT);
        if (!normCode.matches("^[A-Z][A-Z0-9_]{1,30}$")) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "环境编码须以大写字母开头，仅含大写字母、数字或下划线（如 DEV / TEST / UAT / PROD）");
        }
        String normMode = normalizeControlMode(controlMode);
        String highRiskPolicy = deriveHighRiskPolicy(normMode);
        String displayName = (envName == null || envName.isBlank()) ? normCode : envName.trim();

        Long dup = environmentMapper.selectCount(Wrappers.<EnvEnvironmentEntity>lambdaQuery()
                .eq(EnvEnvironmentEntity::getTenantId, ctx.tenantId())
                .eq(EnvEnvironmentEntity::getWorkspaceId, workspaceId)
                .eq(EnvEnvironmentEntity::getEnvCode, normCode));
        if (dup != null && dup > 0L) {
            throw new DomainException(HttpStatus.CONFLICT, "环境编码 [" + normCode + "] 已存在");
        }

        EnvEnvironmentEntity entity = new EnvEnvironmentEntity();
        entity.setTenantId(ctx.tenantId());
        entity.setWorkspaceId(workspaceId);
        entity.setEnvCode(normCode);
        entity.setEnvName(displayName);
        entity.setSortOrder(sortOrder);
        entity.setControlMode(normMode);
        entity.setHighRiskPolicy(highRiskPolicy);
        entity.setDescription(description == null ? null : description.trim());
        entity.setCreatedBy(ctx.actorId());
        entity.setUpdatedBy(ctx.actorId());
        environmentMapper.insert(entity);

        long envId = entity.getId();
        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "CREATE_ENVIRONMENT",
                "ENVIRONMENT", String.valueOf(envId), null, normCode + " (" + normMode + ")", null);
        return getEnvironment(ctx.tenantId(), envId);
    }

    @Transactional
    public EnvironmentView updateEnvironment(RequestContext ctx, long workspaceId, long envId, String envName,
                                             int sortOrder, String controlMode, String description) {
        EnvironmentView before = getEnvironment(ctx.tenantId(), envId);
        if (before.workspaceId() != workspaceId) {
            throw new DomainException(HttpStatus.NOT_FOUND, "逻辑环境不属于当前工作空间: " + envId);
        }
        String normMode = normalizeControlMode(controlMode);
        String highRiskPolicy = deriveHighRiskPolicy(normMode);
        String displayName = (envName == null || envName.isBlank()) ? before.envCode() : envName.trim();

        int updated = environmentMapper.update(null, Wrappers.<EnvEnvironmentEntity>lambdaUpdate()
                .set(EnvEnvironmentEntity::getEnvName, displayName)
                .set(EnvEnvironmentEntity::getSortOrder, sortOrder)
                .set(EnvEnvironmentEntity::getControlMode, normMode)
                .set(EnvEnvironmentEntity::getHighRiskPolicy, highRiskPolicy)
                .set(EnvEnvironmentEntity::getDescription, description == null ? null : description.trim())
                .set(EnvEnvironmentEntity::getUpdatedBy, ctx.actorId())
                .eq(EnvEnvironmentEntity::getTenantId, ctx.tenantId())
                .eq(EnvEnvironmentEntity::getWorkspaceId, workspaceId)
                .eq(EnvEnvironmentEntity::getId, envId));
        if (updated == 0) {
            throw new DomainException(HttpStatus.NOT_FOUND, "逻辑环境不存在或不属于当前工作空间: " + envId);
        }

        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "UPDATE_ENVIRONMENT",
                "ENVIRONMENT", String.valueOf(envId), before.controlMode(), normMode, null);
        return getEnvironment(ctx.tenantId(), envId);
    }

    private String normalizeControlMode(String mode) {
        if (mode == null || mode.isBlank()) return MODE_DIRECT;
        String m = mode.trim().toUpperCase(Locale.ROOT);
        if (!MODE_DIRECT.equals(m) && !MODE_CONTROLLED_EXPORT_ONLY.equals(m) && !MODE_CONTROLLED_ALLOW_SAFE_DIRECT.equals(m)) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "无效的环境管控模式: " + mode);
        }
        return m;
    }

    private String deriveHighRiskPolicy(String controlMode) {
        return MODE_DIRECT.equals(controlMode) ? "CONFIRM_AND_EXEC" : "BLOCK_EXPORT_ONLY";
    }

    public List<DatasourceView> listDatasources(long tenantId, long workspaceId) {
        return datasourceMapper.listDatasourceViews(tenantId, workspaceId).stream()
                .map(r -> new DatasourceView(
                        r.getId(), r.getWorkspaceId(), r.getPhysicalInstanceId(), r.getEngineType(),
                        r.getInstanceKey(), r.getCaseSensitivityMode(), r.getName(),
                        r.getHost(), r.getPort(), r.getUsername()))
                .toList();
    }

    public ProbeResult testMysqlConnection(String host, int port, String username, String password) {
        return introspector.probeConnection(host.trim(), port, username.trim(), password == null ? "" : password);
    }

    @Transactional
    public DatasourceView createMysqlDatasource(RequestContext ctx, long workspaceId, String name,
                                                String host, int port, String username, String password) {
        String normHost = host.trim().toLowerCase(Locale.ROOT);
        String instanceKey = normHost + ":" + port;

        ProbeResult probe = introspector.probeConnection(normHost, port, username.trim(), password == null ? "" : password);
        String caseMode = probe.success() ? probe.caseSensitivityMode().name() : CaseSensitivityMode.CASE_SENSITIVE.name();

        Long instanceId = findOrCreatePhysicalInstance(ctx, "MYSQL", instanceKey, normHost + ":" + port, caseMode);

        String encrypted = secretCipher.encrypt(password == null ? "" : password);
        EnvDatasourceEntity entity = new EnvDatasourceEntity();
        entity.setTenantId(ctx.tenantId());
        entity.setWorkspaceId(workspaceId);
        entity.setPhysicalInstanceId(instanceId);
        entity.setName(name.trim());
        entity.setHost(normHost);
        entity.setPort(port);
        entity.setUsername(username.trim());
        entity.setEncryptedSecret(encrypted);
        entity.setKeyVersion(secretCipher.keyVersion());
        entity.setCreatedBy(ctx.actorId());
        entity.setUpdatedBy(ctx.actorId());
        datasourceMapper.insert(entity);

        long dsId = entity.getId();
        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "CREATE_DATASOURCE",
                "DATASOURCE", String.valueOf(dsId), null, name.trim() + " (" + instanceKey + ")", null);
        return listDatasources(ctx.tenantId(), workspaceId).stream()
                .filter(d -> d.id() == dsId).findFirst().orElseThrow();
    }

    public DatasourceWithSecret loadDatasourceSecret(long tenantId, long datasourceId) {
        return loadDatasourceSecret(tenantId, RoleGuard.DEFAULT_WORKSPACE_ID, datasourceId);
    }

    public DatasourceWithSecret loadDatasourceSecret(long tenantId, long workspaceId, long datasourceId) {
        DatasourceSecretRow row = datasourceMapper.selectDatasourceSecret(tenantId, workspaceId, datasourceId);
        if (row == null) {
            throw new DomainException(HttpStatus.NOT_FOUND, "数据源不存在或不属于当前工作空间: " + datasourceId);
        }
        return new DatasourceWithSecret(
                row.getId(),
                row.getPhysicalInstanceId(),
                row.getEngineType(),
                CaseSensitivityMode.valueOf(row.getCaseSensitivityMode()),
                row.getHost(),
                row.getPort(),
                row.getUsername(),
                secretCipher.decrypt(row.getEncryptedSecret())
        );
    }

    /**
     * Locks the env_db_mapping row (FOR UPDATE) inside the caller's transaction and verifies
     * that mapping_version matches expectedMappingVersion, preventing concurrent mapping drift.
     */
    public boolean lockAndVerifyMappingVersion(
            long tenantId, long environmentId, String engineType, String logicalDbName, int expectedMappingVersion
    ) {
        Integer currentVer = dbMappingMapper.selectMappingVersionForUpdate(
                tenantId, environmentId, engineType, logicalDbName);
        return currentVer != null && currentVer == expectedMappingVersion;
    }

    public List<DbMappingView> listDbMappings(long tenantId, long workspaceId) {
        return dbMappingMapper.listDbMappingViews(tenantId, workspaceId).stream()
                .map(r -> new DbMappingView(
                        r.getId(), r.getEnvironmentId(), r.getEnvCode(), r.getEngineType(),
                        r.getLogicalDbName(), r.getDatasourceId(), r.getDatasourceName(),
                        r.getPhysicalSchema(), r.getMappingVersion()))
                .toList();
    }

    @Transactional
    public DbMappingView upsertDbMapping(RequestContext ctx, long workspaceId, long environmentId,
                                         String engineType, String logicalDbName, long datasourceId, String physicalSchema) {
        Long envOk = environmentMapper.selectCount(Wrappers.<EnvEnvironmentEntity>lambdaQuery()
                .eq(EnvEnvironmentEntity::getTenantId, ctx.tenantId())
                .eq(EnvEnvironmentEntity::getWorkspaceId, workspaceId)
                .eq(EnvEnvironmentEntity::getId, environmentId));
        if (envOk == null || envOk == 0L) {
            throw new DomainException(HttpStatus.NOT_FOUND, "逻辑环境不存在或不属于当前工作空间: " + environmentId);
        }
        Long dsOk = datasourceMapper.selectCount(Wrappers.<EnvDatasourceEntity>lambdaQuery()
                .eq(EnvDatasourceEntity::getTenantId, ctx.tenantId())
                .eq(EnvDatasourceEntity::getWorkspaceId, workspaceId)
                .eq(EnvDatasourceEntity::getId, datasourceId));
        if (dsOk == null || dsOk == 0L) {
            throw new DomainException(HttpStatus.NOT_FOUND, "数据源不存在或不属于当前工作空间: " + datasourceId);
        }

        EnvDbMappingEntity existing = dbMappingMapper.selectOne(Wrappers.<EnvDbMappingEntity>lambdaQuery()
                .select(EnvDbMappingEntity::getId)
                .eq(EnvDbMappingEntity::getTenantId, ctx.tenantId())
                .eq(EnvDbMappingEntity::getEnvironmentId, environmentId)
                .eq(EnvDbMappingEntity::getEngineType, engineType)
                .eq(EnvDbMappingEntity::getLogicalDbName, logicalDbName.trim())
                .last("LIMIT 1"));

        if (existing == null) {
            EnvDbMappingEntity entity = new EnvDbMappingEntity();
            entity.setTenantId(ctx.tenantId());
            entity.setWorkspaceId(workspaceId);
            entity.setEnvironmentId(environmentId);
            entity.setEngineType(engineType);
            entity.setLogicalDbName(logicalDbName.trim());
            entity.setDatasourceId(datasourceId);
            entity.setPhysicalSchema(physicalSchema.trim());
            entity.setMappingVersion(1);
            entity.setCreatedBy(ctx.actorId());
            entity.setUpdatedBy(ctx.actorId());
            dbMappingMapper.insert(entity);
        } else {
            dbMappingMapper.updateAndIncrementVersion(ctx.tenantId(), existing.getId(), datasourceId, physicalSchema.trim(), ctx.actorId());
        }
        return listDbMappings(ctx.tenantId(), workspaceId).stream()
                .filter(m -> m.environmentId() == environmentId && m.logicalDbName().equals(logicalDbName.trim()))
                .findFirst().orElseThrow();
    }

    private Long findOrCreatePhysicalInstance(RequestContext ctx, String engineType, String instanceKey,
                                              String displayName, String caseMode) {
        EnvPhysicalInstanceEntity existing = physicalInstanceMapper.selectOne(Wrappers.<EnvPhysicalInstanceEntity>lambdaQuery()
                .select(EnvPhysicalInstanceEntity::getId)
                .eq(EnvPhysicalInstanceEntity::getTenantId, ctx.tenantId())
                .eq(EnvPhysicalInstanceEntity::getEngineType, engineType)
                .eq(EnvPhysicalInstanceEntity::getInstanceKey, instanceKey)
                .last("LIMIT 1"));
        if (existing != null) {
            return existing.getId();
        }
        EnvPhysicalInstanceEntity entity = new EnvPhysicalInstanceEntity();
        entity.setTenantId(ctx.tenantId());
        entity.setEngineType(engineType);
        entity.setInstanceKey(instanceKey);
        entity.setDisplayName(displayName);
        entity.setCaseSensitivityMode(caseMode);
        entity.setCreatedBy(ctx.actorId());
        entity.setUpdatedBy(ctx.actorId());
        physicalInstanceMapper.insert(entity);
        return entity.getId();
    }

    private EnvironmentView toEnvironmentView(EnvEnvironmentEntity e) {
        return new EnvironmentView(
                e.getId(),
                e.getWorkspaceId(),
                e.getEnvCode(),
                e.getEnvName(),
                e.getSortOrder() == null ? 0 : e.getSortOrder(),
                e.getControlMode(),
                e.getHighRiskPolicy(),
                e.getDescription()
        );
    }
}
