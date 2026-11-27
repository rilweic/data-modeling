import { computed } from 'vue'
import { useAuthStore } from '../stores/auth'

export const ROLE_LABELS: Record<string, string> = {
  TENANT_ADMIN: '租户管理员',
  STANDARD_ADMIN: '标准管理员',
  WORKSPACE_ADMIN: '架构师 / 工作空间管理员',
  DW_DEVELOPER: '数仓开发',
  VIEWER: '只读访客',
}

export function roleLabelOf(roleCode?: string | null): string {
  if (!roleCode) return '未知角色'
  return ROLE_LABELS[roleCode.toUpperCase()] ?? roleCode
}

export function usePermissions() {
  const auth = useAuthStore()
  const role = computed(() => (auth.user?.roleCode ?? '').toUpperCase())
  const hasAny = (...roles: string[]) => roles.includes(role.value)

  return {
    role,
    hasAny,
    canManageUsers: computed(() => hasAny('TENANT_ADMIN')),
    canManageStandards: computed(() => hasAny('TENANT_ADMIN', 'STANDARD_ADMIN')),
    canManageWorkspaceConfig: computed(() => hasAny('TENANT_ADMIN', 'WORKSPACE_ADMIN')),
    canManageModels: computed(() => hasAny('TENANT_ADMIN', 'WORKSPACE_ADMIN', 'DW_DEVELOPER')),
    canRunAudit: computed(() => hasAny('TENANT_ADMIN', 'WORKSPACE_ADMIN', 'STANDARD_ADMIN', 'DW_DEVELOPER')),
    canDecideApprovals: computed(() => hasAny('TENANT_ADMIN', 'WORKSPACE_ADMIN', 'STANDARD_ADMIN')),
    canClearQuarantine: computed(() => hasAny('TENANT_ADMIN', 'WORKSPACE_ADMIN')),
  }
}
