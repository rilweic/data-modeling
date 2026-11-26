<script setup lang="ts">
import { ElMessage, ElMessageBox } from 'element-plus'
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  envApi,
  modelingApi,
  publishApi,
  type ComplianceReportView,
  type EnvironmentView,
  type ModelTableSummary,
} from '../../api/modeling'
import PageHeader from '../../components/PageHeader.vue'
import { usePermissions } from '../../utils/rbac'

interface AuditDetail {
  totalColumns?: number
  boundColumns?: number
  unboundColumns?: string[]
  deployedVersionNo?: number | null
  latestVersionNo?: number | null
  scoreBreakdown?: {
    boundBaseScore?: number
    namingPenalty?: number
    versionDriftPenalty?: number
    schemaDriftPenalty?: number
  }
  driftDiffs?: string[]
  findings?: string[]
}

const route = useRoute()
const router = useRouter()
const perms = usePermissions()
const loading = ref(false)
const running = ref(false)
const batchRunning = ref(false)
const reports = ref<ComplianceReportView[]>([])
const tables = ref<ModelTableSummary[]>([])
const environments = ref<EnvironmentView[]>([])

const auditReq = reactive({
  modelTableId: null as number | null,
  environmentId: 1,
})

const historyDrawer = reactive({
  visible: false,
  title: '',
  rows: [] as ComplianceReportView[],
})

const detailDrawer = reactive({
  visible: false,
  reconciling: false,
  reauditing: false,
  report: null as ComplianceReportView | null,
})

const latestReports = computed(() => {
  const seen = new Set<string>()
  const result: ComplianceReportView[] = []
  for (const r of reports.value) {
    const key = `${r.modelTableId}:${r.environmentId}`
    if (!seen.has(key)) {
      seen.add(key)
      result.push(r)
    }
  }
  return result
})

function historyFor(row: ComplianceReportView): ComplianceReportView[] {
  return reports.value.filter(
    (r) => r.modelTableId === row.modelTableId && r.environmentId === row.environmentId
  )
}

function parseDetail(detailJson: string): AuditDetail {
  try {
    return JSON.parse(detailJson) as AuditDetail
  } catch {
    return {}
  }
}

function formatTime(ts?: string | null) {
  if (!ts) return '-'
  return ts.replace('T', ' ').slice(0, 16)
}

function driftMeta(status: string): { text: string; type: 'success' | 'warning' | 'danger' | 'info' } {
  const map: Record<string, { text: string; type: 'success' | 'warning' | 'danger' | 'info' }> = {
    NONE: { text: '与线上一致', type: 'success' },
    DRIFTED: { text: '存在结构漂移', type: 'danger' },
    TARGET_DROPPED: { text: '目标表缺失', type: 'danger' },
    NOT_DEPLOYED: { text: '尚未部署', type: 'info' },
    UNKNOWN: { text: '无法采集', type: 'warning' },
  }
  return map[status] ?? { text: status, type: 'info' }
}

function summaryFindings(row: ComplianceReportView): string[] {
  const d = parseDetail(row.detailJson)
  const list = [...(d.findings ?? [])]
  if (
    !list.length &&
    row.complianceScore < 100 &&
    d.totalColumns &&
    d.boundColumns !== undefined &&
    d.boundColumns < d.totalColumns
  ) {
    const unboundCnt = d.totalColumns - d.boundColumns
    list.push(`有 ${unboundCnt}/${d.totalColumns} 列未绑定数据元（落标率 ${Math.round((d.boundColumns * 100) / d.totalColumns)}%）`)
  }
  return list
}

function scoreBreakdownLines(row: ComplianceReportView): Array<{ label: string; value: string; penalty?: boolean }> {
  const d = parseDetail(row.detailJson)
  const total = d.totalColumns ?? 0
  const bound = d.boundColumns ?? 0
  const baseScore =
    d.scoreBreakdown?.boundBaseScore ?? (total > 0 ? Number(((bound * 100) / total).toFixed(2)) : 0)
  const namingPenalty = d.scoreBreakdown?.namingPenalty ?? (row.namingOk ? 0 : 15)
  const versionPenalty = d.scoreBreakdown?.versionDriftPenalty ?? row.versionDriftCount * 5
  const schemaPenalty =
    d.scoreBreakdown?.schemaDriftPenalty ??
    (row.schemaDriftStatus === 'DRIFTED' || row.schemaDriftStatus === 'TARGET_DROPPED' ? 20 : 0)

  const lines: Array<{ label: string; value: string; penalty?: boolean }> = [
    { label: `字段落标基础分（${bound}/${total} 列已绑定数据元）`, value: `${baseScore} 分` },
  ]
  if (namingPenalty > 0) lines.push({ label: '表名不符合分层命名规范', value: `-${namingPenalty} 分`, penalty: true })
  if (versionPenalty > 0)
    lines.push({ label: `数据元版本漂移（${row.versionDriftCount} 列）`, value: `-${versionPenalty} 分`, penalty: true })
  if (schemaPenalty > 0) lines.push({ label: '线上物理表结构漂移/缺失', value: `-${schemaPenalty} 分`, penalty: true })
  return lines
}

function diffChipKind(line: string): 'add' | 'drop' | 'modify' {
  if (line.startsWith('线上新增')) return 'add'
  if (line.startsWith('线上缺失')) return 'drop'
  return 'modify'
}

async function load() {
  loading.value = true
  try {
    const [rList, tList, eList] = await Promise.all([
      publishApi.listAuditReports(),
      modelingApi.listTables(),
      envApi.listEnvironments(),
    ])
    reports.value = rList
    tables.value = tList.filter((t) => t.latestPublishedVersion > 0)
    environments.value = eList
    if (tables.value.length && !auditReq.modelTableId) {
      auditReq.modelTableId = tables.value[0].id
    }
    const qTableId = Number(route.query.tableId)
    const qEnvId = Number(route.query.envId)
    if (qTableId && !Number.isNaN(qTableId) && tables.value.some((t) => t.id === qTableId)) {
      auditReq.modelTableId = qTableId
    }
    if (qEnvId && !Number.isNaN(qEnvId) && eList.some((e) => e.id === qEnvId)) {
      auditReq.environmentId = qEnvId
    }
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    loading.value = false
  }
}

async function runAudit() {
  if (!auditReq.modelTableId) {
    ElMessage.warning('请先定版至少一张模型表')
    return
  }
  running.value = true
  try {
    const rep = await publishApi.runAudit({
      modelTableId: auditReq.modelTableId,
      environmentId: auditReq.environmentId,
    })
    ElMessage.success(`稽核完成：落标得分 ${rep.complianceScore} 分，${driftMeta(rep.schemaDriftStatus).text}`)
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    running.value = false
  }
}

function openHistory(row: ComplianceReportView) {
  historyDrawer.title = `${row.tableName}（${row.envCode}）历史稽核记录`
  historyDrawer.rows = historyFor(row)
  historyDrawer.visible = true
}

function openDetail(row: ComplianceReportView) {
  detailDrawer.report = row
  detailDrawer.visible = true
}

async function reauditCurrent() {
  if (!detailDrawer.report) return
  detailDrawer.reauditing = true
  try {
    const fresh = await publishApi.runAudit({
      modelTableId: detailDrawer.report.modelTableId,
      environmentId: detailDrawer.report.environmentId,
    })
    detailDrawer.report = fresh
    ElMessage.success('已重新采集线上结构并刷新评分明细')
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    detailDrawer.reauditing = false
  }
}

async function runBatchAudit() {
  const env = environments.value.find((e) => e.id === auditReq.environmentId)
  batchRunning.value = true
  try {
    const res = await publishApi.runBatchAudit({ environmentId: auditReq.environmentId })
    if (res.failedCount === 0) {
      ElMessage.success(`已完成 ${env?.envCode ?? ''} 环境全部 ${res.succeededCount} 张已定版模型表的批量稽核`)
    } else {
      ElMessage.warning(
        `批量稽核完成：成功 ${res.succeededCount} 张，失败 ${res.failedCount} 张（${res.errors[0] || ''}）`
      )
    }
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    batchRunning.value = false
  }
}

function goPublishForReport(row: ComplianceReportView) {
  detailDrawer.visible = false
  router.push({
    path: `/modeling/tables/${row.modelTableId}`,
    query: { tab: 'deployments' },
  })
}

async function reconcileFromLive(row: ComplianceReportView) {
  detailDrawer.reconciling = true
  try {
    const res = await publishApi.reconcileFromLive({
      modelTableId: row.modelTableId,
      environmentId: row.environmentId,
    })
    detailDrawer.visible = false
    try {
      await ElMessageBox.confirm(
        `已按线上结构回写模型草稿（保留 ${res.preservedColumns} 列标准元数据，新增待确认 ${res.addedLiveColumnsNeedsReview} 列）。是否立即前往「模型设计」打开该表草稿复核并定版？`,
        '草稿回写成功',
        { confirmButtonText: '立即去编辑草稿', cancelButtonText: '稍后再说', type: 'success' }
      )
      router.push({ path: '/modeling', query: { editTableId: String(row.modelTableId) } })
    } catch {
      // user chose later
    }
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    detailDrawer.reconciling = false
  }
}

onMounted(load)
</script>

<template>
  <el-card shadow="never">
    <PageHeader
      title="落标稽核"
      description="默认展示每张模型表在各环境的最近一次稽核结果；可展开评分组成、查看线上列级漂移差异并执行双向和解"
    >
      <div v-if="perms.canRunAudit.value" style="display: flex; gap: 8px; align-items: center; flex-wrap: wrap">
        <el-select v-model="auditReq.modelTableId" placeholder="选择模型表" style="width: 190px">
          <el-option v-for="t in tables" :key="t.id" :label="t.tableName" :value="t.id" />
        </el-select>
        <el-select v-model="auditReq.environmentId" style="width: 96px">
          <el-option v-for="e in environments" :key="e.id" :label="e.envCode" :value="e.id" />
        </el-select>
        <el-button :loading="running" @click="runAudit">单表稽核</el-button>
        <el-button type="primary" :loading="batchRunning" @click="runBatchAudit">一键全量稽核</el-button>
      </div>
    </PageHeader>

    <div class="toolbar-summary">
      当前展示最新结果 <strong>{{ latestReports.length }}</strong> 条（累计历史记录 {{ reports.length }} 条）
    </div>

    <el-table v-loading="loading" :data="latestReports">
      <el-table-column label="模型表" min-width="180">
        <template #default="{ row }">
          <code>{{ row.tableName }}</code>
          <div class="sub-info">
            部署基线：{{ parseDetail(row.detailJson).deployedVersionNo ? `v${parseDetail(row.detailJson).deployedVersionNo}` : '未部署' }}
            <span v-if="parseDetail(row.detailJson).latestVersionNo"> · 最新设计 v{{ parseDetail(row.detailJson).latestVersionNo }}</span>
          </div>
        </template>
      </el-table-column>

      <el-table-column prop="envCode" label="环境" width="78">
        <template #default="{ row }">
          <el-tag :type="row.envCode === 'PROD' ? 'danger' : 'primary'" size="small" effect="light">{{ row.envCode }}</el-tag>
        </template>
      </el-table-column>

      <el-table-column label="落标得分" width="136">
        <template #default="{ row }">
          <div class="score-cell" @click="openDetail(row)">
            <el-tag
              :type="row.complianceScore >= 85 ? 'success' : row.complianceScore >= 60 ? 'warning' : 'danger'"
              effect="light"
            >
              {{ row.complianceScore }} 分
            </el-tag>
            <div v-if="parseDetail(row.detailJson).totalColumns" class="sub-info">
              落标 {{ parseDetail(row.detailJson).boundColumns }}/{{ parseDetail(row.detailJson).totalColumns }} 列
            </div>
          </div>
        </template>
      </el-table-column>

      <el-table-column label="线上结构状态" width="136">
        <template #default="{ row }">
          <el-tag :type="driftMeta(row.schemaDriftStatus).type" effect="light">
            {{ driftMeta(row.schemaDriftStatus).text }}
          </el-tag>
        </template>
      </el-table-column>

      <el-table-column label="评分扣分项与说明" min-width="240">
        <template #default="{ row }">
          <span v-if="row.complianceScore >= 100 && !summaryFindings(row).length" class="pass-text">
            全部合规（100 分）
          </span>
          <span v-else class="finding-text">
            {{ summaryFindings(row).join('；') }}
          </span>
        </template>
      </el-table-column>

      <el-table-column label="最近稽核时间" width="142">
        <template #default="{ row }">
          <span class="time-text">{{ formatTime(row.auditedAt) }}</span>
        </template>
      </el-table-column>

      <el-table-column label="操作" width="200" fixed="right">
        <template #default="{ row }">
          <el-button
            link
            :type="row.schemaDriftStatus === 'DRIFTED' ? 'danger' : 'primary'"
            @click="openDetail(row)"
          >
            {{ row.schemaDriftStatus === 'DRIFTED' ? '查看差异与和解' : '评分详情' }}
          </el-button>
          <el-button link @click="openHistory(row)">
            历史 ({{ historyFor(row).length }})
          </el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog
      v-model="detailDrawer.visible"
      :title="detailDrawer.report ? `${detailDrawer.report.tableName}（${detailDrawer.report.envCode}）稽核详情与差异和解` : '稽核详情'"
      width="740px"
      destroy-on-close
    >
      <template v-if="detailDrawer.report">
        <div class="detail-head">
          <div>
            <el-tag
              :type="detailDrawer.report.complianceScore >= 85 ? 'success' : detailDrawer.report.complianceScore >= 60 ? 'warning' : 'danger'"
              size="large"
              effect="light"
            >
              综合得分 {{ detailDrawer.report.complianceScore }} 分
            </el-tag>
            <el-tag :type="driftMeta(detailDrawer.report.schemaDriftStatus).type" effect="light" style="margin-left: 8px">
              {{ driftMeta(detailDrawer.report.schemaDriftStatus).text }}
            </el-tag>
          </div>
          <el-button size="small" :loading="detailDrawer.reauditing" @click="reauditCurrent">重新采集稽核</el-button>
        </div>

        <div class="section-block">
          <div class="block-title">评分组成说明</div>
          <div class="breakdown-list">
            <div v-for="(item, idx) in scoreBreakdownLines(detailDrawer.report)" :key="idx" class="breakdown-row">
              <span>{{ item.label }}</span>
              <strong :class="{ 'is-penalty': item.penalty }">{{ item.value }}</strong>
            </div>
          </div>
          <div
            v-if="parseDetail(detailDrawer.report.detailJson).unboundColumns?.length"
            class="unbound-box"
          >
            <span class="unbound-label">未绑定数据元字段：</span>
            <el-tag
              v-for="c in parseDetail(detailDrawer.report.detailJson).unboundColumns"
              :key="c"
              size="small"
              type="info"
              effect="light"
            >
              {{ c }}
            </el-tag>
          </div>
        </div>

        <div v-if="detailDrawer.report.schemaDriftStatus === 'DRIFTED'" class="section-block">
          <div class="block-title">线上物理表与已部署模型的列级差异</div>
          <ul v-if="parseDetail(detailDrawer.report.detailJson).driftDiffs?.length" class="drift-list">
            <li
              v-for="(diff, idx) in parseDetail(detailDrawer.report.detailJson).driftDiffs"
              :key="idx"
              class="drift-item"
              :class="`is-${diffChipKind(diff)}`"
            >
              {{ diff }}
            </li>
          </ul>
          <el-alert
            v-else
            type="info"
            :closable="false"
            title="该记录为旧版稽核快照，请点击右上角「重新采集稽核」生成逐列差异清单"
          />

          <div class="reconcile-grid">
            <div class="reconcile-card">
              <div class="reconcile-title">方案 A：以模型为准（修复线上）</div>
              <div class="reconcile-desc">
                保留当前模型设计作为唯一真相，前往「模型物化」重新生成物化单，通过 DDL 将线上物理表拉齐。
              </div>
              <el-button
                v-if="perms.canManageModels.value"
                type="primary"
                size="small"
                @click="goPublishForReport(detailDrawer.report)"
              >
                生成物化单
              </el-button>
            </div>
            <div class="reconcile-card">
              <div class="reconcile-title">方案 B：以线上为准（回写草稿）</div>
              <div class="reconcile-desc">
                保留模型中已有的数据元绑定与业务注释，将线上新增或变更的列同步回写到模型草稿中供人工复核。
              </div>
              <el-button
                v-if="perms.canManageModels.value"
                type="warning"
                size="small"
                :loading="detailDrawer.reconciling"
                @click="reconcileFromLive(detailDrawer.report)"
              >
                回写并前往草稿
              </el-button>
            </div>
          </div>
        </div>

        <div class="section-block">
          <div class="block-title">完整稽核发现项</div>
          <el-empty v-if="!summaryFindings(detailDrawer.report).length" description="未发现问题项" :image-size="56" />
          <ul v-else class="finding-list">
            <li v-for="(f, idx) in summaryFindings(detailDrawer.report)" :key="idx">{{ f }}</li>
          </ul>
        </div>
      </template>
    </el-dialog>

    <el-dialog v-model="historyDrawer.visible" :title="historyDrawer.title" width="720px" destroy-on-close>
      <el-table :data="historyDrawer.rows" size="small">
        <el-table-column label="稽核时间" width="144">
          <template #default="{ row }">{{ formatTime(row.auditedAt) }}</template>
        </el-table-column>
        <el-table-column label="得分" width="84">
          <template #default="{ row }">
            <el-tag
              :type="row.complianceScore >= 85 ? 'success' : row.complianceScore >= 60 ? 'warning' : 'danger'"
              size="small"
              effect="light"
            >
              {{ row.complianceScore }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="结构状态" width="114">
          <template #default="{ row }">
            <el-tag :type="driftMeta(row.schemaDriftStatus).type" size="small" effect="light">
              {{ driftMeta(row.schemaDriftStatus).text }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="说明" min-width="200">
          <template #default="{ row }">
            {{ summaryFindings(row).length ? summaryFindings(row).join('；') : '全部合规（100 分）' }}
          </template>
        </el-table-column>
      </el-table>
    </el-dialog>
  </el-card>
</template>

<style scoped>
.toolbar-summary {
  margin-bottom: 12px;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.sub-info {
  margin-top: 2px;
  font-size: 11px;
  color: var(--el-text-color-secondary);
}

.score-cell {
  cursor: pointer;
}

.pass-text {
  color: #389e0d;
  font-weight: 500;
}

.finding-text {
  color: var(--el-text-color-regular);
  font-size: 13px;
}

.time-text {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.detail-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 18px;
}

.section-block {
  margin-bottom: 20px;
}

.block-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  margin-bottom: 10px;
}

.breakdown-list {
  border: 1px solid #e6eaf2;
  border-radius: 6px;
  overflow: hidden;
}

.breakdown-row {
  display: flex;
  justify-content: space-between;
  padding: 10px 14px;
  font-size: 13px;
  border-bottom: 1px solid #edf0f5;
  background: #ffffff;
}

.breakdown-row:last-child {
  border-bottom: none;
}

.is-penalty {
  color: #cf1322;
}

.unbound-box {
  margin-top: 10px;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.unbound-label {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.drift-list {
  list-style: none;
  margin: 0 0 14px;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.drift-item {
  padding: 8px 12px;
  border-radius: 6px;
  font-size: 13px;
}

.drift-item.is-add {
  background: #fffbe6;
  border: 1px solid #ffe58f;
  color: #ad6800;
}

.drift-item.is-drop {
  background: #fff2f0;
  border: 1px solid #ffccc7;
  color: #cf1322;
}

.drift-item.is-modify {
  background: #f0f7ff;
  border: 1px solid #bae0ff;
  color: #0958d9;
}

.reconcile-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  margin-top: 12px;
}

.reconcile-card {
  padding: 14px;
  border: 1px solid #e6eaf2;
  border-radius: 6px;
  background: #f8fafc;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  gap: 10px;
}

.reconcile-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.reconcile-desc {
  font-size: 12px;
  color: var(--el-text-color-regular);
  line-height: 1.5;
}

.finding-list {
  margin: 0;
  padding-left: 18px;
  color: var(--el-text-color-regular);
  font-size: 13px;
  line-height: 1.7;
}
</style>
