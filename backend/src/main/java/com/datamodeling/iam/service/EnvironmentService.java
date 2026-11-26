package com.datamodeling.iam.service;

import com.datamodeling.common.AuditAndOutboxWriter;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.common.SecretCipher;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector.ProbeResult;
import com.datamodeling.engine.spi.EngineDialect.CaseSensitivityMode;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;

@Service
public class EnvironmentService {

    private final JdbcTemplate jdbcTemplate;
    private final SecretCipher secretCipher;
    private final Mysql8JdbcIntrospector introspector;
    private final AuditAndOutboxWriter auditWriter;

    public EnvironmentService(
            JdbcTemplate jdbcTemplate,
            SecretCipher secretCipher,
            Mysql8JdbcIntrospector introspector,
            AuditAndOutboxWriter auditWriter
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.secretCipher = secretCipher;
        this.introspector = introspector;
        this.auditWriter = auditWriter;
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

    public List<EnvironmentView> listEnvironments(long tenantId, long workspaceId) {
        return jdbcTemplate.query("""
                SELECT id, workspace_id, env_code, env_name, sort_order, control_mode, high_risk_policy, description
                FROM env_environment
                WHERE tenant_id = ? AND workspace_id = ?
                ORDER BY sort_order ASC, id ASC
                """, (rs, r) -> new EnvironmentView(
                rs.getLong("id"),
                rs.getLong("workspace_id"),
                rs.getString("env_code"),
                rs.getString("env_name"),
                rs.getInt("sort_order"),
                rs.getString("control_mode"),
                rs.getString("high_risk_policy"),
                rs.getString("description")
        ), tenantId, workspaceId);
    }

    public EnvironmentView getEnvironment(long tenantId, long environmentId) {
        List<EnvironmentView> list = jdbcTemplate.query("""
                SELECT id, workspace_id, env_code, env_name, sort_order, control_mode, high_risk_policy, description
                FROM env_environment
                WHERE tenant_id = ? AND id = ?
                """, (rs, r) -> new EnvironmentView(
                rs.getLong("id"),
                rs.getLong("workspace_id"),
                rs.getString("env_code"),
                rs.getString("env_name"),
                rs.getInt("sort_order"),
                rs.getString("control_mode"),
                rs.getString("high_risk_policy"),
                rs.getString("description")
        ), tenantId, environmentId);
        if (list.isEmpty()) {
            throw new DomainException(HttpStatus.NOT_FOUND, "逻辑环境不存在: " + environmentId);
        }
        return list.get(0);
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

        Integer dup = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM env_environment WHERE workspace_id = ? AND env_code = ?",
                Integer.class, workspaceId, normCode);
        if (dup != null && dup > 0) {
            throw new DomainException(HttpStatus.CONFLICT, "环境编码 [" + normCode + "] 已存在");
        }

        KeyHolder kh = new GeneratedKeyHolder();
        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO env_environment
                      (tenant_id, workspace_id, env_code, env_name, sort_order, control_mode, high_risk_policy, description, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, ctx.tenantId());
            ps.setLong(2, workspaceId);
            ps.setString(3, normCode);
            ps.setString(4, displayName);
            ps.setInt(5, sortOrder);
            ps.setString(6, normMode);
            ps.setString(7, highRiskPolicy);
            ps.setString(8, description == null ? null : description.trim());
            ps.setString(9, ctx.actorId());
            ps.setString(10, ctx.actorId());
            return ps;
        }, kh);

        long envId = kh.getKey().longValue();
        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "CREATE_ENVIRONMENT",
                "ENVIRONMENT", String.valueOf(envId), null, normCode + " (" + normMode + ")", null);
        return getEnvironment(ctx.tenantId(), envId);
    }

    @Transactional
    public EnvironmentView updateEnvironment(RequestContext ctx, long workspaceId, long envId, String envName,
                                             int sortOrder, String controlMode, String description) {
        EnvironmentView before = getEnvironment(ctx.tenantId(), envId);
        String normMode = normalizeControlMode(controlMode);
        String highRiskPolicy = deriveHighRiskPolicy(normMode);
        String displayName = (envName == null || envName.isBlank()) ? before.envCode() : envName.trim();

        jdbcTemplate.update("""
                UPDATE env_environment
                SET env_name = ?, sort_order = ?, control_mode = ?, high_risk_policy = ?, description = ?, updated_by = ?
                WHERE tenant_id = ? AND id = ?
                """, displayName, sortOrder, normMode, highRiskPolicy,
                description == null ? null : description.trim(), ctx.actorId(), ctx.tenantId(), envId);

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
        return jdbcTemplate.query("""
                SELECT d.id, d.workspace_id, d.physical_instance_id, p.engine_type, p.instance_key,
                       p.case_sensitivity_mode, d.name, d.host, d.port, d.username
                FROM env_datasource d
                JOIN env_physical_instance p ON p.id = d.physical_instance_id
                WHERE d.tenant_id = ? AND d.workspace_id = ?
                ORDER BY d.id DESC
                """, (rs, r) -> new DatasourceView(
                rs.getLong("id"),
                rs.getLong("workspace_id"),
                rs.getLong("physical_instance_id"),
                rs.getString("engine_type"),
                rs.getString("instance_key"),
                rs.getString("case_sensitivity_mode"),
                rs.getString("name"),
                rs.getString("host"),
                rs.getInt("port"),
                rs.getString("username")
        ), tenantId, workspaceId);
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
        KeyHolder kh = new GeneratedKeyHolder();
        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO env_datasource
                      (tenant_id, workspace_id, physical_instance_id, name, host, port, username, encrypted_secret, key_version, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, ctx.tenantId());
            ps.setLong(2, workspaceId);
            ps.setLong(3, instanceId);
            ps.setString(4, name.trim());
            ps.setString(5, normHost);
            ps.setInt(6, port);
            ps.setString(7, username.trim());
            ps.setString(8, encrypted);
            ps.setString(9, secretCipher.keyVersion());
            ps.setString(10, ctx.actorId());
            ps.setString(11, ctx.actorId());
            return ps;
        }, kh);

        long dsId = kh.getKey().longValue();
        auditWriter.recordAudit(ctx.tenantId(), workspaceId, ctx.actorId(), "CREATE_DATASOURCE",
                "DATASOURCE", String.valueOf(dsId), null, name.trim() + " (" + instanceKey + ")", null);
        return listDatasources(ctx.tenantId(), workspaceId).stream()
                .filter(d -> d.id() == dsId).findFirst().orElseThrow();
    }

    public DatasourceWithSecret loadDatasourceSecret(long tenantId, long datasourceId) {
        List<DatasourceWithSecret> list = jdbcTemplate.query("""
                SELECT d.id, d.physical_instance_id, p.engine_type, p.case_sensitivity_mode,
                       d.host, d.port, d.username, d.encrypted_secret
                FROM env_datasource d
                JOIN env_physical_instance p ON p.id = d.physical_instance_id
                WHERE d.tenant_id = ? AND d.id = ?
                """, (rs, r) -> new DatasourceWithSecret(
                rs.getLong("id"),
                rs.getLong("physical_instance_id"),
                rs.getString("engine_type"),
                CaseSensitivityMode.valueOf(rs.getString("case_sensitivity_mode")),
                rs.getString("host"),
                rs.getInt("port"),
                rs.getString("username"),
                secretCipher.decrypt(rs.getString("encrypted_secret"))
        ), tenantId, datasourceId);
        if (list.isEmpty()) {
            throw new DomainException(HttpStatus.NOT_FOUND, "Datasource not found: " + datasourceId);
        }
        return list.get(0);
    }

    public List<DbMappingView> listDbMappings(long tenantId, long workspaceId) {
        return jdbcTemplate.query("""
                SELECT m.id, m.environment_id, e.env_code, m.engine_type, m.logical_db_name,
                       m.datasource_id, d.name AS datasource_name, m.physical_schema, m.mapping_version
                FROM env_db_mapping m
                JOIN env_environment e ON e.id = m.environment_id
                JOIN env_datasource d ON d.id = m.datasource_id
                WHERE m.tenant_id = ? AND m.workspace_id = ?
                ORDER BY e.sort_order ASC, m.logical_db_name ASC
                """, (rs, r) -> new DbMappingView(
                rs.getLong("id"),
                rs.getLong("environment_id"),
                rs.getString("env_code"),
                rs.getString("engine_type"),
                rs.getString("logical_db_name"),
                rs.getLong("datasource_id"),
                rs.getString("datasource_name"),
                rs.getString("physical_schema"),
                rs.getInt("mapping_version")
        ), tenantId, workspaceId);
    }

    @Transactional
    public DbMappingView upsertDbMapping(RequestContext ctx, long workspaceId, long environmentId,
                                         String engineType, String logicalDbName, long datasourceId, String physicalSchema) {
        List<Long> existing = jdbcTemplate.queryForList("""
                SELECT id FROM env_db_mapping
                WHERE tenant_id = ? AND environment_id = ? AND engine_type = ? AND logical_db_name = ?
                """, Long.class, ctx.tenantId(), environmentId, engineType, logicalDbName.trim());

        if (existing.isEmpty()) {
            jdbcTemplate.update("""
                    INSERT INTO env_db_mapping
                      (tenant_id, workspace_id, environment_id, engine_type, logical_db_name, datasource_id, physical_schema, mapping_version, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 1, ?, ?)
                    """, ctx.tenantId(), workspaceId, environmentId, engineType, logicalDbName.trim(),
                    datasourceId, physicalSchema.trim(), ctx.actorId(), ctx.actorId());
        } else {
            jdbcTemplate.update("""
                    UPDATE env_db_mapping
                    SET datasource_id = ?, physical_schema = ?, mapping_version = mapping_version + 1, updated_by = ?
                    WHERE id = ?
                    """, datasourceId, physicalSchema.trim(), ctx.actorId(), existing.get(0));
        }
        return listDbMappings(ctx.tenantId(), workspaceId).stream()
                .filter(m -> m.environmentId() == environmentId && m.logicalDbName().equals(logicalDbName.trim()))
                .findFirst().orElseThrow();
    }

    private Long findOrCreatePhysicalInstance(RequestContext ctx, String engineType, String instanceKey,
                                              String displayName, String caseMode) {
        List<Long> ids = jdbcTemplate.queryForList("""
                SELECT id FROM env_physical_instance
                WHERE tenant_id = ? AND engine_type = ? AND instance_key = ?
                """, Long.class, ctx.tenantId(), engineType, instanceKey);
        if (!ids.isEmpty()) {
            return ids.get(0);
        }
        KeyHolder kh = new GeneratedKeyHolder();
        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO env_physical_instance
                      (tenant_id, engine_type, instance_key, display_name, case_sensitivity_mode, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, ctx.tenantId());
            ps.setString(2, engineType);
            ps.setString(3, instanceKey);
            ps.setString(4, displayName);
            ps.setString(5, caseMode);
            ps.setString(6, ctx.actorId());
            ps.setString(7, ctx.actorId());
            return ps;
        }, kh);
        return kh.getKey().longValue();
    }
}
