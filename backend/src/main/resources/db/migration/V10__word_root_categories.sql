-- ============================================================================
-- V10: Tenant-Configurable Word Root Categories
-- ============================================================================

CREATE TABLE IF NOT EXISTS std_word_root_category (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id   BIGINT NOT NULL,
    code        VARCHAR(32) NOT NULL COMMENT '分类编码（大写字母/数字/下划线，创建后不可修改）',
    name        VARCHAR(64) NOT NULL COMMENT '分类名称',
    sort_order  INT NOT NULL DEFAULT 10,
    created_by  VARCHAR(64) NOT NULL,
    created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by  VARCHAR(64) NOT NULL,
    updated_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_word_root_cat_code (tenant_id, code),
    KEY idx_word_root_cat_tenant (tenant_id, sort_order)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='词根分类配置表（租户级可配置）';

-- Seed default 5 semantic categories for tenant 1 (idempotent)
INSERT IGNORE INTO std_word_root_category (tenant_id, code, name, sort_order, created_by, updated_by)
VALUES
    (1, 'COMMON',      '通用基础',   10, 'system', 'system'),
    (1, 'ENTITY',      '业务实体',   20, 'system', 'system'),
    (1, 'TIME_METRIC', '时间与度量', 30, 'system', 'system'),
    (1, 'STATUS_TYPE', '状态与类型', 40, 'system', 'system'),
    (1, 'BIZ_DOMAIN',  '业务专用',   50, 'system', 'system');
