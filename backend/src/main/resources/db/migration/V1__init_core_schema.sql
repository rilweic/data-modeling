-- V1__init_core_schema.sql
-- Core schema for Data Warehouse Modeling & Data Standards Platform (MySQL 8.0)

-- ============================================================
-- 1. IAM, Tenant, Physical Instance & Environment
-- ============================================================

CREATE TABLE iam_tenant (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    code VARCHAR(64) NOT NULL,
    name VARCHAR(128) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by VARCHAR(64) NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_tenant_code (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE iam_workspace (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    code VARCHAR(64) NOT NULL,
    name VARCHAR(128) NOT NULL,
    approval_config_json JSON NULL,
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by VARCHAR(64) NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_ws_tenant_code (tenant_id, code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE iam_member_role (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    user_id VARCHAR(64) NOT NULL,
    scope_type VARCHAR(32) NOT NULL COMMENT 'TENANT / WORKSPACE',
    scope_id BIGINT NOT NULL,
    role_code VARCHAR(64) NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by VARCHAR(64) NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_member_scope_role (tenant_id, user_id, scope_type, scope_id, role_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE env_physical_instance (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    engine_type VARCHAR(32) NOT NULL COMMENT 'MYSQL / POSTGRES / DORIS',
    instance_key VARCHAR(255) NOT NULL COMMENT 'Normalized host:port or cluster_id',
    display_name VARCHAR(128) NOT NULL,
    case_sensitivity_mode VARCHAR(32) NOT NULL DEFAULT 'CASE_SENSITIVE',
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by VARCHAR(64) NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_phys_instance (tenant_id, engine_type, instance_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE env_datasource (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    workspace_id BIGINT NOT NULL,
    physical_instance_id BIGINT NOT NULL,
    name VARCHAR(128) NOT NULL,
    host VARCHAR(255) NOT NULL,
    port INT NOT NULL,
    username VARCHAR(128) NOT NULL,
    encrypted_secret TEXT NOT NULL,
    key_version VARCHAR(32) NOT NULL,
    extra_props_json JSON NULL,
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by VARCHAR(64) NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_ds_ws_name (workspace_id, name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE env_environment (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    workspace_id BIGINT NOT NULL,
    env_code VARCHAR(32) NOT NULL COMMENT 'DEV / TEST / PROD',
    sort_order INT NOT NULL DEFAULT 0,
    high_risk_policy VARCHAR(32) NOT NULL DEFAULT 'BLOCK_EXPORT_ONLY',
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by VARCHAR(64) NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_env_ws_code (workspace_id, env_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE env_db_mapping (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    workspace_id BIGINT NOT NULL,
    environment_id BIGINT NOT NULL,
    engine_type VARCHAR(32) NOT NULL,
    logical_db_name VARCHAR(128) NOT NULL,
    datasource_id BIGINT NOT NULL,
    physical_catalog VARCHAR(128) NULL,
    physical_schema VARCHAR(128) NOT NULL,
    mapping_version INT NOT NULL DEFAULT 1,
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by VARCHAR(64) NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_env_db_map (environment_id, engine_type, logical_db_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ============================================================
-- 2. Data Standards (Tenant-scoped, Draft & Immutable Snapshot)
-- ============================================================

CREATE TABLE std_word_root (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    cn_name VARCHAR(128) NOT NULL,
    en_abbr VARCHAR(64) NOT NULL,
    en_full VARCHAR(128) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'PUBLISHED',
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by VARCHAR(64) NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_word_root (tenant_id, en_abbr)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE std_classification (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    parent_id BIGINT NULL,
    code VARCHAR(64) NOT NULL,
    name VARCHAR(128) NOT NULL,
    security_level TINYINT NOT NULL COMMENT '1..4',
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by VARCHAR(64) NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_classification (tenant_id, code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE std_code_set (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    code VARCHAR(64) NOT NULL,
    name VARCHAR(128) NOT NULL,
    latest_version INT NOT NULL DEFAULT 0,
    status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    deprecated_at DATETIME(3) NULL,
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by VARCHAR(64) NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_code_set (tenant_id, code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE std_code_set_draft (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    code_set_id BIGINT NOT NULL,
    name VARCHAR(128) NOT NULL,
    change_summary VARCHAR(512) NULL,
    items_json JSON NOT NULL,
    lock_version INT NOT NULL DEFAULT 1,
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by VARCHAR(64) NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_code_set_draft (code_set_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE std_code_set_version (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    code_set_id BIGINT NOT NULL,
    version_no INT NOT NULL,
    code VARCHAR(64) NOT NULL,
    name VARCHAR(128) NOT NULL,
    change_summary VARCHAR(512) NULL,
    published_by VARCHAR(64) NOT NULL,
    published_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_code_set_ver (code_set_id, version_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE std_code_set_item (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    code_set_version_id BIGINT NOT NULL,
    item_code VARCHAR(64) NOT NULL,
    item_label VARCHAR(255) NOT NULL,
    sort_order INT NOT NULL DEFAULT 0,
    UNIQUE KEY uk_code_set_ver_item (code_set_version_id, item_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE std_data_element (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    subject_area_id BIGINT NULL,
    code VARCHAR(64) NOT NULL,
    cn_name VARCHAR(128) NOT NULL,
    en_name VARCHAR(128) NOT NULL,
    latest_version INT NOT NULL DEFAULT 0,
    current_classification_id BIGINT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    deprecated_at DATETIME(3) NULL,
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by VARCHAR(64) NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_data_element (tenant_id, code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE std_data_element_draft (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    data_element_id BIGINT NOT NULL,
    subject_area_id BIGINT NULL,
    cn_name VARCHAR(128) NOT NULL,
    en_name VARCHAR(128) NOT NULL,
    logical_type VARCHAR(64) NOT NULL,
    length_val INT NULL,
    scale_val INT NULL,
    nullable_default TINYINT(1) NOT NULL DEFAULT 1,
    default_value VARCHAR(255) NULL,
    code_set_id BIGINT NULL,
    code_set_version INT NULL,
    classification_id BIGINT NULL,
    change_summary VARCHAR(512) NULL,
    lock_version INT NOT NULL DEFAULT 1,
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by VARCHAR(64) NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_de_draft (data_element_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE std_data_element_version (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    data_element_id BIGINT NOT NULL,
    version_no INT NOT NULL,
    code VARCHAR(64) NOT NULL,
    cn_name VARCHAR(128) NOT NULL,
    en_name VARCHAR(128) NOT NULL,
    subject_area_id BIGINT NULL,
    logical_type VARCHAR(64) NOT NULL,
    length_val INT NULL,
    scale_val INT NULL,
    nullable_default TINYINT(1) NOT NULL DEFAULT 1,
    default_value VARCHAR(255) NULL,
    code_set_id BIGINT NULL,
    code_set_version INT NULL,
    classification_id BIGINT NULL,
    change_summary VARCHAR(512) NULL,
    published_by VARCHAR(64) NOT NULL,
    published_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_de_ver (data_element_id, version_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ============================================================
-- 3. Data Modeling (Workspace-scoped, Draft & Immutable Snapshot)
-- ============================================================

CREATE TABLE mdl_subject_area (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    workspace_id BIGINT NULL,
    parent_id BIGINT NULL,
    code VARCHAR(64) NOT NULL,
    name VARCHAR(128) NOT NULL,
    owner_id VARCHAR(64) NULL,
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by VARCHAR(64) NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    KEY idx_sa_tenant_ws (tenant_id, workspace_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE mdl_layer (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    workspace_id BIGINT NOT NULL,
    code VARCHAR(32) NOT NULL,
    name VARCHAR(64) NOT NULL,
    enforcement_level VARCHAR(16) NOT NULL DEFAULT 'WARN' COMMENT 'STRICT / WARN',
    naming_template VARCHAR(255) NULL,
    require_word_root TINYINT(1) NOT NULL DEFAULT 0,
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by VARCHAR(64) NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_layer_ws_code (workspace_id, code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE mdl_table (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    workspace_id BIGINT NOT NULL,
    subject_area_id BIGINT NULL,
    layer_id BIGINT NOT NULL,
    engine_type VARCHAR(32) NOT NULL,
    logical_db_name VARCHAR(128) NOT NULL,
    table_name VARCHAR(128) NOT NULL,
    cn_name VARCHAR(128) NOT NULL,
    table_type VARCHAR(32) NOT NULL DEFAULT 'NORMAL',
    latest_published_version INT NOT NULL DEFAULT 0,
    status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by VARCHAR(64) NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_mdl_table (workspace_id, engine_type, logical_db_name, table_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE mdl_table_target_lock (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    physical_instance_id BIGINT NOT NULL,
    canonical_target_key VARCHAR(512) NOT NULL,
    model_table_id BIGINT NOT NULL,
    environment_id BIGINT NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_target_owner (tenant_id, physical_instance_id, canonical_target_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE mdl_table_draft (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    model_table_id BIGINT NOT NULL,
    base_version_no INT NOT NULL DEFAULT 0,
    subject_area_id BIGINT NULL,
    layer_id BIGINT NOT NULL,
    table_name VARCHAR(128) NOT NULL,
    cn_name VARCHAR(128) NOT NULL,
    table_type VARCHAR(32) NOT NULL DEFAULT 'NORMAL',
    biz_description TEXT NULL,
    db_comment VARCHAR(1024) NULL,
    engine_props_json JSON NULL,
    draft_source VARCHAR(32) NOT NULL DEFAULT 'USER_EDIT',
    lock_version INT NOT NULL DEFAULT 1,
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by VARCHAR(64) NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_tbl_draft (model_table_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE mdl_column_draft (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    model_table_id BIGINT NOT NULL,
    col_order INT NOT NULL,
    col_name VARCHAR(128) NOT NULL,
    cn_name VARCHAR(128) NULL,
    physical_type VARCHAR(64) NOT NULL,
    length_val INT NULL,
    scale_val INT NULL,
    unsigned_flag TINYINT(1) NOT NULL DEFAULT 0,
    nullable TINYINT(1) NOT NULL DEFAULT 1,
    is_pk TINYINT(1) NOT NULL DEFAULT 0,
    auto_increment TINYINT(1) NOT NULL DEFAULT 0,
    default_kind VARCHAR(32) NOT NULL DEFAULT 'NONE',
    default_value VARCHAR(255) NULL,
    on_update_current_ts TINYINT(1) NOT NULL DEFAULT 0,
    biz_description TEXT NULL,
    db_comment VARCHAR(1024) NULL,
    data_element_id BIGINT NULL,
    data_element_version INT NULL,
    local_classification_id BIGINT NULL,
    override_flags_json JSON NULL,
    override_reason VARCHAR(512) NULL,
    review_state VARCHAR(32) NOT NULL DEFAULT 'OK',
    UNIQUE KEY uk_col_draft (model_table_id, col_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE mdl_table_version (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    model_table_id BIGINT NOT NULL,
    version_no INT NOT NULL,
    change_type VARCHAR(32) NOT NULL COMMENT 'DDL_CHANGE / METADATA_ONLY',
    subject_area_id BIGINT NULL,
    layer_id BIGINT NOT NULL,
    engine_type VARCHAR(32) NOT NULL,
    logical_db_name VARCHAR(128) NOT NULL,
    table_name VARCHAR(128) NOT NULL,
    cn_name VARCHAR(128) NOT NULL,
    table_type VARCHAR(32) NOT NULL,
    biz_description TEXT NULL,
    db_comment VARCHAR(1024) NULL,
    engine_props_json JSON NULL,
    canonical_schema_hash VARCHAR(64) NOT NULL,
    published_by VARCHAR(64) NOT NULL,
    published_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_tbl_ver (model_table_id, version_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE mdl_column_version (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    model_table_version_id BIGINT NOT NULL,
    col_order INT NOT NULL,
    col_name VARCHAR(128) NOT NULL,
    cn_name VARCHAR(128) NULL,
    physical_type VARCHAR(64) NOT NULL,
    length_val INT NULL,
    scale_val INT NULL,
    unsigned_flag TINYINT(1) NOT NULL DEFAULT 0,
    nullable TINYINT(1) NOT NULL DEFAULT 1,
    is_pk TINYINT(1) NOT NULL DEFAULT 0,
    auto_increment TINYINT(1) NOT NULL DEFAULT 0,
    default_kind VARCHAR(32) NOT NULL DEFAULT 'NONE',
    default_value VARCHAR(255) NULL,
    on_update_current_ts TINYINT(1) NOT NULL DEFAULT 0,
    biz_description TEXT NULL,
    db_comment VARCHAR(1024) NULL,
    data_element_id BIGINT NULL,
    data_element_version INT NULL,
    pinned_classification_id BIGINT NULL,
    local_classification_id BIGINT NULL,
    override_flags_json JSON NULL,
    override_reason VARCHAR(512) NULL,
    UNIQUE KEY uk_col_ver (model_table_version_id, col_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE mdl_table_relation (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    workspace_id BIGINT NOT NULL,
    source_table_id BIGINT NOT NULL,
    source_col_name VARCHAR(128) NOT NULL,
    target_table_id BIGINT NOT NULL,
    target_col_name VARCHAR(128) NOT NULL,
    relation_type VARCHAR(32) NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ============================================================
-- 4. Publish, Target Lock, Compliance Audit & System Outbox
-- ============================================================

CREATE TABLE pub_target_lock (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    physical_instance_id BIGINT NOT NULL,
    canonical_target_key VARCHAR(512) NOT NULL,
    publish_plan_id BIGINT NOT NULL,
    lock_owner_id VARCHAR(128) NOT NULL,
    lock_state VARCHAR(32) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE / QUARANTINED',
    locked_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    lease_expire_at DATETIME(3) NOT NULL,
    quarantine_reason VARCHAR(512) NULL,
    UNIQUE KEY uk_pub_lock (tenant_id, physical_instance_id, canonical_target_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE pub_live_snapshot (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    physical_instance_id BIGINT NOT NULL,
    datasource_id BIGINT NOT NULL,
    canonical_target_key VARCHAR(512) NOT NULL,
    introspect_state VARCHAR(32) NOT NULL COMMENT 'EXISTS / TARGET_NOT_EXISTS / INTROSPECTION_UNKNOWN',
    schema_hash VARCHAR(64) NULL,
    canonical_schema_json JSON NULL,
    error_msg VARCHAR(1024) NULL,
    captured_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY idx_live_snap_target (tenant_id, physical_instance_id, canonical_target_key, captured_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE pub_publish_plan (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    workspace_id BIGINT NOT NULL,
    parent_plan_id BIGINT NULL,
    plan_type VARCHAR(32) NOT NULL DEFAULT 'NORMAL' COMMENT 'NORMAL / ROLLBACK / METADATA_SYNC',
    model_table_id BIGINT NOT NULL,
    model_version_no INT NOT NULL,
    environment_id BIGINT NOT NULL,
    env_mapping_version INT NOT NULL,
    base_deployment_revision INT NOT NULL DEFAULT 0,
    physical_instance_id BIGINT NOT NULL,
    datasource_id BIGINT NOT NULL,
    canonical_target_key VARCHAR(512) NOT NULL,
    baseline_snapshot_id BIGINT NOT NULL,
    baseline_schema_hash VARCHAR(64) NULL,
    target_schema_hash VARCHAR(64) NOT NULL,
    max_data_risk VARCHAR(32) NOT NULL,
    max_runtime_impact VARCHAR(32) NOT NULL,
    exec_mode VARCHAR(32) NOT NULL DEFAULT 'EXPORT_MANUAL',
    status VARCHAR(32) NOT NULL,
    approval_id BIGINT NULL,
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by VARCHAR(64) NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    KEY idx_plan_tbl_env (model_table_id, environment_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE pub_publish_statement (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    publish_plan_id BIGINT NOT NULL,
    seq_no INT NOT NULL,
    ddl_sql TEXT NOT NULL,
    data_risk VARCHAR(32) NOT NULL,
    runtime_impact VARCHAR(32) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    error_msg TEXT NULL,
    executed_at DATETIME(3) NULL,
    duration_ms BIGINT NULL,
    UNIQUE KEY uk_plan_stmt (publish_plan_id, seq_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE pub_env_deployment (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    model_table_id BIGINT NOT NULL,
    environment_id BIGINT NOT NULL,
    deployed_version_no INT NOT NULL,
    deployed_schema_hash VARCHAR(64) NOT NULL,
    env_mapping_version INT NOT NULL,
    deployment_revision INT NOT NULL DEFAULT 1,
    last_publish_plan_id BIGINT NOT NULL,
    deployed_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_env_deploy (model_table_id, environment_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE aud_compliance_report (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    workspace_id BIGINT NOT NULL,
    model_table_id BIGINT NOT NULL,
    environment_id BIGINT NOT NULL,
    compliance_score DECIMAL(5,2) NOT NULL,
    naming_ok TINYINT(1) NOT NULL,
    version_drift_count INT NOT NULL DEFAULT 0,
    schema_drift_status VARCHAR(32) NOT NULL COMMENT 'NONE / DRIFTED / TARGET_DROPPED / UNKNOWN',
    detail_json JSON NOT NULL,
    audited_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY idx_audit_tbl_env (model_table_id, environment_id, audited_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE sys_audit_log (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    workspace_id BIGINT NULL,
    actor_id VARCHAR(64) NOT NULL,
    action VARCHAR(64) NOT NULL,
    resource_type VARCHAR(64) NOT NULL,
    resource_id VARCHAR(128) NOT NULL,
    before_json JSON NULL,
    after_json JSON NULL,
    reason VARCHAR(512) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY idx_audit_log_tenant (tenant_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE sys_outbox_event (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    aggregate_type VARCHAR(64) NOT NULL,
    aggregate_id VARCHAR(128) NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    payload_json JSON NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    retry_count INT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY idx_outbox_status (status, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
