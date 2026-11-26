-- V4__init_approvals.sql
-- Lightweight configurable single-step approval workflow for standards and model publishes.

CREATE TABLE sys_approval_request (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    workspace_id BIGINT NULL,
    resource_type VARCHAR(32) NOT NULL COMMENT 'DATA_ELEMENT / CODE_SET / PUBLISH_PLAN',
    resource_id VARCHAR(128) NOT NULL,
    title VARCHAR(255) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING / APPROVED / REJECTED',
    requester_id VARCHAR(64) NOT NULL,
    approver_id VARCHAR(64) NULL,
    decision_comment VARCHAR(512) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    decided_at DATETIME(3) NULL,
    KEY idx_approval_tenant_status (tenant_id, status, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
