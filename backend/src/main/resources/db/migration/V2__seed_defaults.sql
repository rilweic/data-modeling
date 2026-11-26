-- V2__seed_defaults.sql
-- Seed default tenant, workspace, environments, layers, subject areas, and starter standards for out-of-the-box local run.

INSERT IGNORE INTO iam_tenant (id, code, name, status, created_by, updated_by)
VALUES (1, 'default', '默认企业租户', 'ACTIVE', 'system', 'system');

INSERT IGNORE INTO iam_workspace (id, tenant_id, code, name, created_by, updated_by)
VALUES (1, 1, 'dw_core', '核心数仓工作空间', 'system', 'system');

INSERT IGNORE INTO env_environment (id, tenant_id, workspace_id, env_code, sort_order, high_risk_policy, created_by, updated_by)
VALUES
  (1, 1, 1, 'DEV', 1, 'CONFIRM', 'system', 'system'),
  (2, 1, 1, 'PROD', 2, 'BLOCK_EXPORT_ONLY', 'system', 'system');

INSERT IGNORE INTO mdl_layer (id, tenant_id, workspace_id, code, name, enforcement_level, naming_template, require_word_root, created_by, updated_by)
VALUES
  (1, 1, 1, 'ODS', '贴源层', 'WARN', 'ods_{biz}', 0, 'system', 'system'),
  (2, 1, 1, 'DWD', '明细事实层', 'STRICT', 'dwd_{subject}_{biz}', 1, 'system', 'system'),
  (3, 1, 1, 'DIM', '公共维度层', 'STRICT', 'dim_{subject}_{biz}', 1, 'system', 'system'),
  (4, 1, 1, 'DWS', '轻度汇总层', 'STRICT', 'dws_{subject}_{biz}', 1, 'system', 'system'),
  (5, 1, 1, 'ADS', '应用数据层', 'WARN', 'ads_{biz}', 0, 'system', 'system');

INSERT IGNORE INTO mdl_subject_area (id, tenant_id, workspace_id, parent_id, code, name, owner_id, created_by, updated_by)
VALUES
  (1, 1, 1, NULL, 'trd', '交易域', 'admin', 'system', 'system'),
  (2, 1, 1, NULL, 'usr', '用户域', 'admin', 'system', 'system'),
  (3, 1, 1, NULL, 'prd', '商品域', 'admin', 'system', 'system');

-- Starter Data Standards
INSERT IGNORE INTO std_word_root (tenant_id, cn_name, en_abbr, en_full, status, created_by, updated_by)
VALUES
  (1, '交易', 'trd', 'trade', 'PUBLISHED', 'system', 'system'),
  (1, '订单', 'ord', 'order', 'PUBLISHED', 'system', 'system'),
  (1, '客户', 'cust', 'customer', 'PUBLISHED', 'system', 'system'),
  (1, '金额', 'amt', 'amount', 'PUBLISHED', 'system', 'system'),
  (1, '状态', 'status', 'status', 'PUBLISHED', 'system', 'system'),
  (1, '编号', 'id', 'identifier', 'PUBLISHED', 'system', 'system'),
  (1, '创建时间', 'create_time', 'create_time', 'PUBLISHED', 'system', 'system');

INSERT IGNORE INTO std_classification (id, tenant_id, parent_id, code, name, security_level, created_by, updated_by)
VALUES
  (1, 1, NULL, 'PUB_L1', '公开基础数据', 1, 'system', 'system'),
  (2, 1, NULL, 'INT_L2', '企业内部业务数据', 2, 'system', 'system'),
  (3, 1, NULL, 'FIN_L3', '财务与交易敏感数据', 3, 'system', 'system'),
  (4, 1, NULL, 'PII_L4', '个人隐私高度敏感数据', 4, 'system', 'system');
