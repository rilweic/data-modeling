<script setup lang="ts">
import { ArrowLeft, Check, Download, Promotion, Refresh } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox, type TableInstance } from 'element-plus'
import { computed, nextTick, reactive, ref, watch } from 'vue'
import {
  publishApi,
  type CommitBatchResult,
  type EnvControlMode,
  type EnvDeploymentView,
  type EnvironmentView,
  type LayerView,
  type MaterializePreviewItem,
  type MaterializePreviewResult,
  type ModelTableSummary,
  type PublishPlanView,
  type SubjectAreaView,
} from '../api/modeling'
import { usePermissions } from '../utils/rbac'
import SubjectAreaTreeSelect from './SubjectAreaTreeSelect.vue'

const props = defineProps<{
  modelValue: boolean
  tables: ModelTableSummary[]
  environments: EnvironmentView[]
  deployments: EnvDeploymentView[]
  subjectAreas: SubjectAreaView[]
  layers: LayerView[]
  initialEnvId?: number | null
  initialSubjectAreaId?: number | null
  initialTableIds?: number[]
  initialCustomVersions?: Record<number, number>
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', val: boolean): void
  (e: 'completed'): void
  (e: 'view-records'): void
}>()

const perms = usePermissions()
const pickerTableRef = ref<TableInstance>()

// Stage: 'pick' (only when no tables pre-selected) -> 'preview' (read-only dry-run) -> 'receipt' (after commit)
const stage = ref<'pick' | 'preview' | 'receipt'>('preview')
const enteredViaPreselect = ref(false)

const previewLoading = ref(false)
const committing = ref(false)

const environmentId = ref<number>(1)
const subjectAreaFilter = ref<number | null>(null)
const layerFilter = ref<number | null>(null)
const selectedIds = ref<number[]>([])
const customVersions = reactive<Record<number, number>>({})

const remark = ref('')
const confirmHighRisk = ref(false)

const previewResult = ref<MaterializePreviewResult | null>(null)
const commitResult = ref<CommitBatchResult | null>(null)
const committedAction = ref<'DIRECT_EXEC' | 'EXPORT_SQL'>('DIRECT_EXEC')
const lastDownloadedSql = ref('')
const lastDownloadedFilename = ref('')

const publishedTables = computed(() => props.tables.filter((t) => t.latestPublishedVersion > 0))
const currentEnv = computed(() => props.environments.find((e) => e.id === environmentId.value) ?? props.environments[0] ?? null)

function controlModeBadge(mode?: EnvControlMode | string): {
  label: string
  tagType: 'success' | 'danger' | 'warning'
  hint: string
} {
  if (mode === 'CONTROLLED_EXPORT_ONLY') {
    return {
      label: '受控 · 仅导出 SQL',
      tagType: 'danger',
      hint: '受控环境禁止平台直连改库：请确认差异后打包导出 SQL 交 DBA / 变更平台执行，完成后在「物化记录」一键核验。',
    }
  }
  if (mode === 'CONTROLLED_ALLOW_SAFE_DIRECT') {
    return {
      label: '受控 · 安全可直连',
      tagType: 'warning',
      hint: '受控环境仅允许管理员对无锁表/无数据破坏的安全变更直连执行；含高危变更请打包导出 SQL 交外部执行后核验。',
    }
  }
  return {
    label: '直连同步',
    tagType: 'success',
    hint: '非受控直连环境：确认下方差异与 DDL 后，点击主按钮即可直接同步到目标库并更新版本基线。',
  }
}

function collectDescendants(rootId: number): Set<number> {
  const ids = new Set<number>([rootId])
  let added = true
  while (added) {
    added = false
    for (const sa of props.subjectAreas) {
      if (sa.parentId != null && ids.has(sa.parentId) && !ids.has(sa.id)) {
        ids.add(sa.id)
        added = true
      }
    }
  }
  return ids
}

function deploymentInEnv(tableId: number): EnvDeploymentView | null {
  return props.deployments.find((d) => d.modelTableId === tableId && d.environmentId === environmentId.value) ?? null
}

function envSyncStatus(t: ModelTableSummary): {
  kind: 'UNDEPLOYED' | 'OUTDATED' | 'SYNCED'
  label: string
  tagType: 'primary' | 'warning' | 'info'
} {
  const dep = deploymentInEnv(t.id)
  if (!dep) return { kind: 'UNDEPLOYED', label: '未部署', tagType: 'primary' }
  if (dep.deployedVersionNo < t.latestPublishedVersion) {
    return { kind: 'OUTDATED', label: `有更新 v${dep.deployedVersionNo} → v${t.latestPublishedVersion}`, tagType: 'warning' }
  }
  return { kind: 'SYNCED', label: `已同步 v${dep.deployedVersionNo}`, tagType: 'info' }
}

const candidateTables = computed(() => {
  return publishedTables.value.filter((t) => {
    if (subjectAreaFilter.value != null) {
      const allowed = collectDescendants(subjectAreaFilter.value)
      if (t.subjectAreaId == null || !allowed.has(t.subjectAreaId)) return false
    }
    if (layerFilter.value != null && t.layerId !== layerFilter.value) return false
    return true
  })
})

const pendingUpdateCandidateIds = computed(() =>
  candidateTables.value.filter((t) => envSyncStatus(t).kind !== 'SYNCED').map((t) => t.id)
)

const previewItems = computed(() => previewResult.value?.items ?? [])
const changedItems = computed(() => previewItems.value.filter((i) => i.status === 'HAS_CHANGES'))
const safeChangedItems = computed(() => changedItems.value.filter((i) => !i.highRisk))
const hasHighRisk = computed(() => (previewResult.value?.highRiskCount ?? 0) > 0)

const dialogTitle = computed(() => {
  if (stage.value === 'receipt') return '模型物化结果'
  if (selectedIds.value.length === 1 && stage.value === 'preview') {
    const tbl = publishedTables.value.find((t) => t.id === selectedIds.value[0])
    return tbl ? `物化模型 · ${tbl.tableName}` : '物化模型'
  }
  return stage.value === 'pick' ? '按环境批量物化' : `预览物化差异（${selectedIds.value.length} 张表）`
})

const defaultExpandKeys = computed(() => {
  if (changedItems.value.length === 1) {
    return [changedItems.value[0].modelTableId]
  }
  return []
})

function summarizeItemBadges(item: MaterializePreviewItem): Array<{ kind: string; text: string }> {
  if (item.status === 'NO_CHANGES') return [{ kind: 'synced', text: '与线上一致' }]
  if (item.status === 'ERROR') return [{ kind: 'drop', text: '校验异常' }]
  const out: Array<{ kind: string; text: string }> = []
  for (const s of item.statements) {
    const sql = s.ddlSql.trim()
    if (/^CREATE\s+TABLE/i.test(sql)) {
      out.push({ kind: 'create', text: '新建物理表' })
      continue
    }
    const adds = [...sql.matchAll(/ADD\s+COLUMN/gi)].length
    const mods = [...sql.matchAll(/MODIFY\s+COLUMN/gi)].length
    const drops = [...sql.matchAll(/DROP\s+COLUMN/gi)].length
    if (adds) out.push({ kind: 'add', text: `+${adds} 列` })
    if (mods) out.push({ kind: 'modify', text: `改 ${mods} 列` })
    if (drops) out.push({ kind: 'drop', text: `删 ${drops} 列` })
    if (!adds && !mods && !drops) out.push({ kind: 'modify', text: '结构调整' })
  }
  return out.length ? out : [{ kind: 'modify', text: '结构变更' }]
}

function dataRiskTag(risk: string) {
  if (risk === 'BREAKING') return { text: '数据破坏风险', type: 'danger' as const }
  if (risk === 'SAFE') return { text: '安全', type: 'success' as const }
  return { text: risk, type: 'warning' as const }
}

function runtimeTag(impact: string) {
  const map: Record<string, { text: string; type: 'success' | 'warning' | 'danger' }> = {
    INSTANT: { text: '瞬时', type: 'success' },
    LOW: { text: '低锁表', type: 'warning' },
    MEDIUM: { text: '中锁表', type: 'warning' },
    HIGH_LOCK_OR_REBUILD: { text: '高危锁表', type: 'danger' },
  }
  return map[impact] ?? { text: impact, type: 'warning' }
}

function outcomeTag(outcome: string): { label: string; type: 'success' | 'warning' | 'danger' | 'info' } {
  if (outcome === 'SUCCEEDED') return { label: '成功', type: 'success' }
  if (outcome === 'SKIPPED') return { label: '已跳过', type: 'info' }
  if (outcome === 'STALE') return { label: '已过期', type: 'warning' }
  return { label: '失败', type: 'danger' }
}

function buildSqlBundle(batchNo: string, envCode: string, planList: PublishPlanView[], note: string): string {
  const lines: string[] = [
    `-- ============================================================`,
    `-- 数仓建模平台 · 模型物化 DDL 脚本包`,
    `-- 物化批次: ${batchNo} | 目标环境: ${envCode}`,
    ...(note ? [`-- 变更说明: ${note}`] : []),
    `-- 导出时间: ${new Date().toLocaleString()} | 共包含 ${planList.length} 张表`,
    `-- ============================================================`,
    '',
  ]
  for (const p of planList) {
    lines.push(`-- ------------------------------------------------------------`)
    lines.push(`-- 物化单 #${p.id} | 模型: ${p.tableName} (v${p.modelVersionNo})`)
    lines.push(`-- 目标物理表: ${p.canonicalTargetKey}`)
    lines.push(`-- ------------------------------------------------------------`)
    for (const s of p.statements) {
      const sql = s.ddlSql.trim()
      lines.push(sql.endsWith(';') ? sql : `${sql};`)
    }
    lines.push('')
  }
  return lines.join('\n')
}

function triggerDownload(content: string, filename: string) {
  const blob = new Blob([content], { type: 'text/sql;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename
  document.body.appendChild(a)
  a.click()
  a.remove()
  URL.revokeObjectURL(url)
}

function syncTableSelectionUI() {
  nextTick(() => {
    const tbl = pickerTableRef.value
    if (!tbl) return
    tbl.clearSelection()
    for (const row of candidateTables.value) {
      if (selectedIds.value.includes(row.id)) {
        tbl.toggleRowSelection(row, true)
      }
    }
  })
}

function selectAllPendingUpdates() {
  selectedIds.value = [...pendingUpdateCandidateIds.value]
  syncTableSelectionUI()
}

function clearSelection() {
  selectedIds.value = []
  syncTableSelectionUI()
}

function onPickerSelectionChange(rows: ModelTableSummary[]) {
  const visibleIds = new Set(candidateTables.value.map((t) => t.id))
  const keptHidden = selectedIds.value.filter((id) => !visibleIds.has(id))
  selectedIds.value = Array.from(new Set([...keptHidden, ...rows.map((r) => r.id)]))
}

function buildItemsPayload(ids: number[]) {
  return ids.map((id) => {
    const tbl = publishedTables.value.find((t) => t.id === id)
    return {
      modelTableId: id,
      modelVersionNo: customVersions[id] || tbl?.latestPublishedVersion || 1,
    }
  })
}

async function runDryRunPreview() {
  if (!selectedIds.value.length) {
    ElMessage.warning('请至少选择一张已定版模型表')
    return
  }
  stage.value = 'preview'
  previewLoading.value = true
  confirmHighRisk.value = false
  try {
    previewResult.value = await publishApi.previewMaterialize({
      environmentId: environmentId.value,
      items: buildItemsPayload(selectedIds.value),
    })
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    previewLoading.value = false
  }
}

async function switchEnvironment(envId: number) {
  if (environmentId.value === envId) return
  environmentId.value = envId
  if (stage.value === 'preview') {
    await runDryRunPreview()
  }
}

async function handleCommit(action: 'DIRECT_EXEC' | 'EXPORT_SQL', safeOnly = false) {
  const targetItems = safeOnly ? safeChangedItems.value : changedItems.value
  if (!targetItems.length) {
    ElMessage.warning('没有可执行的待变更表')
    return
  }
  const env = currentEnv.value
  if (action === 'DIRECT_EXEC') {
    const includesHighRisk = targetItems.some((i) => i.highRisk)
    if (includesHighRisk && !confirmHighRisk.value) {
      ElMessage.warning('本批包含高危变更，请先勾选下方高危风险确认')
      return
    }
    try {
      await ElMessageBox.confirm(
        `确认立即在「${env?.envCode}（${env?.envName || env?.envCode}）」直连执行这 ${targetItems.length} 张表的 DDL 变更？`,
        '确认直连同步物化',
        { type: includesHighRisk ? 'error' : 'warning', confirmButtonText: '确认执行', cancelButtonText: '取消' }
      )
    } catch {
      return
    }
  }

  committing.value = true
  try {
    const res = await publishApi.commitBatch({
      environmentId: environmentId.value,
      items: targetItems.map((i) => ({ modelTableId: i.modelTableId, modelVersionNo: i.modelVersionNo })),
      action,
      remark: remark.value.trim() || undefined,
      confirmHighRisk: confirmHighRisk.value,
    })
    commitResult.value = res
    committedAction.value = action

    if (action === 'EXPORT_SQL' && res.batch && res.batch.plans.length) {
      const content = buildSqlBundle(res.batch.batchNo, res.batch.envCode, res.batch.plans, res.batch.remark ?? '')
      const filename = `${res.batch.batchNo}-${res.batch.envCode}-${res.batch.plans.length}tables.sql`
      lastDownloadedSql.value = content
      lastDownloadedFilename.value = filename
      triggerDownload(content, filename)
    }

    stage.value = 'receipt'
    emit('completed')
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    committing.value = false
  }
}

function closeWizard() {
  emit('update:modelValue', false)
}

function goViewRecords() {
  emit('update:modelValue', false)
  emit('view-records')
}

async function copyDownloadedSql() {
  if (!lastDownloadedSql.value) return
  await navigator.clipboard.writeText(lastDownloadedSql.value)
  ElMessage.success('合并 SQL 已复制到剪贴板')
}

watch(
  () => props.modelValue,
  async (visible) => {
    if (!visible) return
    previewResult.value = null
    commitResult.value = null
    remark.value = ''
    confirmHighRisk.value = false
    lastDownloadedSql.value = ''
    lastDownloadedFilename.value = ''
    layerFilter.value = null

    Object.keys(customVersions).forEach((k) => delete customVersions[Number(k)])
    if (props.initialCustomVersions) {
      Object.assign(customVersions, props.initialCustomVersions)
    }

    environmentId.value =
      props.initialEnvId && props.environments.some((e) => e.id === props.initialEnvId)
        ? props.initialEnvId
        : props.environments[0]?.id ?? 1

    const hasExplicitTables = Boolean(props.initialTableIds && props.initialTableIds.length)
    enteredViaPreselect.value = hasExplicitTables
    subjectAreaFilter.value = hasExplicitTables ? null : (props.initialSubjectAreaId ?? null)

    if (hasExplicitTables && props.initialTableIds) {
      selectedIds.value = [...props.initialTableIds]
      // Skip table picking entirely — jump straight to live read-only preview!
      await runDryRunPreview()
    } else {
      stage.value = 'pick'
      selectedIds.value = candidateTables.value
        .filter((t) => envSyncStatus(t).kind !== 'SYNCED')
        .map((t) => t.id)
      syncTableSelectionUI()
    }
  }
)

watch([subjectAreaFilter, layerFilter], () => {
  if (props.modelValue && stage.value === 'pick') syncTableSelectionUI()
})
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    :title="dialogTitle"
    width="880px"
    :close-on-click-modal="false"
    destroy-on-close
    @update:model-value="emit('update:modelValue', $event)"
  >
    <!-- Environment Switcher (visible in both Pick and Preview stages) -->
    <div v-if="stage !== 'receipt'" class="env-selector-row">
      <span class="field-label">目标环境</span>
      <div class="env-pills">
        <button
          v-for="env in environments"
          :key="env.id"
          type="button"
          class="env-card-btn"
          :class="{
            active: environmentId === env.id,
            'is-controlled': env.controlMode !== 'DIRECT',
          }"
          @click="switchEnvironment(env.id)"
        >
          <div class="env-card-top">
            <span class="env-code">{{ env.envCode }}</span>
            <span class="env-name">{{ env.envName || env.envCode }}</span>
          </div>
          <span class="env-policy">{{ controlModeBadge(env.controlMode).label }}</span>
        </button>
      </div>
    </div>

    <!-- STAGE 1: Pick Tables (only when opened without pre-selected tables, or user clicked "调整选表") -->
    <div v-if="stage === 'pick'" class="stage-pane">
      <div class="filter-bar">
        <div class="filter-left">
          <SubjectAreaTreeSelect
            v-model="subjectAreaFilter"
            :subject-areas="subjectAreas"
            placeholder="全部主题域"
            style="width: 190px"
          />
          <el-select v-model="layerFilter" clearable placeholder="全部分层" style="width: 120px">
            <el-option v-for="l in layers" :key="l.id" :label="l.code" :value="l.id" />
          </el-select>
        </div>
        <div class="filter-right">
          <el-button size="small" type="primary" plain @click="selectAllPendingUpdates">
            勾选待更新 / 未部署 ({{ pendingUpdateCandidateIds.length }})
          </el-button>
          <el-button size="small" @click="clearSelection">清空</el-button>
        </div>
      </div>

      <el-table
        ref="pickerTableRef"
        :data="candidateTables"
        row-key="id"
        max-height="340"
        border
        @selection-change="onPickerSelectionChange"
      >
        <el-table-column type="selection" width="44" />
        <el-table-column label="分层" width="74">
          <template #default="{ row }">
            <el-tag size="small" effect="light">{{ row.layerCode }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="模型表" min-width="210">
          <template #default="{ row }">
            <div><code>{{ row.tableName }}</code></div>
            <div class="sub-cn">{{ row.cnName }} · {{ row.logicalDbName }}</div>
          </template>
        </el-table-column>
        <el-table-column :label="`${currentEnv?.envCode ?? ''} 现状`" width="175">
          <template #default="{ row }">
            <el-tag :type="envSyncStatus(row).tagType" size="small" effect="light">
              {{ envSyncStatus(row).label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="目标版本" width="108">
          <template #default="{ row }">
            <el-input-number
              v-if="row.latestPublishedVersion > 1"
              :model-value="customVersions[row.id] ?? row.latestPublishedVersion"
              :min="1"
              :max="row.latestPublishedVersion"
              size="small"
              controls-position="right"
              style="width: 78px"
              @update:model-value="(val: number | undefined) => (customVersions[row.id] = val ?? row.latestPublishedVersion)"
            />
            <span v-else class="ver-fixed">v{{ row.latestPublishedVersion }}</span>
          </template>
        </el-table-column>
      </el-table>

      <div class="pick-foot">
        <span class="sel-summary">
          已选 <strong>{{ selectedIds.length }}</strong> 张表 · 下一步仅做<strong>只读差异比对</strong>，不会提前生成物化记录
        </span>
      </div>
    </div>

    <!-- STAGE 2: Live Read-Only Dry-Run Preview -->
    <div v-else-if="stage === 'preview'" v-loading="previewLoading" class="stage-pane">
      <div class="preview-banner" :class="currentEnv?.controlMode !== 'DIRECT' ? 'is-controlled' : 'is-direct'">
        <div class="banner-main">
          <el-tag :type="controlModeBadge(currentEnv?.controlMode).tagType" size="small" effect="dark">
            {{ controlModeBadge(currentEnv?.controlMode).label }}
          </el-tag>
          <span>{{ controlModeBadge(currentEnv?.controlMode).hint }}</span>
        </div>
        <div class="banner-actions">
          <el-button size="small" link type="primary" :icon="Refresh" @click="runDryRunPreview">重新比对</el-button>
          <el-button
            size="small"
            link
            @click="stage = 'pick'; syncTableSelectionUI()"
          >
            调整选表
          </el-button>
        </div>
      </div>

      <template v-if="previewResult">
        <div class="summary-chips">
          <el-tag type="primary" effect="light">待变更 {{ previewResult.hasChangeCount }} 张</el-tag>
          <el-tag v-if="previewResult.safeCount" type="success" effect="light">安全 {{ previewResult.safeCount }} 张</el-tag>
          <el-tag v-if="previewResult.highRiskCount" type="danger" effect="light">含高危 {{ previewResult.highRiskCount }} 张</el-tag>
          <el-tag v-if="previewResult.noChangeCount" type="info" effect="light">已同步自动跳过 {{ previewResult.noChangeCount }} 张</el-tag>
          <el-tag v-if="previewResult.errorCount" type="danger" effect="plain">异常 {{ previewResult.errorCount }} 张</el-tag>
          <span class="dryrun-note">（当前仅为实时只读预览，取消关闭不会产生任何记录）</span>
        </div>

        <el-table
          :data="previewItems"
          row-key="modelTableId"
          :expand-row-keys="defaultExpandKeys"
          border
          max-height="320"
        >
          <el-table-column type="expand">
            <template #default="{ row }">
              <div class="expand-sql-box">
                <div v-if="!row.statements.length" class="empty-sql-note">{{ row.message }}</div>
                <div v-for="s in row.statements" :key="s.seqNo" class="sql-item">
                  <div class="sql-item-head">
                    语句 #{{ s.seqNo }} ·
                    <el-tag size="small" :type="dataRiskTag(s.dataRisk).type" effect="light">
                      {{ dataRiskTag(s.dataRisk).text }}
                    </el-tag>
                    <el-tag size="small" :type="runtimeTag(s.runtimeImpact).type" effect="light" style="margin-left: 6px">
                      {{ runtimeTag(s.runtimeImpact).text }}
                    </el-tag>
                  </div>
                  <pre class="mini-ddl">{{ s.ddlSql }}</pre>
                </div>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="模型表与版本" min-width="200">
            <template #default="{ row }">
              <div>
                <code>{{ row.tableName }}</code>
                <span class="muted-ver">v{{ row.modelVersionNo }}</span>
                <span v-if="row.deployedVersionNo != null" class="muted-ver">（线上 v{{ row.deployedVersionNo }}）</span>
              </div>
              <div v-if="row.canonicalTargetKey" class="sub-cn">{{ row.canonicalTargetKey }}</div>
            </template>
          </el-table-column>
          <el-table-column label="线上差异" min-width="190">
            <template #default="{ row }">
              <div class="pill-group">
                <span
                  v-for="(b, idx) in summarizeItemBadges(row)"
                  :key="idx"
                  class="diff-pill"
                  :class="`is-${b.kind}`"
                >
                  {{ b.text }}
                </span>
              </div>
              <div v-if="row.status === 'ERROR'" class="err-inline">{{ row.message }}</div>
            </template>
          </el-table-column>
          <el-table-column label="风险评估" width="166">
            <template #default="{ row }">
              <template v-if="row.status === 'HAS_CHANGES'">
                <div style="display: flex; gap: 4px; flex-wrap: wrap">
                  <el-tag size="small" :type="dataRiskTag(row.maxDataRisk).type" effect="light">
                    {{ dataRiskTag(row.maxDataRisk).text }}
                  </el-tag>
                  <el-tag size="small" :type="runtimeTag(row.maxRuntimeImpact).type" effect="light">
                    {{ runtimeTag(row.maxRuntimeImpact).text }}
                  </el-tag>
                </div>
              </template>
              <span v-else class="sub-cn">-</span>
            </template>
          </el-table-column>
        </el-table>

        <div v-if="changedItems.length" class="commit-extra-box">
          <div class="remark-row">
            <span class="remark-label">变更说明</span>
            <el-input
              v-model="remark"
              size="small"
              clearable
              placeholder="可选，如：订单退款需求上线 / 补充会员等级字段（将记录在物化批次中）"
            />
          </div>
          <div v-if="currentEnv?.controlMode === 'DIRECT' && hasHighRisk" class="high-risk-confirm">
            <el-checkbox v-model="confirmHighRisk">
              我已确认本次包含破坏性或高锁表风险的 DDL，同意在非受控环境（{{ currentEnv.envCode }}）直连执行
            </el-checkbox>
          </div>
        </div>
      </template>
    </div>

    <!-- STAGE 3: Result Receipt -->
    <div v-else class="stage-pane">
      <template v-if="committedAction === 'EXPORT_SQL' && commitResult?.batch">
        <el-result
          icon="success"
          :title="`已打包导出 SQL（批次 ${commitResult.batch.batchNo}）`"
          :sub-title="`合并脚本 ${lastDownloadedFilename} 已自动下载，批次内 ${commitResult.batch.totalPlans} 张表已进入「待核验」状态。DBA 执行完毕后，在「物化记录」中对该批次点一次「整批核验」即可闭环。`"
        >
          <template #extra>
            <el-button :icon="Download" @click="triggerDownload(lastDownloadedSql, lastDownloadedFilename)">
              再次下载 SQL
            </el-button>
            <el-button @click="copyDownloadedSql">
              复制全部 SQL
            </el-button>
          </template>
        </el-result>
      </template>

      <template v-else-if="commitResult">
        <div class="receipt-head">
          <span v-if="commitResult.batch" class="batch-badge">
            物化批次 <code>{{ commitResult.batch.batchNo }}</code> · {{ commitResult.batch.envCode }}
          </span>
          <div class="receipt-tags">
            <el-tag type="success" effect="light">
              成功 {{ commitResult.execItems.filter((i) => i.outcome === 'SUCCEEDED').length }}
            </el-tag>
            <el-tag
              v-if="commitResult.execItems.some((i) => i.outcome === 'SKIPPED')"
              type="warning"
              effect="light"
            >
              跳过 {{ commitResult.execItems.filter((i) => i.outcome === 'SKIPPED').length }}
            </el-tag>
            <el-tag
              v-if="commitResult.execItems.some((i) => i.outcome === 'FAILED')"
              type="danger"
              effect="light"
            >
              失败 {{ commitResult.execItems.filter((i) => i.outcome === 'FAILED').length }}
            </el-tag>
          </div>
        </div>
        <el-table :data="commitResult.execItems" size="small" border max-height="300">
          <el-table-column label="单号" width="70">
            <template #default="{ row }">#{{ row.planId }}</template>
          </el-table-column>
          <el-table-column label="模型表" width="180">
            <template #default="{ row }"><code>{{ row.tableName }}</code></template>
          </el-table-column>
          <el-table-column label="结果" width="90">
            <template #default="{ row }">
              <el-tag :type="outcomeTag(row.outcome).type" size="small" effect="light">
                {{ outcomeTag(row.outcome).label }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="message" label="说明" min-width="220" />
        </el-table>
      </template>
    </div>

    <template #footer>
      <template v-if="stage === 'pick'">
        <el-button @click="closeWizard">取消</el-button>
        <el-button type="primary" :disabled="!selectedIds.length" @click="runDryRunPreview">
          下一步：实时比对线上差异（已选 {{ selectedIds.length }} 张）
        </el-button>
      </template>

      <template v-else-if="stage === 'preview'">
        <el-button v-if="!enteredViaPreselect" :icon="ArrowLeft" @click="stage = 'pick'; syncTableSelectionUI()">
          上一步
        </el-button>
        <el-button @click="closeWizard">取消</el-button>

        <template v-if="changedItems.length && currentEnv">
          <!-- DIRECT (Uncontrolled) -->
          <template v-if="currentEnv.controlMode === 'DIRECT'">
            <el-button :icon="Download" :loading="committing" @click="handleCommit('EXPORT_SQL')">
              仅打包导出 SQL
            </el-button>
            <el-button
              type="primary"
              :icon="Promotion"
              :loading="committing"
              :disabled="hasHighRisk && !confirmHighRisk"
              @click="handleCommit('DIRECT_EXEC')"
            >
              立即同步到 {{ currentEnv.envCode }}（{{ changedItems.length }} 张）
            </el-button>
          </template>

          <!-- CONTROLLED_EXPORT_ONLY -->
          <template v-else-if="currentEnv.controlMode === 'CONTROLLED_EXPORT_ONLY'">
            <el-button
              type="primary"
              :icon="Download"
              :loading="committing"
              @click="handleCommit('EXPORT_SQL')"
            >
              打包导出 SQL 并记为待核验（{{ changedItems.length }} 张）
            </el-button>
          </template>

          <!-- CONTROLLED_ALLOW_SAFE_DIRECT -->
          <template v-else>
            <el-button
              type="primary"
              :icon="Download"
              :loading="committing"
              @click="handleCommit('EXPORT_SQL')"
            >
              打包导出全部 SQL（{{ changedItems.length }} 张）
            </el-button>
            <el-button
              v-if="safeChangedItems.length && perms.canManageWorkspaceConfig.value"
              type="success"
              :icon="Promotion"
              :loading="committing"
              @click="handleCommit('DIRECT_EXEC', true)"
            >
              直连执行安全表（{{ safeChangedItems.length }} 张）
            </el-button>
          </template>
        </template>
      </template>

      <template v-else>
        <el-button @click="goViewRecords">查看物化记录</el-button>
        <el-button type="primary" :icon="Check" @click="closeWizard">完成</el-button>
      </template>
    </template>
  </el-dialog>
</template>

<style scoped>
.env-selector-row {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 14px;
}

.field-label {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  flex: none;
}

.env-pills {
  display: flex;
  gap: 10px;
  flex: 1;
  flex-wrap: wrap;
}

.env-card-btn {
  flex: 1;
  min-width: 140px;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 3px;
  padding: 8px 12px;
  border-radius: 6px;
  border: 1px solid #dcdfe6;
  background: #ffffff;
  cursor: pointer;
  transition: all 0.15s;
}

.env-card-btn:hover {
  border-color: #91caff;
}

.env-card-btn.active {
  border-color: #1677ff;
  background: #eff6ff;
}

.env-card-btn.is-controlled.active {
  border-color: #ff4d4f;
  background: #fff2f0;
}

.env-card-top {
  display: flex;
  align-items: center;
  gap: 6px;
}

.env-code {
  font-size: 14px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.env-name {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.env-card-btn.active .env-code {
  color: #1677ff;
}

.env-card-btn.is-controlled.active .env-code {
  color: #cf1322;
}

.env-policy {
  font-size: 11px;
  color: var(--el-text-color-secondary);
}

.stage-pane {
  min-height: 200px;
}

.filter-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 10px;
  flex-wrap: wrap;
}

.filter-left,
.filter-right {
  display: flex;
  align-items: center;
  gap: 8px;
}

.sub-cn {
  font-size: 11px;
  color: var(--el-text-color-secondary);
}

.ver-fixed {
  font-size: 12px;
  color: var(--el-text-color-regular);
}

.pick-foot {
  margin-top: 10px;
}

.sel-summary {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.preview-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 9px 12px;
  border-radius: 6px;
  margin-bottom: 12px;
  font-size: 12px;
}

.preview-banner.is-direct {
  background: #f0f9eb;
  border: 1px solid #d1edc4;
  color: #2f7a18;
}

.preview-banner.is-controlled {
  background: #fff7e6;
  border: 1px solid #ffd591;
  color: #ad4e00;
}

.banner-main {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: 1;
}

.banner-actions {
  display: flex;
  align-items: center;
  gap: 4px;
  flex: none;
}

.summary-chips {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}

.dryrun-note {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.expand-sql-box {
  padding: 10px 14px;
  background: #f8fafc;
}

.empty-sql-note {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.sql-item + .sql-item {
  margin-top: 10px;
}

.sql-item-head {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  margin-bottom: 4px;
}

.mini-ddl {
  margin: 0;
  padding: 10px 12px;
  border-radius: 6px;
  background: #0f172a;
  color: #e2e8f0;
  font-size: 12px;
  font-family: 'JetBrains Mono', Menlo, Consolas, monospace;
  overflow: auto;
  white-space: pre-wrap;
}

.muted-ver {
  margin-left: 5px;
  font-size: 11px;
  color: var(--el-text-color-secondary);
}

.pill-group {
  display: flex;
  gap: 5px;
  flex-wrap: wrap;
}

.diff-pill {
  padding: 1px 6px;
  border-radius: 4px;
  font-size: 11px;
  font-weight: 500;
}

.diff-pill.is-create,
.diff-pill.is-add {
  background: #f6ffed;
  color: #389e0d;
  border: 1px solid #b7eb8f;
}

.diff-pill.is-modify {
  background: #fffbe6;
  color: #d48806;
  border: 1px solid #ffe58f;
}

.diff-pill.is-drop {
  background: #fff2f0;
  color: #cf1322;
  border: 1px solid #ffccc7;
}

.diff-pill.is-synced {
  background: #f5f7fa;
  color: #909399;
  border: 1px solid #e4e7ed;
}

.err-inline {
  margin-top: 4px;
  font-size: 11px;
  color: #cf1322;
}

.commit-extra-box {
  margin-top: 12px;
  padding: 10px 12px;
  background: #f8fafc;
  border: 1px solid #e6eaf2;
  border-radius: 6px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.remark-row {
  display: flex;
  align-items: center;
  gap: 10px;
}

.remark-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--el-text-color-regular);
  flex: none;
}

.high-risk-confirm {
  padding-top: 4px;
  border-top: 1px dashed #e6eaf2;
}

.receipt-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
  flex-wrap: wrap;
  gap: 8px;
}

.batch-badge {
  font-size: 13px;
  font-weight: 600;
}

.receipt-tags {
  display: flex;
  gap: 8px;
}
</style>
