<script setup lang="ts">
import { ArrowLeft, CopyDocument, DocumentChecked, Edit, Promotion } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  envApi,
  modelingApi,
  publishApi,
  type DbMappingView,
  type EnvDeploymentView,
  type EnvironmentView,
  type LayerView,
  type ModelColumnInput,
  type ModelDraftView,
  type ModelTableSummary,
  type ModelVersionSnapshot,
  type SubjectAreaView,
} from '../../api/modeling'
import { standardsApi, type DataElementSummary } from '../../api/standards'
import MaterializeWizardDialog from '../../components/MaterializeWizardDialog.vue'
import PageHeader, { type HeaderCrumb } from '../../components/PageHeader.vue'
import { usePermissions } from '../../utils/rbac'

const route = useRoute()
const router = useRouter()
const perms = usePermissions()

const tableId = computed(() => Number(route.params.id))

const loading = ref(false)
const activeTab = ref<'columns' | 'deployments' | 'ddl' | 'versions'>('columns')
const sourceMode = ref<'latest' | 'draft'>('latest')

const table = ref<ModelTableSummary | null>(null)
const allTables = ref<ModelTableSummary[]>([])
const draft = ref<ModelDraftView | null>(null)
const versions = ref<ModelVersionSnapshot[]>([])
const subjectAreas = ref<SubjectAreaView[]>([])
const layers = ref<LayerView[]>([])
const environments = ref<EnvironmentView[]>([])
const dbMappings = ref<DbMappingView[]>([])
const deployments = ref<EnvDeploymentView[]>([])
const dataElements = ref<DataElementSummary[]>([])

const wizardState = reactive({
  visible: false,
  initialEnvId: null as number | null,
  initialTableIds: [] as number[],
  initialCustomVersions: {} as Record<number, number>,
})

const ddlSql = ref('')
const ddlLoading = ref(false)
const advancingEnvId = ref<number | null>(null)
const rollbackDialog = reactive({
  visible: false,
  submitting: false,
  targetVersionNo: 0,
  environmentId: null as number | null,
  reason: '',
  candidateEnvs: [] as Array<{ env: EnvironmentView; deployedVersionNo: number }>,
})

const latestVersion = computed(() => versions.value[0] ?? null)

const domainMap = computed(() => {
  const m = new Map<number, SubjectAreaView>()
  for (const sa of subjectAreas.value) m.set(sa.id, sa)
  return m
})

const domainPath = computed(() => {
  const id = table.value?.subjectAreaId ?? draft.value?.subjectAreaId ?? null
  if (!id) return '未归属域'
  const parts: string[] = []
  let cur: SubjectAreaView | undefined = domainMap.value.get(id)
  const guard = new Set<number>()
  while (cur && !guard.has(cur.id)) {
    guard.add(cur.id)
    parts.unshift(cur.name)
    cur = cur.parentId ? domainMap.value.get(cur.parentId) : undefined
  }
  return parts.join(' / ') || `#${id}`
})

const crumbs = computed<HeaderCrumb[]>(() => {
  const list: HeaderCrumb[] = [{ label: '模型设计', clickable: true }]
  if (table.value?.subjectAreaId) {
    list.push({ label: domainPath.value })
  }
  list.push({ label: table.value?.tableName || `模型 #${tableId.value}` })
  return list
})

const deMap = computed(() => {
  const m = new Map<number, DataElementSummary>()
  for (const d of dataElements.value) m.set(d.id, d)
  return m
})

const currentMeta = computed(() => {
  if (sourceMode.value === 'latest' && latestVersion.value) {
    return {
      cnName: latestVersion.value.cnName,
      tableName: latestVersion.value.tableName,
      tableType: latestVersion.value.tableType,
      logicalDbName: latestVersion.value.logicalDbName,
      dbComment: draft.value?.dbComment ?? '',
      bizDescription: draft.value?.bizDescription ?? '',
    }
  }
  return {
    cnName: draft.value?.cnName ?? table.value?.cnName ?? '',
    tableName: draft.value?.tableName ?? table.value?.tableName ?? '',
    tableType: draft.value?.tableType ?? table.value?.tableType ?? 'NORMAL',
    logicalDbName: draft.value?.logicalDbName ?? table.value?.logicalDbName ?? 'dw_core',
    dbComment: draft.value?.dbComment ?? '',
    bizDescription: draft.value?.bizDescription ?? '',
  }
})

const currentColumns = computed<ModelColumnInput[]>(() => {
  if (sourceMode.value === 'latest' && latestVersion.value) {
    return latestVersion.value.columns
  }
  return draft.value?.columns ?? []
})

const currentIndexes = computed(() => {
  if (sourceMode.value === 'latest' && latestVersion.value) {
    return latestVersion.value.indexes ?? []
  }
  return draft.value?.indexes ?? []
})

const boundCount = computed(() => currentColumns.value.filter((c) => c.dataElementId != null).length)

const envMappingRows = computed(() => {
  if (!table.value) return []
  const logicalDb = currentMeta.value.logicalDbName
  const latest = latestVersion.value
  return environments.value.map((env) => {
    const mapping = dbMappings.value.find(
      (m) => m.environmentId === env.id && m.logicalDbName === logicalDb
    )
    const dep = deployments.value.find(
      (d) => d.modelTableId === table.value!.id && d.environmentId === env.id
    )
    const deployedSnap = dep ? versions.value.find((v) => v.versionNo === dep.deployedVersionNo) : null
    const isControlled = env.controlMode !== 'DIRECT' || env.envCode.toUpperCase() === 'PROD'
    const canOperateEnv = isControlled ? perms.canManageWorkspaceConfig.value : perms.canManageModels.value
    const canMetadataAdvance = Boolean(
      canOperateEnv &&
        mapping &&
        dep &&
        latest &&
        latest.changeType === 'METADATA_ONLY' &&
        latest.versionNo > dep.deployedVersionNo &&
        deployedSnap &&
        deployedSnap.canonicalSchemaHash === latest.canonicalSchemaHash
    )
    return {
      env,
      mapping,
      dep,
      physicalFullName: mapping ? `${mapping.physicalSchema}.${table.value!.tableName}` : null,
      outdated: dep != null && table.value!.latestPublishedVersion > dep.deployedVersionNo,
      canMetadataAdvance,
    }
  })
})

function tableTypeLabel(t: string) {
  const map: Record<string, string> = { NORMAL: '普通表', DIM: '维度表', FACT: '事实表', WIDE: '汇总宽表' }
  return map[t] ?? t
}

function formatColType(c: ModelColumnInput) {
  if (!c.lengthVal) return c.physicalType
  return c.scaleVal != null ? `${c.physicalType}(${c.lengthVal},${c.scaleVal})` : `${c.physicalType}(${c.lengthVal})`
}

function formatDefault(c: ModelColumnInput) {
  if (c.defaultKind === 'CURRENT_TIMESTAMP') return 'CURRENT_TIMESTAMP'
  if (c.defaultKind === 'LITERAL') return c.defaultValue ?? ''
  return '-'
}

function formatTime(ts?: string | null) {
  return ts ? ts.replace('T', ' ').slice(0, 16) : '-'
}

async function load() {
  if (!tableId.value || Number.isNaN(tableId.value)) return
  loading.value = true
  try {
    const [tList, d, vList, saList, layerList, envList, mapList, depList, deList] = await Promise.all([
      modelingApi.listTables(),
      modelingApi.getDraft(tableId.value),
      modelingApi.listVersions(tableId.value),
      modelingApi.listSubjectAreas(),
      modelingApi.listLayers(),
      envApi.listEnvironments(),
      envApi.listDbMappings(),
      publishApi.listDeployments(),
      standardsApi.listDataElements(),
    ])
    allTables.value = tList
    table.value = tList.find((t) => t.id === tableId.value) ?? null
    draft.value = d
    versions.value = vList
    subjectAreas.value = saList
    layers.value = layerList
    environments.value = envList
    dbMappings.value = mapList
    deployments.value = depList
    dataElements.value = deList
    sourceMode.value = vList.length ? 'latest' : 'draft'

    const tabQ = String(route.query.tab ?? '')
    if (['columns', 'deployments', 'ddl', 'versions'].includes(tabQ)) {
      activeTab.value = tabQ as typeof activeTab.value
    }
    if (activeTab.value === 'ddl') {
      loadDdl()
    }
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    loading.value = false
  }
}

async function loadDdl() {
  if (!tableId.value) return
  ddlLoading.value = true
  try {
    const verNo = sourceMode.value === 'latest' && latestVersion.value ? latestVersion.value.versionNo : null
    const res = await modelingApi.previewDdl(tableId.value, verNo)
    ddlSql.value = res.ddlSql
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    ddlLoading.value = false
  }
}

async function copyDdl() {
  if (!ddlSql.value) return
  await navigator.clipboard.writeText(ddlSql.value)
  ElMessage.success('建表 DDL 已复制到剪贴板')
}

async function publishSnapshot() {
  if (!table.value) return
  try {
    await ElMessageBox.confirm(
      `确认将模型表「${table.value.tableName}」当前草稿定版为不可变快照 v${table.value.latestPublishedVersion + 1}？`,
      '定版模型快照',
      { type: 'info' }
    )
  } catch {
    return
  }
  try {
    const ver = await modelingApi.publishVersion(table.value.id)
    ElMessage.success(`已定版 v${ver.versionNo}（${ver.changeType}）`)
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

function goPublish(envId?: number) {
  if (!table.value) return
  wizardState.initialEnvId = envId ?? null
  wizardState.initialTableIds = [table.value.id]
  wizardState.initialCustomVersions = { [table.value.id]: table.value.latestPublishedVersion || 1 }
  wizardState.visible = true
}

async function advanceMetadata(env: EnvironmentView, deployedVerNo: number) {
  if (!table.value || !latestVersion.value) return
  const targetVer = latestVersion.value.versionNo
  try {
    await ElMessageBox.confirm(
      `确认将环境「${env.envCode}」已部署基线由 v${deployedVerNo} 免 DDL 推进至纯元数据版本 v${targetVer}？该操作会校验物理指纹一致并记录审计日志。`,
      '同步元数据基线',
      { type: 'info', confirmButtonText: '确认推进', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  advancingEnvId.value = env.id
  try {
    const res = await publishApi.advanceMetadataOnlyDeployment({
      modelTableId: table.value.id,
      modelVersionNo: targetVer,
      environmentId: env.id,
    })
    ElMessage.success(`环境 ${env.envCode} 已免 DDL 同步至 v${res.deployedVersionNo}（revision #${res.deploymentRevision}）`)
    await load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    advancingEnvId.value = null
  }
}

function rollbackCandidatesForVersion(versionNo: number) {
  return envMappingRows.value
    .filter((row) => {
      if (!row.mapping || !row.dep || row.dep.deployedVersionNo <= versionNo) return false
      const isControlled = row.env.controlMode !== 'DIRECT' || row.env.envCode.toUpperCase() === 'PROD'
      return isControlled ? perms.canManageWorkspaceConfig.value : perms.canManageModels.value
    })
    .map((row) => ({ env: row.env, deployedVersionNo: row.dep!.deployedVersionNo }))
}

function openRollbackDialog(versionNo: number) {
  const candidates = rollbackCandidatesForVersion(versionNo)
  if (!candidates.length) {
    ElMessage.warning('当前没有部署版本高于该快照且具备操作权限的环境')
    return
  }
  rollbackDialog.targetVersionNo = versionNo
  rollbackDialog.candidateEnvs = candidates
  rollbackDialog.environmentId = candidates[0].env.id
  rollbackDialog.reason = ''
  rollbackDialog.visible = true
}

async function submitRollbackPlan() {
  if (!table.value || !rollbackDialog.environmentId) return
  rollbackDialog.submitting = true
  try {
    const plan = await publishApi.createRollbackPlan({
      modelTableId: table.value.id,
      targetModelVersionNo: rollbackDialog.targetVersionNo,
      environmentId: rollbackDialog.environmentId,
      reason: rollbackDialog.reason.trim() || undefined,
    })
    rollbackDialog.visible = false
    ElMessage.success(`已生成回滚发布单 #${plan.id}（目标 v${plan.modelVersionNo}，状态：${plan.status}）`)
    router.push('/publish')
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    rollbackDialog.submitting = false
  }
}

function goAudit(envId?: number) {
  if (!table.value) return
  router.push({
    path: '/audit',
    query: {
      tableId: String(table.value.id),
      ...(envId ? { envId: String(envId) } : {}),
    },
  })
}

function goEditDraft() {
  router.push({ path: '/modeling', query: { editTableId: String(tableId.value) } })
}

function handleCrumbClick(idx: number) {
  if (idx === 0) router.push('/modeling')
}

watch([activeTab, sourceMode], () => {
  if (activeTab.value === 'ddl') loadDdl()
})

watch(tableId, () => load())
onMounted(load)
</script>

<template>
  <el-card shadow="never" v-loading="loading">
    <PageHeader
      :title="table ? `${currentMeta.cnName}（${currentMeta.tableName}）` : '模型详情'"
      :crumbs="crumbs"
      :description="table ? `所属主题域：${domainPath} · 逻辑库：${currentMeta.logicalDbName} · 引擎：${table.engineType}` : ''"
      @crumb-click="handleCrumbClick"
    >
      <el-button :icon="ArrowLeft" @click="router.push('/modeling')">返回列表</el-button>
      <el-button v-if="table && table.latestPublishedVersion > 0" :icon="DocumentChecked" @click="goAudit()">
        落标稽核
      </el-button>
      <template v-if="table && perms.canManageModels.value">
        <el-button v-if="table.hasUnpublishedChanges" type="success" plain @click="publishSnapshot">定版快照</el-button>
        <el-button
          v-if="table.latestPublishedVersion > 0"
          type="success"
          :icon="Promotion"
          @click="goPublish()"
        >
          发起物化
        </el-button>
        <el-button type="primary" :icon="Edit" @click="goEditDraft">编辑草稿</el-button>
      </template>
    </PageHeader>

    <template v-if="table">
      <div class="meta-strip">
        <div class="meta-tags">
          <el-tag effect="light">{{ table.layerCode }}</el-tag>
          <el-tag type="info" effect="light">{{ tableTypeLabel(currentMeta.tableType) }}</el-tag>
          <el-tag v-if="table.latestPublishedVersion > 0" type="success" effect="light">
            最新定版 v{{ table.latestPublishedVersion }}
          </el-tag>
          <el-tag v-else type="warning" effect="light">仅草稿（未定版）</el-tag>
          <el-tag
            v-if="table.latestPublishedVersion > 0 && table.hasUnpublishedChanges"
            type="warning"
            effect="plain"
          >
            有未定版修改
          </el-tag>
          <span class="meta-stat">共 {{ currentColumns.length }} 列 · 已绑定数据元 {{ boundCount }} 列</span>
        </div>
        <el-radio-group v-if="latestVersion" v-model="sourceMode" size="small">
          <el-radio-button value="latest">查看已定版 v{{ latestVersion.versionNo }}</el-radio-button>
          <el-radio-button value="draft">查看当前草稿</el-radio-button>
        </el-radio-group>
      </div>

      <el-descriptions :column="3" border size="small" class="meta-desc">
        <el-descriptions-item label="模型表名"><code>{{ currentMeta.tableName }}</code></el-descriptions-item>
        <el-descriptions-item label="逻辑库名"><code>{{ currentMeta.logicalDbName }}</code></el-descriptions-item>
        <el-descriptions-item label="所属主题域">{{ domainPath }}</el-descriptions-item>
        <el-descriptions-item label="物理表注释">{{ currentMeta.dbComment || '-' }}</el-descriptions-item>
        <el-descriptions-item label="业务描述" :span="2">{{ currentMeta.bizDescription || '-' }}</el-descriptions-item>
      </el-descriptions>

      <el-tabs v-model="activeTab" class="detail-tabs">
        <el-tab-pane :label="`字段定义 (${currentColumns.length})`" name="columns">
          <el-table :data="currentColumns" border>
            <el-table-column prop="colOrder" label="#" width="52" align="center" />
            <el-table-column prop="colName" label="字段名" min-width="160">
              <template #default="{ row }">
                <code>{{ row.colName }}</code>
                <el-tag v-if="row.isPk" type="warning" size="small" effect="light" style="margin-left: 6px">PK</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="cnName" label="中文名" min-width="130" />
            <el-table-column label="物理类型" width="145">
              <template #default="{ row }"><code>{{ formatColType(row) }}</code></template>
            </el-table-column>
            <el-table-column label="可空" width="68" align="center">
              <template #default="{ row }">{{ row.nullable ? '是' : '否' }}</template>
            </el-table-column>
            <el-table-column label="默认值" width="120" show-overflow-tooltip>
              <template #default="{ row }">{{ formatDefault(row) }}</template>
            </el-table-column>
            <el-table-column label="绑定数据元" min-width="180">
              <template #default="{ row }">
                <el-button
                  v-if="row.dataElementId"
                  link
                  type="primary"
                  size="small"
                  @click="router.push(`/standards/data-elements/${row.dataElementId}`)"
                >
                  {{ deMap.get(row.dataElementId)?.cnName || `#${row.dataElementId}` }} (v{{ row.dataElementVersion }})
                </el-button>
                <span v-else class="muted-text">未绑定</span>
              </template>
            </el-table-column>
            <el-table-column label="物理注释" min-width="160" show-overflow-tooltip>
              <template #default="{ row }">{{ row.dbComment || '-' }}</template>
            </el-table-column>
            <el-table-column label="业务描述" min-width="160" show-overflow-tooltip>
              <template #default="{ row }">{{ row.bizDescription || '-' }}</template>
            </el-table-column>
          </el-table>

          <div v-if="currentIndexes.length" style="margin-top: 16px">
            <div style="font-size: 13px; font-weight: 600; margin-bottom: 8px; color: var(--el-text-color-primary)">
              二级索引（B-Tree，共 {{ currentIndexes.length }} 个）
            </div>
            <el-table :data="currentIndexes" border size="small">
              <el-table-column prop="indexName" label="索引名" min-width="180">
                <template #default="{ row }"><code>{{ row.indexName }}</code></template>
              </el-table-column>
              <el-table-column label="类型" width="110">
                <template #default="{ row }">
                  <el-tag size="small" :type="row.uniqueFlag ? 'warning' : 'info'" effect="light">
                    {{ row.uniqueFlag ? 'UNIQUE' : 'NORMAL' }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="索引列" min-width="240">
                <template #default="{ row }">
                  <code>
                    {{ (row.columns || []).map((c: any) => c.prefixLength ? `${c.colName}(${c.prefixLength})` : c.colName).join(', ') }}
                  </code>
                </template>
              </el-table-column>
              <el-table-column label="备注" min-width="160">
                <template #default="{ row }">{{ row.comment || '-' }}</template>
              </el-table-column>
            </el-table>
          </div>
        </el-tab-pane>

        <el-tab-pane label="物理库映射与环境部署" name="deployments">
          <div class="tab-toolbar">
            <span class="muted-text">
              模型通过逻辑库 <code>{{ currentMeta.logicalDbName }}</code> 自动映射到各环境真实物理库表，支持按环境逐级物化建表与稽核。
            </span>
            <el-button link type="primary" @click="router.push('/settings/environments')">管理环境映射</el-button>
          </div>
          <el-table :data="envMappingRows" border>
            <el-table-column label="逻辑环境" width="110">
              <template #default="{ row }">
                <el-tag :type="row.env.envCode === 'PROD' ? 'danger' : 'primary'" effect="light">
                  {{ row.env.envCode }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="目标物理数据源" min-width="180">
              <template #default="{ row }">
                <span v-if="row.mapping">{{ row.mapping.datasourceName }}</span>
                <span v-else class="warn-text">未配置逻辑库映射</span>
              </template>
            </el-table-column>
            <el-table-column label="目标物理库表" min-width="240">
              <template #default="{ row }">
                <code v-if="row.physicalFullName">{{ row.physicalFullName }}</code>
                <span v-else class="muted-text">-</span>
              </template>
            </el-table-column>
            <el-table-column label="线上已部署版本" width="200">
              <template #default="{ row }">
                <template v-if="row.dep">
                  <el-tag :type="row.outdated ? 'warning' : 'success'" effect="light">
                    v{{ row.dep.deployedVersionNo }}{{ row.outdated ? `（落后设计 v${table.latestPublishedVersion}）` : '（已同步最新）' }}
                  </el-tag>
                </template>
                <el-tag v-else type="info" effect="light">尚未部署</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="最近部署时间" width="160">
              <template #default="{ row }">{{ formatTime(row.dep?.deployedAt) }}</template>
            </el-table-column>
            <el-table-column label="操作" width="240" fixed="right">
              <template #default="{ row }">
                <template v-if="row.mapping && table.latestPublishedVersion > 0">
                  <el-button
                    v-if="row.canMetadataAdvance && row.dep"
                    link
                    type="success"
                    :loading="advancingEnvId === row.env.id"
                    @click="advanceMetadata(row.env, row.dep.deployedVersionNo)"
                  >
                    同步元数据基线
                  </el-button>
                  <el-button
                    v-if="perms.canManageModels.value"
                    link
                    type="primary"
                    @click="goPublish(row.env.id)"
                  >
                    发起物化
                  </el-button>
                  <el-button link @click="goAudit(row.env.id)">运行稽核</el-button>
                </template>
                <span v-else class="muted-text">{{ !row.mapping ? '需先配映射' : '需先定版' }}</span>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <el-tab-pane label="建表 DDL 预览" name="ddl">
          <div v-loading="ddlLoading">
            <div class="tab-toolbar">
              <span class="muted-text">
                当前展示：<strong>{{ sourceMode === 'latest' && latestVersion ? `已定版 v${latestVersion.versionNo}` : '当前草稿' }}</strong>
                的 MySQL 8.0 规范建表语句
              </span>
              <el-button size="small" type="primary" plain :icon="CopyDocument" @click="copyDdl">复制 DDL</el-button>
            </div>
            <pre class="ddl-pre">{{ ddlSql || '暂无 DDL 内容' }}</pre>
          </div>
        </el-tab-pane>

        <el-tab-pane :label="`版本快照历史 (${versions.length})`" name="versions">
          <el-empty v-if="!versions.length" description="尚未定版任何不可变模型快照" />
          <el-timeline v-else class="ver-timeline">
            <el-timeline-item
              v-for="v in versions"
              :key="v.id"
              :timestamp="`v${v.versionNo} · ${v.changeType === 'DDL_CHANGE' ? '结构变更' : '纯元数据变更'} · ${v.publishedBy} · ${formatTime(v.publishedAt)}`"
              placement="top"
            >
              <div class="version-card">
                <div class="version-head">
                  <span><strong>{{ v.cnName }}</strong> <code>{{ v.tableName }}</code></span>
                  <div style="display: flex; align-items: center; gap: 10px">
                    <span class="hash-pill">Schema Hash: <code>{{ v.canonicalSchemaHash.slice(0, 16) }}...</code></span>
                    <el-button
                      v-if="rollbackCandidatesForVersion(v.versionNo).length > 0"
                      size="small"
                      type="warning"
                      plain
                      @click="openRollbackDialog(v.versionNo)"
                    >
                      回滚至此版本
                    </el-button>
                  </div>
                </div>
                <div class="version-cols">
                  <el-tag v-for="c in v.columns" :key="c.colName" effect="light" size="small">
                    {{ c.colName }}: {{ formatColType(c) }}
                  </el-tag>
                </div>
              </div>
            </el-timeline-item>
          </el-timeline>
        </el-tab-pane>
      </el-tabs>
    </template>

    <el-dialog v-model="rollbackDialog.visible" title="生成显式回滚发布单" width="480px" destroy-on-close>
      <el-alert
        type="warning"
        show-icon
        :closable="false"
        style="margin-bottom: 14px"
        :title="`将基于线上实时结构与不可变快照 v${rollbackDialog.targetVersionNo} 计算回滚 DDL`"
        description="系统会生成 plan_type = ROLLBACK 的显式回滚发布单，走与常规物化完全一致的审批门禁、导出与核验闭环。"
      />
      <el-form label-width="96px">
        <el-form-item label="目标环境">
          <el-select v-model="rollbackDialog.environmentId" style="width: 100%">
            <el-option
              v-for="item in rollbackDialog.candidateEnvs"
              :key="item.env.id"
              :label="`${item.env.envCode}（当前已部署 v${item.deployedVersionNo} → 回滚至 v${rollbackDialog.targetVersionNo}）`"
              :value="item.env.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="回滚原因">
          <el-input
            v-model="rollbackDialog.reason"
            type="textarea"
            :rows="2"
            placeholder="选填，如：新版本索引变更引起查询抖动，回滚至 v1 基线"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="rollbackDialog.visible = false">取消</el-button>
        <el-button type="warning" :loading="rollbackDialog.submitting" @click="submitRollbackPlan">
          生成回滚发布单
        </el-button>
      </template>
    </el-dialog>

    <MaterializeWizardDialog
      v-model="wizardState.visible"
      :tables="allTables"
      :environments="environments"
      :deployments="deployments"
      :subject-areas="subjectAreas"
      :layers="layers"
      :initial-env-id="wizardState.initialEnvId"
      :initial-table-ids="wizardState.initialTableIds"
      :initial-custom-versions="wizardState.initialCustomVersions"
      @completed="load"
      @view-records="router.push('/publish')"
    />
  </el-card>
</template>

<style scoped>
.meta-strip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}

.meta-tags {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.meta-stat {
  font-size: 13px;
  color: var(--el-text-color-secondary);
  margin-left: 4px;
}

.meta-desc {
  margin-bottom: 16px;
}

.tab-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
  gap: 12px;
  flex-wrap: wrap;
}

.muted-text {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.warn-text {
  font-size: 12px;
  color: #d48806;
}

.ddl-pre {
  margin: 0;
  padding: 16px;
  border-radius: 6px;
  background: #0f172a;
  color: #e2e8f0;
  font-size: 13px;
  line-height: 1.65;
  font-family: 'JetBrains Mono', Menlo, Consolas, monospace;
  overflow: auto;
  max-height: 520px;
}

.ver-timeline {
  padding-top: 8px;
}

.version-card {
  padding: 14px 16px;
  border: 1px solid #edf0f5;
  border-radius: 8px;
  background: #f8fafc;
}

.version-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 10px;
  flex-wrap: wrap;
}

.hash-pill {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.version-cols {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
</style>
