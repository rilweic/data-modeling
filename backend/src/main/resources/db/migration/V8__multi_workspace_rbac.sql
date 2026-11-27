-- V8__multi_workspace_rbac.sql
-- Backfill iam_member_role for existing users so two-level multi-workspace RBAC works seamlessly out-of-the-box.

INSERT IGNORE INTO iam_member_role (tenant_id, user_id, scope_type, scope_id, role_code, created_by, updated_by)
SELECT tenant_id,
       username,
       CASE
           WHEN role_code IN ('TENANT_ADMIN', 'STANDARD_ADMIN') THEN 'TENANT'
           ELSE 'WORKSPACE'
       END AS scope_type,
       CASE
           WHEN role_code IN ('TENANT_ADMIN', 'STANDARD_ADMIN') THEN tenant_id
           ELSE 1
       END AS scope_id,
       role_code,
       'system',
       'system'
FROM iam_user
WHERE status = 'ACTIVE';

CREATE INDEX idx_member_role_scope ON iam_member_role (tenant_id, scope_type, scope_id, user_id);
