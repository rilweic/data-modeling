export interface DatasourceView {
  id: number
  workspaceId: number
  physicalInstanceId: number
  engineType: string
  instanceKey: string
  caseSensitivityMode: string
  name: string
  host: string
  port: number
  username: string
}

export interface ProbeResult {
  success: boolean
  serverVersion: string | null
  caseSensitivityMode: string
  elapsedMillis: number
  message: string
}

export type EnvControlMode = 'DIRECT' | 'CONTROLLED_EXPORT_ONLY' | 'CONTROLLED_ALLOW_SAFE_DIRECT'

export interface EnvironmentView {
  id: number
  workspaceId: number
  envCode: string
  envName: string
  sortOrder: number
  controlMode: EnvControlMode
  highRiskPolicy: string
  description: string | null
}

export interface DbMappingView {
  id: number
  environmentId: number
  envCode: string
  engineType: string
  logicalDbName: string
  datasourceId: number
  datasourceName: string
  physicalSchema: string
  mappingVersion: number
}

export interface LayerView {
  id: number
  code: string
  name: string
  enforcementLevel: string
  namingTemplate: string | null
  requireWordRoot: boolean
}

export interface SubjectAreaView {
  id: number
  parentId: number | null
  code: string
  name: string
  ownerId: string | null
}

export interface ModelTableSummary {
  id: number
  workspaceId: number
  subjectAreaId: number | null
  layerId: number
  layerCode: string
  engineType: string
  logicalDbName: string
  tableName: string
  cnName: string
  tableType: string
  latestPublishedVersion: number
  hasUnpublishedChanges: boolean
  status: string
}

export interface ModelColumnInput {
  colOrder: number
  colName: string
  cnName: string
  physicalType: string
  lengthVal: number | null
  scaleVal: number | null
  unsignedFlag: boolean
  nullable: boolean
  isPk: boolean
  autoIncrement: boolean
  defaultKind: string
  defaultValue: string | null
  onUpdateCurrentTs: boolean
  bizDescription: string
  dbComment: string
  dataElementId: number | null
  dataElementVersion: number | null
  localClassificationId: number | null
  overrideReason: string
}

export interface ModelIndexColumnInput {
  colName: string
  prefixLength: number | null
}

export interface ModelIndexInput {
  idxOrder: number
  indexName: string
  uniqueFlag: boolean
  columns: ModelIndexColumnInput[]
  comment: string
}

export interface ModelDraftView {
  modelTableId: number
  baseVersionNo: number
  subjectAreaId: number | null
  layerId: number
  engineType: string
  logicalDbName: string
  tableName: string
  cnName: string
  tableType: string
  bizDescription: string | null
  dbComment: string | null
  lockVersion: number
  columns: ModelColumnInput[]
  indexes: ModelIndexInput[]
}

export interface ModelVersionSnapshot {
  id: number
  modelTableId: number
  versionNo: number
  changeType: string
  tableName: string
  cnName: string
  tableType: string
  logicalDbName: string
  canonicalSchemaHash: string
  publishedBy: string
  publishedAt: string
  columns: ModelColumnInput[]
  indexes: ModelIndexInput[]
}

export interface PublishStatementView {
  seqNo: number
  ddlSql: string
  dataRisk: string
  runtimeImpact: string
  status: string
}

export interface PublishPlanView {
  id: number
  planType?: string
  parentPlanId?: number | null
  modelTableId: number
  tableName: string
  modelVersionNo: number
  environmentId: number
  envCode: string
  canonicalTargetKey: string
  maxDataRisk: string
  maxRuntimeImpact: string
  execMode: string
  status: string
  createdAt: string
  statements: PublishStatementView[]
}

export interface VerificationOutcome {
  newStatus: string
  deploymentPointerAdvanced: boolean
  reason: string
}

export interface ComplianceReportView {
  id: number
  modelTableId: number
  tableName: string
  environmentId: number
  envCode: string
  complianceScore: number
  namingOk: boolean
  versionDriftCount: number
  schemaDriftStatus: string
  detailJson: string
  auditedAt: string
}

export interface CandidateTableView {
  tableName: string
  engine: string
  tableComment: string
  tableRows: number | null
  alreadyManaged: boolean
  managedModelTableId: number | null
}

export interface ReverseIngestResult {
  draft: ModelDraftView
  totalColumns: number
  autoMatchedDataElements: number
}

export interface TableRelationView {
  id: number
  sourceTableId: number
  sourceTableName: string
  sourceColName: string
  targetTableId: number
  targetTableName: string
  targetColName: string
  relationType: string
}

export interface TargetLockView {
  id: number
  physicalInstanceId: number
  canonicalTargetKey: string
  publishPlanId: number
  lockOwnerId: string
  lockState: string
  lockedAt: string
  leaseExpireAt: string
  quarantineReason: string | null
}

export interface ReconcileSummary {
  modelTableId: number
  preservedColumns: number
  addedLiveColumnsNeedsReview: number
  droppedInLiveColumns: number
  reviewNotes: string[]
}

export interface EnvDeploymentView {
  modelTableId: number
  environmentId: number
  envCode: string
  deployedVersionNo: number
  deploymentRevision: number
  lastPublishPlanId: number | null
  deployedAt: string
}

export interface DdlPreviewView {
  sourceLabel: string
  ddlSql: string
}

export interface BatchAuditResult {
  totalTables: number
  succeededCount: number
  failedCount: number
  reports: ComplianceReportView[]
  errors: string[]
}

export interface BatchCreatePlanResult {
  totalRequested: number
  createdCount: number
  skippedNoDiffCount: number
  failedCount: number
  createdPlans: PublishPlanView[]
  skippedTables: string[]
  errors: string[]
}

export interface BatchActionItemResult {
  planId: number
  tableName: string
  outcome: string
  message: string
}

export interface BatchPlanActionResult {
  totalRequested: number
  succeededCount: number
  skippedCount: number
  failedCount: number
  items: BatchActionItemResult[]
}

export interface MaterializePreviewItem {
  modelTableId: number
  tableName: string
  cnName: string
  modelVersionNo: number
  deployedVersionNo: number | null
  canonicalTargetKey: string | null
  status: 'HAS_CHANGES' | 'NO_CHANGES' | 'ERROR'
  maxDataRisk: string
  maxRuntimeImpact: string
  highRisk: boolean
  message: string
  statements: PublishStatementView[]
}

export interface MaterializePreviewResult {
  environmentId: number
  envCode: string
  envName: string
  controlMode: EnvControlMode
  totalRequested: number
  hasChangeCount: number
  noChangeCount: number
  errorCount: number
  highRiskCount: number
  safeCount: number
  items: MaterializePreviewItem[]
}

export interface PublishBatchView {
  id: number
  batchNo: string
  environmentId: number
  envCode: string
  envName: string
  controlMode: EnvControlMode
  execMode: 'DIRECT_EXEC' | 'EXPORT_MANUAL' | string
  remark: string | null
  overallStatus: 'PENDING_VERIFY' | 'READY' | 'COMPLETED' | 'PARTIAL_FAILED' | 'FAILED' | 'CANCELLED' | string
  totalPlans: number
  succeededCount: number
  approvalCount: number
  executingCount: number
  pendingVerifyCount: number
  failedCount: number
  cancelledCount: number
  createdBy: string | null
  createdAt: string | null
  plans: PublishPlanView[]
}

export interface CommitBatchResult {
  batch: PublishBatchView | null
  totalRequested: number
  createdCount: number
  skippedNoDiffCount: number
  failedCount: number
  skippedTables: string[]
  errors: string[]
  execItems: BatchActionItemResult[]
}

import { apiDownload, apiRequest as req, apiUpload } from './http'
import type { ExcelImportResult } from './standards'

export const envApi = {
  listEnvironments: () => req<EnvironmentView[]>('/api/v1/env/environments'),
  createEnvironment: (payload: {
    envCode: string
    envName: string
    sortOrder?: number
    controlMode: EnvControlMode
    description?: string
  }) => req<EnvironmentView>('/api/v1/env/environments', { method: 'POST', body: JSON.stringify(payload) }),
  updateEnvironment: (
    id: number,
    payload: {
      envName: string
      sortOrder?: number
      controlMode: EnvControlMode
      description?: string
    }
  ) => req<EnvironmentView>(`/api/v1/env/environments/${id}`, { method: 'PUT', body: JSON.stringify(payload) }),
  listDatasources: () => req<DatasourceView[]>('/api/v1/env/datasources'),
  testConnection: (payload: { host: string; port: number; username: string; password: string }) =>
    req<ProbeResult>('/api/v1/env/datasources/test', { method: 'POST', body: JSON.stringify(payload) }),
  createDatasource: (payload: { name: string; host: string; port: number; username: string; password: string }) =>
    req<DatasourceView>('/api/v1/env/datasources', { method: 'POST', body: JSON.stringify(payload) }),
  listDbMappings: () => req<DbMappingView[]>('/api/v1/env/db-mappings'),
  upsertDbMapping: (payload: { environmentId: number; logicalDbName: string; datasourceId: number; physicalSchema: string }) =>
    req<DbMappingView>('/api/v1/env/db-mappings', { method: 'PUT', body: JSON.stringify(payload) }),
}

export const modelingApi = {
  listLayers: () => req<LayerView[]>('/api/v1/modeling/layers'),
  createLayer: (payload: { code: string; name: string; enforcementLevel: string; namingTemplate: string; requireWordRoot: boolean }) =>
    req<LayerView>('/api/v1/modeling/layers', { method: 'POST', body: JSON.stringify(payload) }),
  updateLayer: (id: number, payload: { name: string; enforcementLevel: string; namingTemplate: string; requireWordRoot: boolean }) =>
    req<LayerView>(`/api/v1/modeling/layers/${id}`, { method: 'PUT', body: JSON.stringify(payload) }),
  listSubjectAreas: () => req<SubjectAreaView[]>('/api/v1/modeling/subject-areas'),
  createSubjectArea: (payload: { parentId: number | null; code: string; name: string; ownerId: string }) =>
    req<SubjectAreaView>('/api/v1/modeling/subject-areas', { method: 'POST', body: JSON.stringify(payload) }),
  updateSubjectArea: (id: number, payload: { parentId: number | null; name: string; ownerId: string }) =>
    req<SubjectAreaView>(`/api/v1/modeling/subject-areas/${id}`, { method: 'PUT', body: JSON.stringify(payload) }),
  deleteSubjectArea: (id: number) => req<void>(`/api/v1/modeling/subject-areas/${id}`, { method: 'DELETE' }),
  listTables: () => req<ModelTableSummary[]>('/api/v1/modeling/tables'),
  createTable: (payload: Record<string, unknown>) =>
    req<ModelDraftView>('/api/v1/modeling/tables', { method: 'POST', body: JSON.stringify(payload) }),
  getDraft: (id: number) => req<ModelDraftView>(`/api/v1/modeling/tables/${id}/draft`),
  saveDraft: (id: number, payload: Record<string, unknown>) =>
    req<ModelDraftView>(`/api/v1/modeling/tables/${id}/draft`, { method: 'PUT', body: JSON.stringify(payload) }),
  publishVersion: (id: number) =>
    req<ModelVersionSnapshot>(`/api/v1/modeling/tables/${id}/publish`, { method: 'POST' }),
  listVersions: (id: number) => req<ModelVersionSnapshot[]>(`/api/v1/modeling/tables/${id}/versions`),
  previewDdl: (id: number, versionNo?: number | null) =>
    req<DdlPreviewView>(`/api/v1/modeling/tables/${id}/ddl${versionNo ? `?versionNo=${versionNo}` : ''}`),
  downloadModelTemplate: () =>
    apiDownload('/api/v1/modeling/tables/import-template', 'models-import-template.xlsx'),
  importModels: (
    file: File,
    conflictStrategy: 'SKIP' | 'OVERWRITE' = 'SKIP',
    autoPublish = false,
    defaultSubjectAreaId?: number | null
  ) => {
    const fd = new FormData()
    fd.append('file', file)
    const params = new URLSearchParams({
      conflictStrategy,
      autoPublish: String(autoPublish),
    })
    if (defaultSubjectAreaId != null) {
      params.set('defaultSubjectAreaId', String(defaultSubjectAreaId))
    }
    return apiUpload<ExcelImportResult>(`/api/v1/modeling/tables/import?${params.toString()}`, fd)
  },
  listReverseTables: (datasourceId: number, physicalSchema: string) =>
    req<CandidateTableView[]>(`/api/v1/modeling/reverse/tables?datasourceId=${datasourceId}&physicalSchema=${encodeURIComponent(physicalSchema)}`),
  reverseIngest: (payload: Record<string, unknown>) =>
    req<ReverseIngestResult>('/api/v1/modeling/reverse/ingest', { method: 'POST', body: JSON.stringify(payload) }),
  listRelations: () => req<TableRelationView[]>('/api/v1/modeling/relations'),
  createRelation: (payload: Record<string, unknown>) =>
    req<TableRelationView>('/api/v1/modeling/relations', { method: 'POST', body: JSON.stringify(payload) }),
  deleteRelation: (id: number) => req<void>(`/api/v1/modeling/relations/${id}`, { method: 'DELETE' }),
}

export const publishApi = {
  listDeployments: () => req<EnvDeploymentView[]>('/api/v1/publish/deployments'),
  advanceMetadataOnlyDeployment: (payload: {
    modelTableId: number
    modelVersionNo: number
    environmentId: number
  }) =>
    req<EnvDeploymentView>('/api/v1/publish/deployments/metadata-advance', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
  previewMaterialize: (payload: {
    environmentId: number
    items: Array<{ modelTableId: number; modelVersionNo?: number | null }>
  }) =>
    req<MaterializePreviewResult>('/api/v1/publish/preview', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
  listBatches: () => req<PublishBatchView[]>('/api/v1/publish/batches'),
  commitBatch: (payload: {
    environmentId: number
    items: Array<{ modelTableId: number; modelVersionNo?: number | null }>
    action: 'DIRECT_EXEC' | 'EXPORT_SQL'
    remark?: string
    confirmHighRisk?: boolean
  }) =>
    req<CommitBatchResult>('/api/v1/publish/batches/commit', {
      method: 'POST',
      body: JSON.stringify({ ...payload, confirmHighRisk: payload.confirmHighRisk ?? false }),
    }),
  verifyBatch: (batchId: number) =>
    req<BatchPlanActionResult>(`/api/v1/publish/batches/${batchId}/verify`, { method: 'POST' }),
  cancelBatch: (batchId: number) =>
    req<BatchPlanActionResult>(`/api/v1/publish/batches/${batchId}/cancel`, { method: 'POST' }),
  listPlans: () => req<PublishPlanView[]>('/api/v1/publish/plans'),
  createPlan: (payload: { modelTableId: number; modelVersionNo: number; environmentId: number }) =>
    req<PublishPlanView>('/api/v1/publish/plans', { method: 'POST', body: JSON.stringify(payload) }),
  createRollbackPlan: (payload: {
    modelTableId: number
    targetModelVersionNo: number
    environmentId: number
    reason?: string
  }) =>
    req<PublishPlanView>('/api/v1/publish/plans/rollback', { method: 'POST', body: JSON.stringify(payload) }),
  createContinuationPlan: (parentPlanId: number) =>
    req<PublishPlanView>(`/api/v1/publish/plans/${parentPlanId}/continue`, { method: 'POST' }),
  createPlansBatch: (payload: {
    environmentId: number
    items: Array<{ modelTableId: number; modelVersionNo?: number | null }>
    skipIfNoDiff?: boolean
  }) =>
    req<BatchCreatePlanResult>('/api/v1/publish/plans/batch', {
      method: 'POST',
      body: JSON.stringify({ ...payload, skipIfNoDiff: payload.skipIfNoDiff ?? true }),
    }),
  exportPlan: (id: number) => req<PublishPlanView>(`/api/v1/publish/plans/${id}/export`, { method: 'POST' }),
  exportPlansBatch: (planIds: number[]) =>
    req<PublishPlanView[]>('/api/v1/publish/plans/batch-export', { method: 'POST', body: JSON.stringify({ planIds }) }),
  verifyPlan: (id: number) => req<VerificationOutcome>(`/api/v1/publish/plans/${id}/verify`, { method: 'POST' }),
  verifyPlansBatch: (planIds: number[]) =>
    req<BatchPlanActionResult>('/api/v1/publish/plans/batch-verify', { method: 'POST', body: JSON.stringify({ planIds }) }),
  executePlan: (id: number, confirmHighRisk = false) =>
    req<PublishPlanView>(`/api/v1/publish/plans/${id}/execute`, { method: 'POST', body: JSON.stringify({ confirmHighRisk }) }),
  executePlansBatch: (planIds: number[]) =>
    req<BatchPlanActionResult>('/api/v1/publish/plans/batch-execute', { method: 'POST', body: JSON.stringify({ planIds }) }),
  cancelPlan: (id: number) => req<PublishPlanView>(`/api/v1/publish/plans/${id}/cancel`, { method: 'POST' }),
  cancelPlansBatch: (planIds: number[]) =>
    req<BatchPlanActionResult>('/api/v1/publish/plans/batch-cancel', { method: 'POST', body: JSON.stringify({ planIds }) }),
  listTargetLocks: () => req<TargetLockView[]>('/api/v1/publish/locks'),
  clearQuarantine: (id: number, reason: string) =>
    req<void>(`/api/v1/publish/locks/${id}/clear-quarantine`, { method: 'POST', body: JSON.stringify({ reason }) }),
  listAuditReports: () => req<ComplianceReportView[]>('/api/v1/audit/reports'),
  runAudit: (payload: { modelTableId: number; environmentId: number }) =>
    req<ComplianceReportView>('/api/v1/audit/reports/run', { method: 'POST', body: JSON.stringify(payload) }),
  runBatchAudit: (payload: { environmentId: number; subjectAreaId?: number | null }) =>
    req<BatchAuditResult>('/api/v1/audit/reports/run-batch', { method: 'POST', body: JSON.stringify(payload) }),
  reconcileFromLive: (payload: { modelTableId: number; environmentId: number }) =>
    req<ReconcileSummary>('/api/v1/audit/reconcile/from-live', { method: 'POST', body: JSON.stringify(payload) }),
}
