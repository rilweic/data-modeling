import { apiRequest } from './http'

export interface ApprovalView {
  id: number
  resourceType: string
  resourceId: string
  title: string
  status: string
  requesterId: string
  approverId: string | null
  decisionComment: string | null
  createdAt: string
  decidedAt: string | null
}

export interface AuditLogView {
  id: number
  actorId: string
  action: string
  resourceType: string
  resourceId: string
  beforeJson: string | null
  afterJson: string | null
  reason: string | null
  createdAt: string
}

export interface UserSummaryView {
  id: number
  username: string
  displayName: string
  roleCode: string
  status: string
  createdAt: string
}

export interface ApprovalConfigView {
  requirePublishApproval: boolean
  requireApprovalForControlled: boolean
  requireApprovalForProd: boolean
  requireStandardApproval: boolean
}

export interface WorkspaceView {
  id: number
  code: string
  name: string
  effectiveRoleCode: string
  createdAt: string | null
}

export interface WorkspaceMemberView {
  id: number
  workspaceId: number
  username: string
  displayName: string
  tenantRoleCode: string
  workspaceRoleCode: string
  updatedAt: string | null
}

export const governanceApi = {
  listApprovals: (status?: string) =>
    apiRequest<ApprovalView[]>(`/api/v1/approvals${status ? `?status=${status}` : ''}`),
  getApprovalConfig: () => apiRequest<ApprovalConfigView>('/api/v1/approvals/config'),
  updateApprovalConfig: (payload: ApprovalConfigView) =>
    apiRequest<ApprovalConfigView>('/api/v1/approvals/config', { method: 'PUT', body: JSON.stringify(payload) }),
  createApproval: (payload: { resourceType: string; resourceId: string; title: string }) =>
    apiRequest<ApprovalView>('/api/v1/approvals', { method: 'POST', body: JSON.stringify(payload) }),
  decideApproval: (id: number, approve: boolean, comment?: string) =>
    apiRequest<ApprovalView>(`/api/v1/approvals/${id}/decide`, { method: 'POST', body: JSON.stringify({ approve, comment }) }),
  withdrawApproval: (id: number, reason?: string) =>
    apiRequest<ApprovalView>(`/api/v1/approvals/${id}/withdraw`, { method: 'POST', body: JSON.stringify({ reason }) }),
  listAuditLogs: () => apiRequest<AuditLogView[]>('/api/v1/audit/logs'),
  listUsers: () => apiRequest<UserSummaryView[]>('/api/v1/iam/users'),
  createUser: (payload: { username: string; displayName: string; password: string; roleCode: string }) =>
    apiRequest<UserSummaryView>('/api/v1/iam/users', { method: 'POST', body: JSON.stringify(payload) }),
  listWorkspaces: () => apiRequest<WorkspaceView[]>('/api/v1/iam/workspaces'),
  createWorkspace: (payload: { code: string; name: string }) =>
    apiRequest<WorkspaceView>('/api/v1/iam/workspaces', { method: 'POST', body: JSON.stringify(payload) }),
  listWorkspaceMembers: (workspaceId: number) =>
    apiRequest<WorkspaceMemberView[]>(`/api/v1/iam/workspaces/${workspaceId}/members`),
  assignWorkspaceMember: (workspaceId: number, payload: { username: string; roleCode: string }) =>
    apiRequest<WorkspaceMemberView>(`/api/v1/iam/workspaces/${workspaceId}/members`, {
      method: 'PUT',
      body: JSON.stringify(payload),
    }),
  removeWorkspaceMember: (workspaceId: number, username: string) =>
    apiRequest<void>(`/api/v1/iam/workspaces/${workspaceId}/members/${encodeURIComponent(username)}`, {
      method: 'DELETE',
    }),
}
