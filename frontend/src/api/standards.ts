export interface WordRoot {
  id: number
  tenantId: number
  cnName: string
  enAbbr: string
  enFull: string
  category: string
  status: string
  updatedAt?: string
}

export interface WordRootPageResult {
  items: WordRoot[]
  total: number
  page: number
  size: number
  filteredTotal: number
  filteredCategoryCounts: Record<string, number>
  totalCategoryCounts: Record<string, number>
}

export interface WordRootCategory {
  id: number
  tenantId: number
  code: string
  name: string
  sortOrder: number
}

export interface TranslationSegment {
  text: string
  matched: boolean
  enAbbr: string | null
  enFull: string | null
  wordRootId: number | null
}

export interface TranslationResult {
  enName: string
  enFullName: string
  matchedRoots: WordRoot[]
  unmatchedSegments: string[]
  segments: TranslationSegment[]
}

export interface Classification {
  id: number
  tenantId: number
  parentId: number | null
  code: string
  name: string
  securityLevel: number
}

export interface CodeSetCategory {
  id: number
  tenantId: number
  parentId: number | null
  code: string
  name: string
  sortOrder: number
}

export interface CodeSetItemInput {
  itemCode: string
  itemLabel: string
  sortOrder: number
}

export interface CodeSetSummary {
  id: number
  categoryId: number | null
  code: string
  name: string
  latestVersion: number
  status: string
  hasDraft: boolean
  draftLockVersion: number | null
}

export interface CodeSetDraftView {
  codeSetId: number
  categoryId: number | null
  code: string
  name: string
  changeSummary: string | null
  items: CodeSetItemInput[]
  lockVersion: number
}

export interface CodeSetVersionSnapshot {
  id: number
  codeSetId: number
  versionNo: number
  code: string
  name: string
  changeSummary: string | null
  publishedBy: string
  publishedAt: string
  items: CodeSetItemInput[]
}

export interface CodeSetReferenceView {
  dataElementId: number
  code: string
  cnName: string
  enName: string
  latestVersion: number
  referencedInDraft: boolean
  draftCodeSetVersion: number | null
  referencedInPublished: boolean
  publishedCodeSetVersion: number | null
  status: string
}

export interface BatchStandardActionItem {
  id: number
  code: string
  name: string
  outcome: 'SUCCEEDED' | 'SKIPPED' | 'FAILED' | string
  message: string
}

export interface BatchStandardPublishResult {
  totalRequested: number
  succeededCount: number
  skippedCount: number
  failedCount: number
  items: BatchStandardActionItem[]
}

export interface DataElementSummary {
  id: number
  subjectAreaId: number | null
  code: string
  cnName: string
  enName: string
  latestVersion: number
  currentClassificationId: number | null
  status: string
  hasDraft: boolean
  draftLockVersion: number | null
  draftModified: boolean
  logicalType?: string | null
  lengthVal?: number | null
  scaleVal?: number | null
  nullableDefault?: boolean | null
}

export interface DataElementDraftView {
  dataElementId: number
  code: string
  subjectAreaId: number | null
  cnName: string
  enName: string
  logicalType: string
  lengthVal: number | null
  scaleVal: number | null
  nullableDefault: boolean
  defaultValue: string | null
  codeSetId: number | null
  codeSetVersion: number | null
  classificationId: number | null
  changeSummary: string | null
  lockVersion: number
}

export interface DataElementVersionSnapshot {
  id: number
  dataElementId: number
  versionNo: number
  code: string
  cnName: string
  enName: string
  subjectAreaId: number | null
  logicalType: string
  lengthVal: number | null
  scaleVal: number | null
  nullableDefault: boolean
  defaultValue: string | null
  codeSetId: number | null
  codeSetVersion: number | null
  classificationId: number | null
  changeSummary: string | null
  publishedBy: string
  publishedAt: string
}

export interface ImpactedModelColumn {
  modelTableId: number
  tableName: string
  colName: string
  pinnedVersion: number
  latestVersion: number
  upgradeTier: 'METADATA_LOSSLESS' | 'COMPATIBLE_WIDEN' | 'BREAKING_MANUAL_ONLY'
  effectiveSecurityLevel: number
  diffSummary: string
}

export interface BatchUpgradeResult {
  upgradedTables: number
  skippedBreakingTables: string[]
}

export interface ExcelImportError {
  rowNo: number
  identifier: string
  message: string
}

export interface ExcelImportResult {
  totalRows: number
  createdCount: number
  updatedCount: number
  skippedCount: number
  failedCount: number
  errors: ExcelImportError[]
}

import { apiDownload, apiRequest as request, apiUpload } from './http'

export const standardsApi = {
  // Word Root Categories
  listWordRootCategories: () => request<WordRootCategory[]>('/api/v1/standards/word-root-categories'),
  createWordRootCategory: (payload: { code: string; name: string; sortOrder?: number }) =>
    request<WordRootCategory>('/api/v1/standards/word-root-categories', { method: 'POST', body: JSON.stringify(payload) }),
  updateWordRootCategory: (id: number, payload: { name: string; sortOrder?: number }) =>
    request<WordRootCategory>(`/api/v1/standards/word-root-categories/${id}`, { method: 'PUT', body: JSON.stringify(payload) }),
  deleteWordRootCategory: (id: number, reassignTo?: string) => {
    const query = reassignTo ? `?reassignTo=${encodeURIComponent(reassignTo)}` : ''
    return request<void>(`/api/v1/standards/word-root-categories/${id}${query}`, { method: 'DELETE' })
  },
  initializeWordRootCategories: () =>
    request<WordRootCategory[]>('/api/v1/standards/word-root-categories/defaults', { method: 'POST' }),
  reorderWordRootCategories: (ids: number[]) =>
    request<void>('/api/v1/standards/word-root-categories/order', { method: 'PUT', body: JSON.stringify({ ids }) }),

  // Word Roots
  listWordRoots: (keyword?: string, category?: string, status?: string) => {
    const params = new URLSearchParams()
    if (keyword) params.set('keyword', keyword)
    if (category && category !== 'ALL') params.set('category', category)
    if (status && status !== 'ALL') params.set('status', status)
    const qs = params.toString()
    return request<WordRoot[]>(`/api/v1/standards/word-roots${qs ? `?${qs}` : ''}`)
  },
  pageWordRoots: (opts: { keyword?: string; category?: string; status?: string; page?: number; size?: number }) => {
    const params = new URLSearchParams()
    if (opts.keyword) params.set('keyword', opts.keyword)
    if (opts.category && opts.category !== 'ALL') params.set('category', opts.category)
    if (opts.status && opts.status !== 'ALL') params.set('status', opts.status)
    if (opts.page != null) params.set('page', String(opts.page))
    if (opts.size != null) params.set('size', String(opts.size))
    const qs = params.toString()
    return request<WordRootPageResult>(`/api/v1/standards/word-roots/page${qs ? `?${qs}` : ''}`)
  },
  createWordRoot: (payload: { cnName: string; enAbbr: string; enFull: string; category?: string; status?: string }) =>
    request<WordRoot>('/api/v1/standards/word-roots', { method: 'POST', body: JSON.stringify(payload) }),
  updateWordRoot: (id: number, payload: { cnName: string; enAbbr?: string; enFull: string; category?: string }) =>
    request<WordRoot>(`/api/v1/standards/word-roots/${id}`, { method: 'PUT', body: JSON.stringify(payload) }),
  deleteWordRoot: (id: number) =>
    request<void>(`/api/v1/standards/word-roots/${id}`, { method: 'DELETE' }),
  updateWordRootStatus: (id: number, status: string) =>
    request<WordRoot>(`/api/v1/standards/word-roots/${id}/status`, { method: 'PATCH', body: JSON.stringify({ status }) }),
  updateWordRootCategoryAssignment: (id: number, category: string) =>
    request<WordRoot>(`/api/v1/standards/word-roots/${id}/category`, { method: 'PATCH', body: JSON.stringify({ category }) }),
  batchPublishWordRoots: (ids: number[]) =>
    request<BatchStandardPublishResult>('/api/v1/standards/word-roots/batch-publish', {
      method: 'POST',
      body: JSON.stringify({ ids }),
    }),
  translatePhrase: (chinesePhrase: string) =>
    request<TranslationResult>('/api/v1/standards/word-roots/translate', {
      method: 'POST',
      body: JSON.stringify({ chinesePhrase }),
    }),
  downloadWordRootTemplate: () =>
    apiDownload('/api/v1/standards/word-roots/import-template', 'word-roots-import-template.xlsx'),
  importWordRoots: (file: File, conflictStrategy: 'SKIP' | 'OVERWRITE' = 'SKIP') => {
    const fd = new FormData()
    fd.append('file', file)
    return apiUpload<ExcelImportResult>(
      `/api/v1/standards/word-roots/import?conflictStrategy=${encodeURIComponent(conflictStrategy)}`,
      fd
    )
  },

  // Classifications
  listClassifications: () => request<Classification[]>('/api/v1/standards/classifications'),
  createClassification: (payload: { parentId?: number | null; code: string; name: string; securityLevel: number }) =>
    request<Classification>('/api/v1/standards/classifications', { method: 'POST', body: JSON.stringify(payload) }),

  // Code Set Categories
  listCodeSetCategories: () => request<CodeSetCategory[]>('/api/v1/standards/code-set-categories'),
  createCodeSetCategory: (payload: { parentId?: number | null; code: string; name: string; sortOrder?: number }) =>
    request<CodeSetCategory>('/api/v1/standards/code-set-categories', { method: 'POST', body: JSON.stringify(payload) }),
  updateCodeSetCategory: (id: number, payload: { parentId?: number | null; name: string; sortOrder?: number }) =>
    request<CodeSetCategory>(`/api/v1/standards/code-set-categories/${id}`, { method: 'PUT', body: JSON.stringify(payload) }),
  deleteCodeSetCategory: (id: number) =>
    request<void>(`/api/v1/standards/code-set-categories/${id}`, { method: 'DELETE' }),

  // Code Sets
  listCodeSets: () => request<CodeSetSummary[]>('/api/v1/standards/code-sets'),
  createCodeSet: (payload: { categoryId?: number | null; code: string; name: string; items: CodeSetItemInput[]; changeSummary?: string }) =>
    request<CodeSetDraftView>('/api/v1/standards/code-sets', { method: 'POST', body: JSON.stringify(payload) }),
  getCodeSetDraft: (id: number) => request<CodeSetDraftView>(`/api/v1/standards/code-sets/${id}/draft`),
  saveCodeSetDraft: (id: number, payload: { categoryId?: number | null; name: string; items: CodeSetItemInput[]; changeSummary?: string; lockVersion: number }) =>
    request<CodeSetDraftView>(`/api/v1/standards/code-sets/${id}/draft`, { method: 'PUT', body: JSON.stringify(payload) }),
  publishCodeSet: (id: number) =>
    request<CodeSetVersionSnapshot>(`/api/v1/standards/code-sets/${id}/publish`, { method: 'POST' }),
  batchPublishCodeSets: (ids: number[]) =>
    request<BatchStandardPublishResult>('/api/v1/standards/code-sets/batch-publish', {
      method: 'POST',
      body: JSON.stringify({ ids }),
    }),
  listCodeSetVersions: (id: number) =>
    request<CodeSetVersionSnapshot[]>(`/api/v1/standards/code-sets/${id}/versions`),
  listCodeSetReferences: (id: number) =>
    request<CodeSetReferenceView[]>(`/api/v1/standards/code-sets/${id}/references`),
  downloadCodeSetTemplate: () =>
    apiDownload('/api/v1/standards/code-sets/import-template', 'code-sets-import-template.xlsx'),
  importCodeSets: (file: File, conflictStrategy: 'SKIP' | 'OVERWRITE' = 'SKIP', autoPublish = false) => {
    const fd = new FormData()
    fd.append('file', file)
    return apiUpload<ExcelImportResult>(
      `/api/v1/standards/code-sets/import?conflictStrategy=${encodeURIComponent(conflictStrategy)}&autoPublish=${autoPublish}`,
      fd
    )
  },

  // Data Elements
  listDataElements: (keyword?: string) =>
    request<DataElementSummary[]>(`/api/v1/standards/data-elements${keyword ? `?keyword=${encodeURIComponent(keyword)}` : ''}`),
  createDataElement: (payload: Record<string, unknown>) =>
    request<DataElementDraftView>('/api/v1/standards/data-elements', { method: 'POST', body: JSON.stringify(payload) }),
  getDataElementDraft: (id: number) => request<DataElementDraftView>(`/api/v1/standards/data-elements/${id}/draft`),
  saveDataElementDraft: (id: number, payload: Record<string, unknown>) =>
    request<DataElementDraftView>(`/api/v1/standards/data-elements/${id}/draft`, { method: 'PUT', body: JSON.stringify(payload) }),
  publishDataElement: (id: number) =>
    request<DataElementVersionSnapshot>(`/api/v1/standards/data-elements/${id}/publish`, { method: 'POST' }),
  batchPublishDataElements: (ids: number[]) =>
    request<BatchStandardPublishResult>('/api/v1/standards/data-elements/batch-publish', {
      method: 'POST',
      body: JSON.stringify({ ids }),
    }),
  listDataElementVersions: (id: number) =>
    request<DataElementVersionSnapshot[]>(`/api/v1/standards/data-elements/${id}/versions`),
  analyzeDataElementImpact: (id: number) =>
    request<ImpactedModelColumn[]>(`/api/v1/standards/data-elements/${id}/impact`),
  batchUpgradeDataElement: (id: number, modelTableIds: number[]) =>
    request<BatchUpgradeResult>(`/api/v1/standards/data-elements/${id}/batch-upgrade`, {
      method: 'POST',
      body: JSON.stringify({ modelTableIds }),
    }),
  downloadDataElementTemplate: () =>
    apiDownload('/api/v1/standards/data-elements/import-template', 'data-elements-import-template.xlsx'),
  importDataElements: (file: File, conflictStrategy: 'SKIP' | 'OVERWRITE' = 'SKIP', autoPublish = false) => {
    const fd = new FormData()
    fd.append('file', file)
    return apiUpload<ExcelImportResult>(
      `/api/v1/standards/data-elements/import?conflictStrategy=${encodeURIComponent(conflictStrategy)}&autoPublish=${autoPublish}`,
      fd
    )
  },
}
