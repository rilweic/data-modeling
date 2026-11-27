-- Managed B-Tree secondary index design drafts and immutable version snapshots (MySQL 8.0)

CREATE TABLE IF NOT EXISTS mdl_index_draft (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    model_table_id BIGINT NOT NULL,
    idx_order INT NOT NULL DEFAULT 1,
    index_name VARCHAR(128) NOT NULL,
    unique_flag TINYINT(1) NOT NULL DEFAULT 0,
    columns_json JSON NOT NULL,
    comment VARCHAR(512) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_mdl_idx_draft (model_table_id, index_name),
    KEY idx_mdl_idx_draft_tbl (tenant_id, model_table_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mdl_index_version (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    model_table_version_id BIGINT NOT NULL,
    idx_order INT NOT NULL DEFAULT 1,
    index_name VARCHAR(128) NOT NULL,
    unique_flag TINYINT(1) NOT NULL DEFAULT 0,
    columns_json JSON NOT NULL,
    comment VARCHAR(512) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_mdl_idx_ver (model_table_version_id, index_name),
    KEY idx_mdl_idx_ver_ver (tenant_id, model_table_version_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
