-- V9__standard_categories_and_code_set_dirs.sql
-- 1) Tenant-level tree directory for Code Sets (aligned with Dataphin / DataArts / 数栈, workspace-independent)
-- 2) Lightweight single-level category tag for Word Roots

CREATE TABLE std_code_set_category (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    parent_id BIGINT NULL,
    code VARCHAR(64) NOT NULL,
    name VARCHAR(128) NOT NULL,
    sort_order INT NOT NULL DEFAULT 10,
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by VARCHAR(64) NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_cs_cat_tenant_code (tenant_id, code),
    KEY idx_cs_cat_parent (tenant_id, parent_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT IGNORE INTO std_code_set_category (id, tenant_id, parent_id, code, name, sort_order, created_by, updated_by)
VALUES
  (1, 1, NULL, 'NATIONAL_STD', '国家 / 行业标准码表', 10, 'system', 'system'),
  (2, 1, NULL, 'ENTERPRISE_COMMON', '企业公共基础码表', 20, 'system', 'system'),
  (3, 1, NULL, 'BIZ_DOMAIN', '业务域专用码表', 30, 'system', 'system'),
  (4, 1, 3, 'BIZ_TRADE', '交易与支付码表', 31, 'system', 'system'),
  (5, 1, 3, 'BIZ_PM', '项目管理码表', 32, 'system', 'system');

ALTER TABLE std_code_set
    ADD COLUMN category_id BIGINT NULL COMMENT '码表分类目录ID' AFTER tenant_id,
    ADD KEY idx_code_set_category (tenant_id, category_id);

UPDATE std_code_set SET category_id = 4 WHERE tenant_id = 1 AND code IN ('ORD_STATUS', 'PAY_CHNL') AND category_id IS NULL;
UPDATE std_code_set SET category_id = 2 WHERE tenant_id = 1 AND code IN ('CUST_LEVEL') AND category_id IS NULL;
UPDATE std_code_set SET category_id = 5 WHERE tenant_id = 1 AND code LIKE 'PM\_%' AND category_id IS NULL;

ALTER TABLE std_word_root
    ADD COLUMN category VARCHAR(32) NOT NULL DEFAULT 'COMMON' COMMENT '词根分类标签：COMMON/TIME_METRIC/ENTITY/STATUS_TYPE/BIZ_DOMAIN' AFTER en_full;

UPDATE std_word_root SET category = 'TIME_METRIC'
WHERE en_abbr IN ('amt', 'hrs', 'bdg', 'cost', 'prog', 'create_time', 'update_time') AND category = 'COMMON';

UPDATE std_word_root SET category = 'STATUS_TYPE'
WHERE en_abbr IN ('status', 'prio', 'chnl') AND category = 'COMMON';

UPDATE std_word_root SET category = 'ENTITY'
WHERE en_abbr IN ('cust', 'ord', 'prd', 'prj', 'tsk', 'mls', 'owner', 'dept') AND category = 'COMMON';
