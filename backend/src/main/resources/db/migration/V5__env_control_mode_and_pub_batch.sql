-- V5: Environment control_mode configuration + Materialization Batch (pub_batch)

ALTER TABLE env_environment
    ADD COLUMN env_name VARCHAR(64) NOT NULL DEFAULT '' COMMENT '环境显示名称' AFTER env_code,
    ADD COLUMN control_mode VARCHAR(32) NOT NULL DEFAULT 'DIRECT' COMMENT 'DIRECT / CONTROLLED_EXPORT_ONLY / CONTROLLED_ALLOW_SAFE_DIRECT' AFTER sort_order,
    ADD COLUMN description VARCHAR(255) NULL COMMENT '环境说明' AFTER high_risk_policy;

UPDATE env_environment
SET env_name = '开发环境',
    control_mode = 'DIRECT',
    high_risk_policy = 'CONFIRM_AND_EXEC',
    description = '开发联调环境，支持模型差异预览后一键直连执行建表与改表'
WHERE env_code = 'DEV';

UPDATE env_environment
SET env_name = '生产环境',
    control_mode = 'CONTROLLED_EXPORT_ONLY',
    high_risk_policy = 'BLOCK_EXPORT_ONLY',
    description = '受控生产环境，物化时打包导出规范 DDL 交由 DBA/变更平台执行，完成后线上只读核验回写基线'
WHERE env_code = 'PROD';

UPDATE env_environment
SET env_name = env_code
WHERE env_name = '';

CREATE TABLE pub_batch (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    workspace_id BIGINT NOT NULL,
    batch_no VARCHAR(64) NOT NULL,
    environment_id BIGINT NOT NULL,
    exec_mode VARCHAR(32) NOT NULL COMMENT 'DIRECT_EXEC / EXPORT_MANUAL',
    remark VARCHAR(255) NULL,
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by VARCHAR(64) NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_pub_batch_no (tenant_id, batch_no),
    KEY idx_pub_batch_ws_env (tenant_id, workspace_id, environment_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

ALTER TABLE pub_publish_plan
    ADD COLUMN batch_id BIGINT NULL COMMENT '所属物化批次ID' AFTER workspace_id,
    ADD KEY idx_pub_plan_batch (batch_id);
