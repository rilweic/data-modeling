<script setup lang="ts">
import { ArrowLeft, Close, Connection, Delete, Link, List, Plus, Promotion, Search, Upload } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  envApi,
  modelingApi,
  publishApi,
  type CandidateTableView,
  type DatasourceView,
  type DbMappingView,
  type EnvDeploymentView,
  type EnvironmentView,
  type LayerView,
  type ModelColumnInput,
  type ModelIndexInput,
  type ModelTableSummary,
  type SubjectAreaView,
  type TableRelationView,
} from '../../api/modeling'
import {
  standardsApi,
  type Classification,
  type DataElementSummary,
  type DataElementVersionSnapshot,
} from '../../api/standards'
import DataElementPickerDialog from '../../components/DataElementPickerDialog.vue'
import DomainRelationGraph from '../../components/DomainRelationGraph.vue'
import ExcelImportDrawer from '../../components/ExcelImportDrawer.vue'
import MaterializeWizardDialog from '../../components/MaterializeWizardDialog.vue'
import PageHeader, { type HeaderCrumb } from '../../components/PageHeader.vue'
import SubjectAreaSidebar, { type DomainSelection } from '../../components/SubjectAreaSidebar.vue'
import SubjectAreaTreeSelect from '../../components/SubjectAreaTreeSelect.vue'
import { usePermissions } from '../../utils/rbac'

const route = useRoute()
const router = useRouter()
const perms = usePermissions()
const mysqlTypes = ['bigint', 'int', 'varchar', 'decimal', 'tinyint(1)', 'datetime', 'timestamp', 'date', 'text', 'json']

const loading = ref(false)
const mode = ref<'list' | 'form' | 'reverse'>('list')
const viewMode = ref<'table' | 'graph'>('table')
const importDrawerVisible = ref(false)
const selectedTables = ref<ModelTableSummary[]>([])
const tables = ref<ModelTableSummary[]>([])
const relations = ref<TableRelationView[]>([])
const layers = ref<LayerView[]>([])
const subjectAreas = ref<SubjectAreaView[]>([])
const allDataElements = ref<DataElementSummary[]>([])
const classifications = ref<Classification[]>([])
const dbMappings = ref<DbMappingView[]>([])
const deployments = ref<EnvDeploymentView[]>([])
const environments = ref<EnvironmentView[]>([])

const dePicker = reactive({
  visible: false,
  targetCol: null as ModelColumnInput | null,
  targetIndex: -1,
})

const dataElementMap = computed(() => {
  const m = new Map<number, DataElementSummary>()
  for (const de of allDataElements.value) m.set(de.id, de)
  return m
})

function getBoundDataElement(col: ModelColumnInput): DataElementSummary | null {
  if (!col.dataElementId) return null
  return dataElementMap.value.get(col.dataElementId) ?? null
}

function hasNewerDeVersion(col: ModelColumnInput): boolean {
  const de = getBoundDataElement(col)
  if (!de || de.status === 'DEPRECATED' || !col.dataElementVersion) return false
  return de.latestVersion > col.dataElementVersion
}

function openDataElementPicker(col: ModelColumnInput, index: number) {
  dePicker.targetCol = col
  dePicker.targetIndex = index
  dePicker.visible = true
  standardsApi
    .listDataElements()
    .then((list) => {
      allDataElements.value = list
    })
    .catch(() => {
      // keep existing list if refresh fails
    })
}

function onPickDataElement(de: DataElementSummary) {
  if (!dePicker.targetCol) return
  bindDataElement(dePicker.targetCol, de.id)
}

function onUnbindFromPicker() {
  if (!dePicker.targetCol) return
  bindDataElement(dePicker.targetCol, null)
}

const wizardState = reactive({
  visible: false,
  initialEnvId: null as number | null,
  initialSubjectAreaId: null as number | null,
  initialTableIds: [] as number[],
  initialCustomVersions: {} as Record<number, number>,
})

// Left tree & right filter state
const selectedDomain = ref<DomainSelection>('ALL')
const selectedLayerId = ref<'ALL' | number>('ALL')
const tableKeyword = ref('')

const deVersionCache = reactive<Record<string, DataElementVersionSnapshot>>({})

const saving = ref(false)
const editingId = ref<number | null>(null)
const form = reactive({
  subjectAreaId: null as number | null,
  layerId: 2,
  logicalDbName: 'dw_core',
  tableName: '',
  cnName: '',
  tableType: 'FACT',
  bizDescription: '',
  dbComment: '',
  lockVersion: 1,
  columns: [] as ModelColumnInput[],
  indexes: [] as ModelIndexInput[],
})

const datasources = ref<DatasourceView[]>([])
const reverseState = reactive({
  scanning: false,
  datasourceId: null as number | null,
  physicalSchema: 'dw_demo_dev',
  logicalDbName: 'dw_core',
  layerId: 1,
  subjectAreaId: null as number | null,
  candidates: [] as CandidateTableView[],
})

const domainMap = computed(() => {
  const m = new Map<number, SubjectAreaView>()
  for (const sa of subjectAreas.value) m.set(sa.id, sa)
  return m
})

function collectDescendantIds(domainId: number): Set<number> {
  const ids = new Set<number>([domainId])
  let added = true
  while (added) {
    added = false
    for (const sa of subjectAreas.value) {
      if (sa.parentId !== null && ids.has(sa.parentId) && !ids.has(sa.id)) {
        ids.add(sa.id)
        added = true
      }
    }
  }
  return ids
}

function domainTreeTableCount(domainId: number): number {
  const ids = collectDescendantIds(domainId)
  return tables.value.filter((t) => t.subjectAreaId !== null && ids.has(t.subjectAreaId)).length
}

const unassignedCount = computed(() => tables.value.filter((t) => t.subjectAreaId === null).length)

const currentDomainObj = computed<SubjectAreaView | null>(() => {
  if (typeof selectedDomain.value !== 'number') return null
  return domainMap.value.get(selectedDomain.value) ?? null
})

function domainPathLabel(domainId: number | null): string {
  if (!domainId) return '未归属域'
  const parts: string[] = []
  let cur: SubjectAreaView | undefined = domainMap.value.get(domainId)
  const guard = new Set<number>()
  while (cur && !guard.has(cur.id)) {
    guard.add(cur.id)
    parts.unshift(cur.name)
    cur = cur.parentId ? domainMap.value.get(cur.parentId) : undefined
  }
  return parts.join(' / ') || `#${domainId}`
}

const domainScopedTables = computed(() => {
  if (selectedDomain.value === 'ALL') return tables.value
  if (selectedDomain.value === 'UNASSIGNED') return tables.value.filter((t) => t.subjectAreaId === null)
  const ids = collectDescendantIds(selectedDomain.value)
  return tables.value.filter((t) => t.subjectAreaId !== null && ids.has(t.subjectAreaId))
})

const filteredTables = computed(() => {
  const kw = tableKeyword.value.trim().toLowerCase()
  return domainScopedTables.value.filter((t) => {
    if (selectedLayerId.value !== 'ALL' && t.layerId !== selectedLayerId.value) return false
    if (kw && !t.tableName.toLowerCase().includes(kw) && !t.cnName.toLowerCase().includes(kw)) return false
    return true
  })
})

function layerCountInDomain(layerId: number): number {
  return domainScopedTables.value.filter((t) => t.layerId === layerId).length
}

const listHeaderTitle = computed(() => {
  if (selectedDomain.value === 'ALL') return '全部模型'
  if (selectedDomain.value === 'UNASSIGNED') return '未归属域模型'
  return domainPathLabel(selectedDomain.value)
})

const listHeaderDesc = computed(() => {
  if (currentDomainObj.value) {
    const owner = currentDomainObj.value.ownerId ? ` · 负责人：${currentDomainObj.value.ownerId}` : ''
    return `主题域编码 ${currentDomainObj.value.code}${owner} · 当前展示 ${filteredTables.value.length} 张模型表`
  }
  if (selectedDomain.value === 'UNASSIGNED') {
    return '尚未归属到业务主题域的模型表（如贴源表或刚逆向纳管的存量表），编辑草稿即可指定主题域'
  }
  return `全工作空间共 ${tables.value.length} 张模型表，可在左侧选择主题域后按域聚焦建模`
})

const formCrumbs = computed<HeaderCrumb[]>(() => {
  const crumbs: HeaderCrumb[] = [{ label: '模型设计', clickable: true }]
  if (form.subjectAreaId) {
    crumbs.push({ label: domainPathLabel(form.subjectAreaId), clickable: true })
  }
  if (editingId.value) {
    crumbs.push({ label: form.tableName || '模型表' }, { label: '编辑草稿' })
  } else {
    crumbs.push({ label: '新建模型表' })
  }
  return crumbs
})

const reverseCrumbs = computed<HeaderCrumb[]>(() => {
  const crumbs: HeaderCrumb[] = [{ label: '模型设计', clickable: true }]
  if (reverseState.subjectAreaId) {
    crumbs.push({ label: domainPathLabel(reverseState.subjectAreaId), clickable: true })
  }
  crumbs.push({ label: '逆向纳管存量表' })
  return crumbs
})

const boundColumnsCount = computed(() => form.columns.filter((c) => c.dataElementId !== null).length)
const missingOverrideCount = computed(
  () => form.columns.filter((c) => isWidenedOverride(c) && !c.overrideReason?.trim()).length
)

function handleCrumbClick(index: number) {
  if (index === 0) {
    mode.value = 'list'
  } else if (index === 1) {
    if (mode.value === 'form' && form.subjectAreaId) selectedDomain.value = form.subjectAreaId
    if (mode.value === 'reverse' && reverseState.subjectAreaId) selectedDomain.value = reverseState.subjectAreaId
    mode.value = 'list'
  }
}

function emptyCol(order: number): ModelColumnInput {
  return {
    colOrder: order,
    colName: '',
    cnName: '',
    physicalType: 'varchar',
    lengthVal: 64,
    scaleVal: null,
    unsignedFlag: false,
    nullable: true,
    isPk: false,
    autoIncrement: false,
    defaultKind: 'NONE',
    defaultValue: null,
    onUpdateCurrentTs: false,
    bizDescription: '',
    dbComment: '',
    dataElementId: null,
    dataElementVersion: null,
    localClassificationId: null,
    overrideReason: '',
  }
}

function needsLength(physicalType: string) {
  return ['varchar', 'decimal', 'datetime', 'timestamp'].includes((physicalType || '').toLowerCase())
}

function needsScale(physicalType: string) {
  return (physicalType || '').toLowerCase() === 'decimal'
}

function onPhysicalTypeChange(row: ModelColumnInput) {
  if (!needsLength(row.physicalType)) {
    row.lengthVal = null
    row.scaleVal = null
  } else if (!needsScale(row.physicalType)) {
    row.scaleVal = null
  }
}

function onPkChange(row: ModelColumnInput) {
  if (row.isPk) {
    row.nullable = false
  }
}

function getBoundSnapshot(col: ModelColumnInput): DataElementVersionSnapshot | null {
  if (!col.dataElementId || !col.dataElementVersion) return null
  return deVersionCache[`${col.dataElementId}:${col.dataElementVersion}`] ?? null
}

function isWidenedOverride(col: ModelColumnInput): boolean {
  const snap = getBoundSnapshot(col)
  if (!snap) return false
  const lenWidened = snap.lengthVal !== null && col.lengthVal !== null && col.lengthVal > snap.lengthVal
  const scaleWidened = snap.scaleVal !== null && col.scaleVal !== null && col.scaleVal > snap.scaleVal
  return lenWidened || scaleWidened
}

function isNarrowedConflict(col: ModelColumnInput): boolean {
  const snap = getBoundSnapshot(col)
  if (!snap) return false
  return snap.lengthVal !== null && col.lengthVal !== null && col.lengthVal < snap.lengthVal
}

function hasColContent(col: ModelColumnInput): boolean {
  return Boolean(col.colName?.trim() || col.cnName?.trim() || col.dataElementId)
}

function removeColumn(index: number) {
  form.columns.splice(index, 1)
}

function addIndex() {
  const nextOrder = form.indexes.length + 1
  form.indexes.push({
    idxOrder: nextOrder,
    indexName: `idx_${form.tableName ? form.tableName.slice(0, 20) : 'tbl'}_${nextOrder}`,
    uniqueFlag: false,
    columns: [],
    comment: '',
  })
}

function removeIndex(index: number) {
  form.indexes.splice(index, 1)
}

function setIndexColumns(idx: ModelIndexInput, colNames: string[]) {
  const prevMap = new Map(idx.columns.map((c) => [c.colName, c.prefixLength]))
  idx.columns = colNames.map((name) => ({ colName: name, prefixLength: prevMap.get(name) ?? null }))
}

async function ensureDeVersionsCached(cols: ModelColumnInput[]) {
  const uniqueIds = Array.from(
    new Set(cols.map((c) => c.dataElementId).filter((id): id is number => id !== null))
  )
  await Promise.all(
    uniqueIds.map(async (deId) => {
      try {
        const vers = await standardsApi.listDataElementVersions(deId)
        for (const v of vers) {
          deVersionCache[`${deId}:${v.versionNo}`] = v
        }
      } catch {
        // ignore cache warm error
      }
    })
  )
}

const logicalDbOptions = computed(() => {
  const set = new Set<string>()
  for (const m of dbMappings.value) set.add(m.logicalDbName)
  if (!set.size) set.add('dw_core')
  return Array.from(set)
})

const formDbMappingPreview = computed(() => {
  const matches = dbMappings.value.filter((m) => m.logicalDbName === form.logicalDbName)
  if (!matches.length) return '当前逻辑库尚未配置环境映射，需到「数据源与环境」绑定物理库后方可发布'
  return matches.map((m) => `${m.envCode} → ${m.physicalSchema}`).join('  ·  ')
})

function deploymentsForTable(tableId: number): EnvDeploymentView[] {
  return deployments.value.filter((d) => d.modelTableId === tableId)
}

function openDetail(row: ModelTableSummary) {
  router.push(`/modeling/tables/${row.id}`)
}

const publishedTables = computed(() => tables.value.filter((t) => t.latestPublishedVersion > 0))
const selectedPublishedTables = computed(() => selectedTables.value.filter((t) => t.latestPublishedVersion > 0))

function openMaterializeWizard() {
  if (!publishedTables.value.length) {
    ElMessage.warning('暂无已定版的模型表，请先对模型表定版后再物化')
    return
  }
  wizardState.initialEnvId = null
  wizardState.initialSubjectAreaId = typeof selectedDomain.value === 'number' ? selectedDomain.value : null
  wizardState.initialTableIds = []
  wizardState.initialCustomVersions = {}
  wizardState.visible = true
}

function goPublishTable(row: ModelTableSummary) {
  wizardState.initialEnvId = null
  wizardState.initialSubjectAreaId = null
  wizardState.initialTableIds = [row.id]
  wizardState.initialCustomVersions = { [row.id]: row.latestPublishedVersion || 1 }
  wizardState.visible = true
}

function goBatchMaterialize() {
  if (!selectedPublishedTables.value.length) {
    ElMessage.warning('所选模型表均尚未定版，请先定版后再发起物化')
    return
  }
  wizardState.initialEnvId = null
  wizardState.initialSubjectAreaId = null
  wizardState.initialTableIds = selectedPublishedTables.value.map((t) => t.id)
  wizardState.initialCustomVersions = {}
  wizardState.visible = true
}

async function load() {
  loading.value = true
  try {
    const [tList, lList, saList, deList, classList, rList, mapList, depList, envList] = await Promise.all([
      modelingApi.listTables(),
      modelingApi.listLayers(),
      modelingApi.listSubjectAreas(),
      standardsApi.listDataElements(),
      standardsApi.listClassifications(),
      modelingApi.listRelations(),
      envApi.listDbMappings(),
      publishApi.listDeployments(),
      envApi.listEnvironments(),
    ])
    tables.value = tList
    layers.value = lList
    subjectAreas.value = saList
    allDataElements.value = deList
    classifications.value = classList
    relations.value = rList
    dbMappings.value = mapList
    deployments.value = depList
    environments.value = envList

    // Handle deep-link query params (?editTableId=X)
    const editId = Number(route.query.editTableId)
    if (editId && !Number.isNaN(editId)) {
      const target = tList.find((t) => t.id === editId)
      if (target) {
        router.replace({ path: '/modeling' })
        openEdit(target)
      }
    }
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    loading.value = false
  }
}

async function loadRelations() {
  try {
    relations.value = await modelingApi.listRelations()
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

function openCreate() {
  editingId.value = null
  const defaultDomain =
    typeof selectedDomain.value === 'number'
      ? selectedDomain.value
      : selectedDomain.value === 'UNASSIGNED'
        ? null
        : subjectAreas.value[0]?.id ?? null
  const defaultLayer =
    typeof selectedLayerId.value === 'number'
      ? selectedLayerId.value
      : layers.value.find((l) => l.code === 'DWD')?.id ?? layers.value[0]?.id ?? 1

  Object.assign(form, {
    subjectAreaId: defaultDomain,
    layerId: defaultLayer,
    logicalDbName: 'dw_core',
    tableName: '',
    cnName: '',
    tableType: 'FACT',
    bizDescription: '',
    dbComment: '',
    lockVersion: 1,
    columns: [
      {
        ...emptyCol(1),
        colName: 'id',
        cnName: '主键ID',
        physicalType: 'bigint',
        lengthVal: null,
        nullable: false,
        isPk: true,
        autoIncrement: true,
        dbComment: '主键ID',
      },
    ],
    indexes: [],
  })
  mode.value = 'form'
}

async function openEdit(row: ModelTableSummary) {
  try {
    const draft = await modelingApi.getDraft(row.id)
    editingId.value = row.id
    Object.assign(form, {
      subjectAreaId: draft.subjectAreaId,
      layerId: draft.layerId,
      logicalDbName: draft.logicalDbName,
      tableName: draft.tableName,
      cnName: draft.cnName,
      tableType: draft.tableType,
      bizDescription: draft.bizDescription ?? '',
      dbComment: draft.dbComment ?? '',
      lockVersion: draft.lockVersion,
      columns: draft.columns.map((c) => ({ ...c })),
      indexes: (draft.indexes ?? []).map((idx) => ({
        ...idx,
        columns: (idx.columns ?? []).map((ic) => ({ ...ic })),
      })),
    })
    mode.value = 'form'
    ensureDeVersionsCached(form.columns)
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

async function openReverse() {
  datasources.value = await envApi.listDatasources()
  if (datasources.value.length && !reverseState.datasourceId) {
    reverseState.datasourceId = datasources.value[0].id
  }
  reverseState.subjectAreaId = typeof selectedDomain.value === 'number' ? selectedDomain.value : null
  if (typeof selectedLayerId.value === 'number') {
    reverseState.layerId = selectedLayerId.value
  }
  mode.value = 'reverse'
}

async function scanReverseTables() {
  if (!reverseState.datasourceId || !reverseState.physicalSchema.trim()) {
    ElMessage.warning('请选择数据源并填写物理库名')
    return
  }
  reverseState.scanning = true
  try {
    reverseState.candidates = await modelingApi.listReverseTables(reverseState.datasourceId, reverseState.physicalSchema)
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    reverseState.scanning = false
  }
}

async function ingestCandidate(tableName: string) {
  try {
    const res = await modelingApi.reverseIngest({
      datasourceId: reverseState.datasourceId,
      environmentId: 1,
      physicalSchema: reverseState.physicalSchema,
      tableName,
      layerId: reverseState.layerId,
      subjectAreaId: reverseState.subjectAreaId,
      logicalDbName: reverseState.logicalDbName,
    })
    ElMessage.success(`已逆向纳管 ${tableName}（共 ${res.totalColumns} 列，自动匹配数据元 ${res.autoMatchedDataElements} 列）`)
    scanReverseTables()
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

async function bindDataElement(col: ModelColumnInput, deId: number | null) {
  if (!deId) {
    col.dataElementId = null
    col.dataElementVersion = null
    col.overrideReason = ''
    return
  }
  try {
    const vers = await standardsApi.listDataElementVersions(deId)
    const latest = vers[0]
    if (!latest) return
    for (const v of vers) {
      deVersionCache[`${deId}:${v.versionNo}`] = v
    }
    col.dataElementId = deId
    col.dataElementVersion = latest.versionNo
    col.colName = latest.enName
    col.cnName = latest.cnName
    col.dbComment = latest.cnName
    col.nullable = col.isPk ? false : latest.nullableDefault
    col.lengthVal = latest.lengthVal
    col.scaleVal = latest.scaleVal
    col.overrideReason = ''
    const map: Record<string, string> = {
      STRING: 'varchar',
      TEXT: 'text',
      INT: 'int',
      BIGINT: 'bigint',
      DECIMAL: 'decimal',
      DOUBLE: 'double',
      BOOLEAN: 'tinyint(1)',
      DATE: 'date',
      DATETIME: 'datetime',
      TIMESTAMP: 'timestamp',
      JSON: 'json',
    }
    col.physicalType = map[latest.logicalType] ?? 'varchar'
    ElMessage.success(`已绑定并继承数据元 ${latest.code} v${latest.versionNo}`)
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

async function saveDraft(andPublish = false) {
  if (!form.tableName.trim() || !form.cnName.trim()) {
    ElMessage.warning('请填写模型表名与中文名')
    return
  }
  if (missingOverrideCount.value > 0) {
    ElMessage.warning(`有 ${missingOverrideCount.value} 个放宽长度/精度的字段未填写豁免原因，请展开对应行补充`)
    return
  }
  saving.value = true
  try {
    form.columns.forEach((c, idx) => (c.colOrder = idx + 1))
    form.indexes.forEach((idx, i) => (idx.idxOrder = i + 1))
    const payload = {
      subjectAreaId: form.subjectAreaId,
      layerId: form.layerId,
      logicalDbName: form.logicalDbName,
      tableName: form.tableName,
      cnName: form.cnName,
      tableType: form.tableType,
      bizDescription: form.bizDescription,
      dbComment: form.dbComment,
      lockVersion: form.lockVersion,
      columns: form.columns,
      indexes: form.indexes,
    }
    const saved = editingId.value
      ? await modelingApi.saveDraft(editingId.value, payload)
      : await modelingApi.createTable(payload)

    if (andPublish) {
      try {
        const ver = await modelingApi.publishVersion(saved.modelTableId)
        ElMessage.success(`草稿已保存并定版为快照 v${ver.versionNo}（${ver.changeType === 'DDL_CHANGE' ? '结构变更' : '元数据变更'}）`)
      } catch (pubErr: any) {
        if (String(pubErr?.message ?? '').includes('无需重复定版')) {
          ElMessage.info('草稿与最新定版完全一致，无变更，无需重复定版')
        } else {
          throw pubErr
        }
      }
    } else {
      ElMessage.success('模型草稿已保存')
    }
    if (form.subjectAreaId) selectedDomain.value = form.subjectAreaId
    mode.value = 'list'
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    saving.value = false
  }
}

async function publish(row: ModelTableSummary) {
  try {
    await ElMessageBox.confirm(`确认将模型表「${row.tableName}」定版为不可变快照 v${row.latestPublishedVersion + 1}？`, '定版模型快照', {
      type: 'info',
    })
  } catch {
    return
  }
  try {
    const ver = await modelingApi.publishVersion(row.id)
    ElMessage.success(`已定版 v${ver.versionNo}（${ver.changeType}）`)
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

function openVersions(row: ModelTableSummary) {
  router.push({ path: `/modeling/tables/${row.id}`, query: { tab: 'versions' } })
}

onMounted(load)
</script>

<template>
  <div v-if="mode === 'list'" class="modeling-workspace" v-loading="loading">
    <SubjectAreaSidebar
      v-model="selectedDomain"
      :subject-areas="subjectAreas"
      all-label="全部模型"
      :total-count="tables.length"
      :unassigned-count="unassignedCount"
      :count-for-domain="domainTreeTableCount"
    />

    <el-card shadow="never" class="table-panel">
      <PageHeader :title="listHeaderTitle" :description="listHeaderDesc">
        <template v-if="perms.canManageModels.value">
          <el-button :icon="Upload" @click="importDrawerVisible = true">Excel 导入</el-button>
          <el-button @click="openReverse">逆向纳管</el-button>
          <el-button
            type="success"
            plain
            :icon="Promotion"
            :disabled="!publishedTables.length"
            @click="openMaterializeWizard"
          >
            物化模型
          </el-button>
          <el-button type="primary" :icon="Plus" @click="openCreate">
            {{ currentDomainObj ? `在「${currentDomainObj.name}」新建模型` : '新建模型表' }}
          </el-button>
        </template>
      </PageHeader>

      <div class="toolbar">
        <div class="toolbar-filters">
          <div class="layer-tabs" role="tablist" aria-label="按分层筛选">
            <button
              type="button"
              class="layer-tab"
              :class="{ active: selectedLayerId === 'ALL' }"
              @click="selectedLayerId = 'ALL'"
            >
              全部分层 <span class="tab-cnt">{{ domainScopedTables.length }}</span>
            </button>
            <button
              v-for="l in layers"
              :key="l.id"
              type="button"
              class="layer-tab"
              :class="{ active: selectedLayerId === l.id }"
              @click="selectedLayerId = l.id"
            >
              {{ l.code }} <span class="tab-cnt">{{ layerCountInDomain(l.id) }}</span>
            </button>
          </div>
        </div>
        <div style="display: flex; align-items: center; gap: 10px">
          <el-input
            v-model="tableKeyword"
            placeholder="搜索表名或中文名"
            :prefix-icon="Search"
            clearable
            style="width: 210px"
          />
          <el-button-group>
            <el-button :type="viewMode === 'table' ? 'primary' : 'default'" :icon="List" @click="viewMode = 'table'">
              列表
            </el-button>
            <el-button :type="viewMode === 'graph' ? 'primary' : 'default'" :icon="Connection" @click="viewMode = 'graph'">
              关系图
            </el-button>
          </el-button-group>
        </div>
      </div>

      <DomainRelationGraph
        v-if="viewMode === 'graph'"
        :scoped-tables="filteredTables"
        :all-tables="tables"
        :relations="relations"
        @refresh="loadRelations"
        @edit-table="openEdit"
      />

      <el-empty
        v-else-if="!filteredTables.length"
        :description="currentDomainObj ? `主题域「${currentDomainObj.name}」下暂无符合条件的模型表` : '暂无符合条件的模型表'"
      >
        <el-button type="primary" :icon="Plus" @click="openCreate">立即新建模型表</el-button>
      </el-empty>

      <div v-if="viewMode === 'table' && perms.canManageModels.value && selectedTables.length" class="model-batch-bar">
        <span>
          已选 <strong>{{ selectedTables.length }}</strong> 张模型表（其中已定版 {{ selectedPublishedTables.length }} 张）
        </span>
        <el-button
          size="small"
          type="primary"
          :disabled="!selectedPublishedTables.length"
          @click="goBatchMaterialize"
        >
          批量发起物化 ({{ selectedPublishedTables.length }})
        </el-button>
      </div>

      <el-table
        v-if="viewMode === 'table' && filteredTables.length"
        :data="filteredTables"
        @selection-change="(rows: ModelTableSummary[]) => (selectedTables = rows)"
      >
        <el-table-column v-if="perms.canManageModels.value" type="selection" width="44" />
        <el-table-column prop="layerCode" label="分层" width="76">
          <template #default="{ row }"><el-tag effect="light">{{ row.layerCode }}</el-tag></template>
        </el-table-column>
        <el-table-column prop="tableName" label="表名与所属域" min-width="210">
          <template #default="{ row }">
            <div>
              <el-button link type="primary" class="table-name-link" @click="openDetail(row)">
                <code>{{ row.tableName }}</code>
              </el-button>
            </div>
            <div class="table-domain-sub">
              {{ domainPathLabel(row.subjectAreaId) }} · {{ row.logicalDbName }}
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="cnName" label="中文名" min-width="130" show-overflow-tooltip />
        <el-table-column label="设计定版" width="132">
          <template #default="{ row }">
            <div style="display: flex; align-items: center; gap: 4px; flex-wrap: wrap">
              <el-tag v-if="row.latestPublishedVersion > 0" type="success" effect="light">
                v{{ row.latestPublishedVersion }}
              </el-tag>
              <el-tag v-else type="info" effect="light">草稿</el-tag>
              <el-tag
                v-if="row.latestPublishedVersion > 0 && row.hasUnpublishedChanges"
                type="warning"
                size="small"
                effect="plain"
              >
                待定版
              </el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="各环境部署" min-width="150">
          <template #default="{ row }">
            <div v-if="deploymentsForTable(row.id).length" class="deploy-pills">
              <el-tag
                v-for="dep in deploymentsForTable(row.id)"
                :key="dep.environmentId"
                size="small"
                effect="light"
                :type="dep.deployedVersionNo < row.latestPublishedVersion ? 'warning' : dep.envCode === 'PROD' ? 'danger' : 'primary'"
              >
                {{ dep.envCode }} v{{ dep.deployedVersionNo }}
              </el-tag>
            </div>
            <span v-else class="undeployed-hint">未部署</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="248" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row)">详情</el-button>
            <template v-if="perms.canManageModels.value">
              <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
              <el-button v-if="row.hasUnpublishedChanges" link type="success" @click="publish(row)">定版</el-button>
              <el-button
                v-if="row.latestPublishedVersion > 0"
                link
                type="warning"
                @click="goPublishTable(row)"
              >
                物化
              </el-button>
            </template>
            <el-button link @click="openVersions(row)">快照</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <ExcelImportDrawer
      v-model="importDrawerVisible"
      title="批量导入模型表（Excel）"
      :description="
        currentDomainObj
          ? `模板含「模型表清单」与「字段清单」两页；表清单中「主题域编码」留空时将默认归属到当前选中域「${currentDomainObj.name}」。绑定已发布数据元编码可自动继承类型、长度与中文名。`
          : '模板含「模型表清单」「字段清单」与「参考编码与说明」三页，支持一次导入多张表；字段绑定已发布数据元编码可自动继承类型、长度与中文名，并受分层强约束校验。'
      "
      conflict-label="同表名处理"
      show-auto-publish
      :download-template="modelingApi.downloadModelTemplate"
      :do-import="
        (file, strategy, autoPub) =>
          modelingApi.importModels(file, strategy, autoPub, typeof selectedDomain === 'number' ? selectedDomain : null)
      "
      @imported="load"
    />

    <MaterializeWizardDialog
      v-model="wizardState.visible"
      :tables="publishedTables"
      :environments="environments"
      :deployments="deployments"
      :subject-areas="subjectAreas"
      :layers="layers"
      :initial-env-id="wizardState.initialEnvId"
      :initial-subject-area-id="wizardState.initialSubjectAreaId"
      :initial-table-ids="wizardState.initialTableIds"
      :initial-custom-versions="wizardState.initialCustomVersions"
      @completed="load"
      @view-records="router.push('/publish')"
    />
  </div>

  <el-card v-else-if="mode === 'form'" shadow="never">
    <PageHeader
      :title="editingId ? (form.cnName ? `${form.cnName}（${form.tableName}）` : '编辑模型表草稿') : '新建模型表'"
      :crumbs="formCrumbs"
      @crumb-click="handleCrumbClick"
    >
      <el-button :icon="ArrowLeft" @click="mode = 'list'">返回列表</el-button>
      <el-button :loading="saving" @click="saveDraft(false)">保存草稿</el-button>
      <el-button type="primary" :loading="saving" @click="saveDraft(true)">保存并定版</el-button>
    </PageHeader>

    <div class="meta-box">
      <el-form :model="form" label-width="84px" inline class="meta-form">
        <el-form-item label="所属主题域">
          <SubjectAreaTreeSelect
            v-model="form.subjectAreaId"
            :subject-areas="subjectAreas"
            placeholder="请选择主题域（可选）"
            style="width: 210px"
          />
        </el-form-item>
        <el-form-item label="数仓分层">
          <el-select v-model="form.layerId" style="width: 168px">
            <el-option v-for="l in layers" :key="l.id" :label="`${l.code} (${l.enforcementLevel})`" :value="l.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="逻辑库名">
          <el-select
            v-model="form.logicalDbName"
            :disabled="!!editingId"
            filterable
            allow-create
            default-first-option
            placeholder="选择或输入逻辑库"
            style="width: 156px"
          >
            <el-option v-for="db in logicalDbOptions" :key="db" :label="db" :value="db" />
          </el-select>
        </el-form-item>
        <el-form-item label="表类型">
          <el-select v-model="form.tableType" style="width: 120px">
            <el-option value="NORMAL" label="普通表" />
            <el-option value="DIM" label="维度表" />
            <el-option value="FACT" label="事实表" />
            <el-option value="WIDE" label="汇总宽表" />
          </el-select>
        </el-form-item>
        <el-form-item label="模型表名" required>
          <el-input v-model="form.tableName" placeholder="如：dwd_trd_order_di" style="width: 220px" />
        </el-form-item>
        <el-form-item label="中文名" required>
          <el-input v-model="form.cnName" placeholder="如：交易订单明细表" style="width: 190px" />
        </el-form-item>
        <el-form-item label="物理注释">
          <el-input v-model="form.dbComment" placeholder="同步写入表 COMMENT" style="width: 220px" />
        </el-form-item>
        <el-form-item label="业务描述">
          <el-input v-model="form.bizDescription" placeholder="业务口径与数据粒度" style="width: 220px" />
        </el-form-item>
      </el-form>
      <div class="db-mapping-banner">
        <span class="db-mapping-label">物理库映射联动：</span>
        <span>{{ formDbMappingPreview }}</span>
        <el-button link type="primary" size="small" @click="router.push('/settings/environments')">
          配置环境映射
        </el-button>
      </div>
    </div>

    <div class="col-toolbar">
      <div class="col-summary">
        <span class="col-heading">字段定义</span>
        <span class="col-meta">
          共 {{ form.columns.length }} 列 · 已落标 {{ boundColumnsCount }} 列 · 点击左侧箭头展开默认值、注释与豁免设置
        </span>
        <el-tag v-if="missingOverrideCount > 0" type="warning" size="small" effect="light">
          {{ missingOverrideCount }} 列需补充豁免原因
        </el-tag>
      </div>
      <el-button size="small" type="primary" plain :icon="Plus" @click="form.columns.push(emptyCol(form.columns.length + 1))">
        添加字段
      </el-button>
    </div>

    <el-table :data="form.columns" row-key="colOrder" class="col-editor-table">
      <el-table-column type="expand" width="44">
        <template #default="{ row }">
          <div class="expand-panel">
            <div class="expand-grid">
              <div class="expand-field">
                <label>物理注释（DDL Comment）</label>
                <el-input v-model="row.dbComment" size="small" placeholder="同步到物理库列注释" />
              </div>
              <div class="expand-field">
                <label>业务描述</label>
                <el-input v-model="row.bizDescription" size="small" placeholder="业务口径说明，不侵入 DDL" />
              </div>
              <div class="expand-field">
                <label>默认值配置</label>
                <div style="display: flex; gap: 8px">
                  <el-select v-model="row.defaultKind" size="small" style="width: 150px">
                    <el-option value="NONE" label="无默认值" />
                    <el-option value="LITERAL" label="常量默认值" />
                    <el-option value="CURRENT_TIMESTAMP" label="CURRENT_TIMESTAMP" />
                  </el-select>
                  <el-input
                    v-if="row.defaultKind === 'LITERAL'"
                    v-model="row.defaultValue"
                    size="small"
                    placeholder="输入默认常量值"
                  />
                </div>
              </div>
              <div v-if="row.dataElementId && (isWidenedOverride(row) || row.overrideReason)" class="expand-field">
                <label>
                  标准覆盖豁免原因
                  <el-tag v-if="isWidenedOverride(row)" type="warning" size="small" effect="light" style="margin-left: 6px">
                    放宽长度/精度必填
                  </el-tag>
                </label>
                <el-input
                  v-model="row.overrideReason"
                  size="small"
                  placeholder="说明为何需放宽数据元定义的长度或精度"
                />
              </div>
            </div>
          </div>
        </template>
      </el-table-column>

      <el-table-column label="字段名" min-width="150">
        <template #default="{ row }">
          <el-input v-model="row.colName" size="small" placeholder="英文列名" />
        </template>
      </el-table-column>

      <el-table-column label="中文名" min-width="130">
        <template #default="{ row }">
          <el-input v-model="row.cnName" size="small" placeholder="中文业务名" />
        </template>
      </el-table-column>

      <el-table-column label="绑定数据元与继承状态" width="256">
        <template #default="{ row, $index }">
          <div class="de-cell">
            <button
              v-if="!row.dataElementId"
              type="button"
              class="de-pick-empty"
              @click="openDataElementPicker(row, $index)"
            >
              <el-icon><Search /></el-icon>
              <span>选择数据元</span>
            </button>
            <template v-else>
              <div
                class="de-bound-card"
                role="button"
                tabindex="0"
                title="点击打开数据元选择页面更换绑定"
                @click="openDataElementPicker(row, $index)"
                @keydown.enter.prevent="openDataElementPicker(row, $index)"
              >
                <div class="de-bound-main">
                  <el-icon class="de-bound-ico"><Link /></el-icon>
                  <span
                    class="de-bound-name"
                    :title="
                      getBoundDataElement(row)
                        ? `${getBoundDataElement(row)!.cnName} (${getBoundDataElement(row)!.code})`
                        : `#${row.dataElementId}`
                    "
                  >
                    {{ getBoundDataElement(row)?.cnName || `#${row.dataElementId}` }}
                  </span>
                  <span class="de-ver-pill">v{{ row.dataElementVersion }}</span>
                </div>
                <div class="de-bound-actions" @click.stop>
                  <el-button
                    link
                    type="primary"
                    size="small"
                    class="de-action-btn"
                    @click="openDataElementPicker(row, $index)"
                  >
                    更换
                  </el-button>
                  <el-tooltip content="解除数据元绑定" placement="top">
                    <button
                      type="button"
                      class="de-clear-btn"
                      aria-label="解除数据元绑定"
                      @click="bindDataElement(row, null)"
                    >
                      <el-icon><Close /></el-icon>
                    </button>
                  </el-tooltip>
                </div>
              </div>
              <div class="de-badge-row">
                <el-tag v-if="isNarrowedConflict(row)" type="danger" size="small" effect="light">
                  小于标准长度 · 禁止缩窄
                </el-tag>
                <el-tag v-else-if="isWidenedOverride(row)" type="warning" size="small" effect="light">
                  {{ row.overrideReason?.trim() ? `已豁免覆盖 v${row.dataElementVersion}` : '已放宽 · 展开填豁免原因' }}
                </el-tag>
                <span v-else class="inherit-text">继承自数据元 v{{ row.dataElementVersion }}</span>
                <el-tag
                  v-if="getBoundDataElement(row)?.status === 'DEPRECATED'"
                  type="warning"
                  size="small"
                  effect="plain"
                >
                  已废弃
                </el-tag>
                <el-tooltip
                  v-else-if="hasNewerDeVersion(row)"
                  :content="`点击同步至数据元最新版本 v${getBoundDataElement(row)!.latestVersion}`"
                  placement="top"
                >
                  <button
                    type="button"
                    class="de-upgrade-pill"
                    @click="bindDataElement(row, row.dataElementId)"
                  >
                    升级 v{{ getBoundDataElement(row)!.latestVersion }}
                  </button>
                </el-tooltip>
              </div>
            </template>
          </div>
        </template>
      </el-table-column>

      <el-table-column label="类型与长度" width="236">
        <template #default="{ row }">
          <div class="type-group">
            <el-select
              v-model="row.physicalType"
              size="small"
              style="width: 110px; flex: none"
              @change="onPhysicalTypeChange(row)"
            >
              <el-option v-for="t in mysqlTypes" :key="t" :label="t" :value="t" />
            </el-select>
            <el-input-number
              v-if="needsLength(row.physicalType)"
              v-model="row.lengthVal"
              :controls="false"
              :min="0"
              size="small"
              placeholder="长度"
              class="num-input"
            />
            <el-input-number
              v-if="needsScale(row.physicalType)"
              v-model="row.scaleVal"
              :controls="false"
              :min="0"
              size="small"
              placeholder="小数"
              class="num-input"
            />
          </div>
        </template>
      </el-table-column>

      <el-table-column label="主键 / 可空" width="112">
        <template #default="{ row }">
          <div class="flags-group">
            <el-checkbox v-model="row.isPk" @change="onPkChange(row)">PK</el-checkbox>
            <el-checkbox v-model="row.nullable" :disabled="row.isPk">空</el-checkbox>
          </div>
        </template>
      </el-table-column>

      <el-table-column label="操作" width="84" fixed="right">
        <template #default="{ row, $index }">
          <el-popconfirm
            v-if="hasColContent(row)"
            title="确认删除该字段？"
            confirm-button-text="删除"
            cancel-button-text="取消"
            @confirm="removeColumn($index)"
          >
            <template #reference>
              <el-button link type="danger" :icon="Delete" aria-label="删除字段">删除</el-button>
            </template>
          </el-popconfirm>
          <el-button v-else link type="danger" :icon="Delete" aria-label="删除字段" @click="removeColumn($index)">
            删除
          </el-button>
        </template>
      </el-table-column>
    </el-table>

    <div class="col-toolbar" style="margin-top: 18px">
      <div class="col-summary">
        <span class="col-heading">二级索引（B-Tree）</span>
        <span class="col-meta">
          共 {{ form.indexes.length }} 个受管索引 · 支持普通/唯一组合索引与前缀长度，随版本快照和物化 DDL 同步管理
        </span>
      </div>
      <el-button size="small" :icon="Plus" @click="addIndex">添加二级索引</el-button>
    </div>

    <el-table v-if="form.indexes.length" :data="form.indexes" border size="small">
      <el-table-column label="索引名" width="210">
        <template #default="{ row }">
          <el-input v-model="row.indexName" size="small" placeholder="如：idx_user_created" />
        </template>
      </el-table-column>
      <el-table-column label="唯一" width="76" align="center">
        <template #default="{ row }">
          <el-switch v-model="row.uniqueFlag" size="small" />
        </template>
      </el-table-column>
      <el-table-column label="索引字段（按选择顺序）" min-width="260">
        <template #default="{ row }">
          <el-select
            :model-value="row.columns.map((c: any) => c.colName)"
            multiple
            filterable
            size="small"
            placeholder="按顺序选择索引列"
            style="width: 100%"
            @update:model-value="(val: string[]) => setIndexColumns(row, val)"
          >
            <el-option
              v-for="c in form.columns.filter((col) => col.colName.trim())"
              :key="c.colName"
              :label="`${c.colName}${c.cnName ? ` (${c.cnName})` : ''}`"
              :value="c.colName.trim().toLowerCase()"
            />
          </el-select>
          <div v-if="row.columns.length" style="display: flex; gap: 6px; flex-wrap: wrap; margin-top: 6px">
            <span
              v-for="ic in row.columns"
              :key="ic.colName"
              style="display: inline-flex; align-items: center; gap: 4px; font-size: 12px"
            >
              <code>{{ ic.colName }}</code>
              <el-input-number
                v-model="ic.prefixLength"
                :min="1"
                :max="768"
                :controls="false"
                size="small"
                placeholder="前缀"
                style="width: 60px"
              />
            </span>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="备注" width="180">
        <template #default="{ row }">
          <el-input v-model="row.comment" size="small" placeholder="可选说明" />
        </template>
      </el-table-column>
      <el-table-column label="操作" width="76" align="center">
        <template #default="{ $index }">
          <el-button link type="danger" :icon="Delete" @click="removeIndex($index)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <DataElementPickerDialog
      v-model="dePicker.visible"
      :data-elements="allDataElements"
      :subject-areas="subjectAreas"
      :classifications="classifications"
      :current-data-element-id="dePicker.targetCol?.dataElementId ?? null"
      :current-data-element-version="dePicker.targetCol?.dataElementVersion ?? null"
      :preferred-subject-area-id="form.subjectAreaId"
      :column-hint="
        dePicker.targetCol
          ? {
              colName: dePicker.targetCol.colName,
              cnName: dePicker.targetCol.cnName,
              index: dePicker.targetIndex,
            }
          : null
      "
      @select="onPickDataElement"
      @unbind="onUnbindFromPicker"
    />
  </el-card>

  <el-card v-else shadow="never">
    <PageHeader
      title="逆向纳管存量表"
      :crumbs="reverseCrumbs"
      description="扫描目标物理库中的存量表，指定归属主题域与分层后一键导入为模型草稿，并自动匹配同英文名数据元"
      @crumb-click="handleCrumbClick"
    >
      <el-button :icon="ArrowLeft" @click="mode = 'list'">返回列表</el-button>
    </PageHeader>
    <div class="toolbar">
      <div class="toolbar-filters">
        <el-select v-model="reverseState.datasourceId" placeholder="选择数据源" style="width: 190px">
          <el-option v-for="d in datasources" :key="d.id" :label="d.name" :value="d.id" />
        </el-select>
        <el-input v-model="reverseState.physicalSchema" placeholder="物理库名" style="width: 160px" />
        <SubjectAreaTreeSelect
          v-model="reverseState.subjectAreaId"
          :subject-areas="subjectAreas"
          placeholder="归属主题域（可选）"
          style="width: 210px"
        />
        <el-select v-model="reverseState.layerId" style="width: 110px">
          <el-option v-for="l in layers" :key="l.id" :label="l.code" :value="l.id" />
        </el-select>
        <el-button type="primary" :loading="reverseState.scanning" @click="scanReverseTables">扫描物理表</el-button>
      </div>
    </div>
    <el-table :data="reverseState.candidates">
      <el-table-column prop="tableName" label="表名" min-width="200">
        <template #default="{ row }"><code>{{ row.tableName }}</code></template>
      </el-table-column>
      <el-table-column prop="tableComment" label="注释" min-width="200" />
      <el-table-column prop="tableRows" label="估算行数" width="120" />
      <el-table-column label="操作" width="140">
        <template #default="{ row }">
          <el-tag v-if="row.alreadyManaged" type="info" effect="light">已纳管 #{{ row.managedModelTableId }}</el-tag>
          <el-button v-else link type="primary" @click="ingestCandidate(row.tableName)">一键纳管</el-button>
        </template>
      </el-table-column>
    </el-table>
  </el-card>
</template>

<style scoped>
.modeling-workspace {
  display: flex;
  gap: 16px;
  align-items: stretch;
  min-height: 100%;
}

.table-panel {
  flex: 1;
  min-width: 0;
}

.layer-tabs {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.layer-tab {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 5px 12px;
  border-radius: 6px;
  border: 1px solid #e6eaf2;
  background: #ffffff;
  color: var(--el-text-color-regular);
  font-size: 13px;
  cursor: pointer;
  transition: all 0.15s;
}

.layer-tab:hover {
  border-color: #91caff;
  color: #1677ff;
}

.layer-tab.active {
  border-color: #1677ff;
  background: #e6f4ff;
  color: #1677ff;
  font-weight: 500;
}

.tab-cnt {
  font-size: 11px;
  opacity: 0.78;
}

.table-domain-sub {
  margin-top: 2px;
  font-size: 11px;
  color: var(--el-text-color-secondary);
}

.table-name-link {
  padding: 0;
  height: auto;
  font-weight: 500;
}

.deploy-pills {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.undeployed-hint {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.model-batch-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 9px 14px;
  margin-bottom: 10px;
  border-radius: 6px;
  background: #eff6ff;
  border: 1px solid #bfdbfe;
  font-size: 13px;
  color: #1d4ed8;
}

.db-mapping-banner {
  margin-top: 10px;
  padding: 8px 12px;
  border-radius: 6px;
  background: #f0f7ff;
  border: 1px solid #d6e4ff;
  font-size: 12px;
  color: var(--el-text-color-regular);
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.db-mapping-label {
  font-weight: 600;
  color: #1677ff;
}

.meta-box {
  padding: 14px 16px 2px;
  border: 1px solid #edf0f5;
  border-radius: 6px;
  background: #f8fafc;
  margin-bottom: 18px;
}

.meta-form :deep(.el-form-item) {
  margin-bottom: 12px;
}

.col-toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 10px;
  gap: 12px;
  flex-wrap: wrap;
}

.col-summary {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.col-heading {
  font-weight: 600;
  font-size: 14px;
  color: var(--el-text-color-primary);
}

.col-meta {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.de-cell {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.de-pick-empty {
  width: 100%;
  height: 28px;
  padding: 0 10px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  border-radius: 5px;
  border: 1px dashed #cbd5e1;
  background: #f8fafc;
  color: #64748b;
  font-size: 12px;
  cursor: pointer;
  transition: all 0.15s;
}

.de-pick-empty:hover {
  border-color: #1677ff;
  background: #f0f7ff;
  color: #1677ff;
}

.de-bound-card {
  width: 100%;
  min-height: 28px;
  padding: 3px 6px 3px 8px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  border-radius: 5px;
  border: 1px solid #d6e4ff;
  background: #f5f9ff;
  cursor: pointer;
  transition: border-color 0.15s, background 0.15s;
  box-sizing: border-box;
}

.de-bound-card:hover {
  border-color: #1677ff;
  background: #eaf3ff;
}

.de-bound-main {
  min-width: 0;
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.de-bound-ico {
  flex: none;
  font-size: 13px;
  color: #1677ff;
}

.de-bound-name {
  font-size: 12px;
  font-weight: 500;
  color: var(--el-text-color-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.de-ver-pill {
  flex: none;
  padding: 0 5px;
  line-height: 16px;
  border-radius: 9px;
  background: #dbeafe;
  color: #1d4ed8;
  font-size: 10px;
  font-weight: 600;
}

.de-bound-actions {
  flex: none;
  display: inline-flex;
  align-items: center;
  gap: 2px;
}

.de-action-btn {
  padding: 0 3px;
  height: 20px;
  font-size: 11px;
}

.de-clear-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  padding: 0;
  border: none;
  border-radius: 50%;
  background: transparent;
  color: #94a3b8;
  cursor: pointer;
  transition: background 0.15s, color 0.15s;
}

.de-clear-btn:hover {
  background: #fee2e2;
  color: #dc2626;
}

.de-badge-row {
  display: flex;
  align-items: center;
  gap: 5px;
  flex-wrap: wrap;
}

.inherit-text {
  font-size: 11px;
  color: #1677ff;
}

.de-upgrade-pill {
  padding: 0 5px;
  line-height: 16px;
  border-radius: 4px;
  border: 1px solid #91caff;
  background: #e6f4ff;
  color: #0958d9;
  font-size: 10px;
  cursor: pointer;
  transition: all 0.15s;
}

.de-upgrade-pill:hover {
  background: #1677ff;
  border-color: #1677ff;
  color: #ffffff;
}

.type-group {
  display: flex;
  align-items: center;
  gap: 6px;
}

.num-input {
  width: 56px;
}

.flags-group {
  display: flex;
  align-items: center;
  gap: 10px;
}

.flags-group :deep(.el-checkbox) {
  margin-right: 0;
}

.expand-panel {
  padding: 12px 20px;
  background: #f8fafc;
  border-top: 1px solid #edf0f5;
  border-bottom: 1px solid #edf0f5;
}

.expand-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px 20px;
}

.expand-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.expand-field label {
  font-size: 12px;
  font-weight: 500;
  color: var(--el-text-color-regular);
  display: flex;
  align-items: center;
}

@media (max-width: 960px) {
  .modeling-workspace {
    flex-direction: column;
  }
  .domain-panel {
    width: 100%;
    position: static;
  }
}
</style>
