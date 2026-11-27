<script setup lang="ts">
import { Check, CopyDocument, Download, Refresh, Search } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  envApi,
  publishApi,
  type BatchPlanActionResult,
  type EnvironmentView,
  type PublishBatchView,
  type PublishPlanView,
  type TargetLockView,
} from '../../api/modeling'
import PageHeader from '../../components/PageHeader.vue'
import { usePermissions } from '../../utils/rbac'
import { buildSqlBundle, triggerSqlDownload } from '../../utils/sqlBundle'

const router = useRouter()
const perms = usePermissions()
const loading = ref(false)
const actionLoadingId = ref<number | null>(null)

const batches = ref<PublishBatchView[]>([])
const locks = ref<TargetLockView[]>([])
const environments = ref<EnvironmentView[]>([])

const statusTab = ref<'ALL' | 'PENDING_VERIFY' | 'COMPLETED' | 'ABNORMAL'>('ALL')
const envFilter = ref('ALL')
const searchKeyword = ref('')

const sqlDialog = reactive({
  visible: false,
  exporting: false,
  locked: false,
  title: '',
  subtitle: '',
  batch: null as PublishBatchView | null,
  plans: [] as PublishPlanView[],
  mergedSql: '',
  filename: '',
})

const APPROVAL_LOCKED_STATUSES = ['PENDING_APPROVAL', 'NEEDS_APPROVAL', 'REJECTED']

function isApprovalLockedPlan(plan: PublishPlanView): boolean {
  return APPROVAL_LOCKED_STATUSES.includes(plan.status)
}

const verifyResultDialog = reactive({
  visible: false,
  title: '',
  result: null as BatchPlanActionResult | null,
})

interface DiffSummaryItem {
  kind: 'add' | 'modify' | 'drop' | 'create'
  badge: string
  text: string
}

function summarizeDdl(sql: string): DiffSummaryItem[] {
  const items: DiffSummaryItem[] = []
  const normalized = sql.trim()
  if (/^CREATE\s+TABLE/i.test(normalized)) {
    const match = normalized.match(/CREATE\s+TABLE(?:\s+IF\s+NOT\s+EXISTS)?\s+([^\s(]+)/i)
    items.push({ kind: 'create', badge: '新建表', text: `新建物理表 ${match ? match[1].replace(/`/g, '') : ''}` })
    return items
  }
  for (const m of normalized.matchAll(/ADD\s+COLUMN\s+`?([a-zA-Z0-9_]+)`?\s+([^,;]+)/gi)) {
    items.push({ kind: 'add', badge: '+ 新增字段', text: `${m[1]} (${m[2].trim().slice(0, 48)})` })
  }
  for (const m of normalized.matchAll(/MODIFY\s+COLUMN\s+`?([a-zA-Z0-9_]+)`?\s+([^,;]+)/gi)) {
    items.push({ kind: 'modify', badge: '~ 修改字段', text: `${m[1]} → ${m[2].trim().slice(0, 48)}` })
  }
  for (const m of normalized.matchAll(/DROP\s+COLUMN\s+`?([a-zA-Z0-9_]+)`?/gi)) {
    items.push({ kind: 'drop', badge: '- 删除字段', text: `删除字段 ${m[1]}（不可逆数据风险）` })
  }
  for (const m of normalized.matchAll(/ADD\s+(UNIQUE\s+)?INDEX\s+`?([a-zA-Z0-9_]+)`?\s*\(([^)]+)\)/gi)) {
    const isUniq = Boolean(m[1])
    items.push({
      kind: 'add',
      badge: isUniq ? '+ 唯一索引' : '+ 二级索引',
      text: `${m[2]} (${m[3].replace(/`/g, '')})`,
    })
  }
  for (const m of normalized.matchAll(/DROP\s+INDEX\s+`?([a-zA-Z0-9_]+)`?/gi)) {
    items.push({ kind: 'drop', badge: '- 删除索引', text: `删除二级索引 ${m[1]}` })
  }
  if (!items.length && /COMMENT\s*=/i.test(normalized)) {
    items.push({ kind: 'modify', badge: '~ 更新注释', text: '更新表级物理注释' })
  }
  if (!items.length) {
    items.push({ kind: 'modify', badge: '~ DDL 变更', text: '表结构调整' })
  }
  return items
}

function summarizePlan(plan: PublishPlanView): DiffSummaryItem[] {
  return plan.statements.flatMap((s) => s.ddlSql ? summarizeDdl(s.ddlSql) : [{
    kind: 'modify' as const,
    badge: '结构变更',
    text: `语句 #${s.seqNo} · 数据风险 ${s.dataRisk} · 执行影响 ${s.runtimeImpact}`,
  }])
}

function formatTime(ts?: string | null) {
  return ts ? ts.replace('T', ' ').slice(0, 16) : '-'
}

function batchStatusMeta(batch: PublishBatchView): {
  label: string
  type: 'success' | 'warning' | 'danger' | 'info'
  sub: string
} {
  switch (batch.overallStatus) {
    case 'EXECUTING':
      return { label: '执行中', type: 'warning', sub: `${batch.executingCount} 张表正在执行 DDL` }
    case 'PENDING_APPROVAL':
      return { label: '待审批', type: 'warning', sub: `${batch.approvalCount} 张表等待审批` }
    case 'PENDING_VERIFY':
      return {
        label: '待核验',
        type: 'warning',
        sub: `${batch.pendingVerifyCount} 张表等待外部执行后核验`,
      }
    case 'READY':
      return {
        label: '待处理',
        type: 'warning',
        sub: `共 ${batch.totalPlans} 张表待下载或执行`,
      }
    case 'COMPLETED':
      return {
        label: '已完成',
        type: 'success',
        sub: `${batch.succeededCount}/${batch.totalPlans} 张表已落地同步`,
      }
    case 'PARTIAL_FAILED':
      return {
        label: '部分失败',
        type: 'danger',
        sub: `${batch.succeededCount} 成功 · ${batch.failedCount} 异常`,
      }
    case 'FAILED':
      return {
        label: '异常 / 失败',
        type: 'danger',
        sub: `${batch.failedCount} 张表执行或核验未通过`,
      }
    case 'CANCELLED':
      return {
        label: '已撤销',
        type: 'info',
        sub: '批次已作废归档留痕',
      }
    default:
      return { label: batch.overallStatus, type: 'info', sub: '-' }
  }
}

function planStatusMeta(status: string): { label: string; type: 'success' | 'warning' | 'danger' | 'info' } {
  const map: Record<string, { label: string; type: 'success' | 'warning' | 'danger' | 'info' }> = {
    DRAFT: { label: '草稿', type: 'info' },
    PENDING_APPROVAL: { label: '待审批', type: 'warning' },
    NEEDS_APPROVAL: { label: '待审批', type: 'warning' },
    REJECTED: { label: '审批驳回', type: 'danger' },
    READY: { label: '待处理', type: 'warning' },
    EXPORTED: { label: '待核验', type: 'warning' },
    PREFLIGHT_FAILED: { label: '预检未通过', type: 'danger' },
    EXECUTING: { label: '执行中', type: 'warning' },
    SUCCEEDED: { label: '直连成功', type: 'success' },
    VERIFIED_SUCCEEDED: { label: '核验通过', type: 'success' },
    VERIFY_FAILED: { label: '核验未通过', type: 'danger' },
    PARTIAL_FAILED: { label: '部分失败', type: 'danger' },
    FAILED: { label: '执行失败', type: 'danger' },
    EXECUTION_UNKNOWN: { label: '结果待确认', type: 'danger' },
    UNKNOWN: { label: '结果待确认', type: 'danger' },
    VERIFIED_STALE: { label: '已过期', type: 'info' },
    CANCELLED: { label: '已撤销', type: 'info' },
  }
  return map[status] ?? { label: status, type: 'info' }
}

function dataRiskTag(risk: string) {
  if (risk === 'BREAKING') return { text: '破坏性风险', type: 'danger' as const }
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
  if (outcome === 'SUCCEEDED') return { label: '通过', type: 'success' }
  if (outcome === 'SKIPPED') return { label: '跳过', type: 'info' }
  if (outcome === 'STALE') return { label: '已过期', type: 'warning' }
  return { label: '未通过', type: 'danger' }
}

function canVerifyInEnv(b: PublishBatchView) {
  const isControlled = b.controlMode !== 'DIRECT' || b.envCode.toUpperCase() === 'PROD'
  return isControlled ? perms.canManageWorkspaceConfig.value : perms.canManageModels.value
}

function canVerifyBatch(b: PublishBatchView) {
  return canVerifyInEnv(b) && b.plans.some((p) => p.status === 'EXPORTED' || p.status === 'VERIFY_FAILED')
}

function canCancelBatch(b: PublishBatchView) {
  return b.plans.some((p) => ['DRAFT', 'PENDING_APPROVAL', 'READY', 'VERIFY_FAILED'].includes(p.status))
}

function tableSummaryLabel(b: PublishBatchView): string {
  if (!b.plans.length) return '-'
  if (b.plans.length === 1) return `${b.plans[0].tableName} (v${b.plans[0].modelVersionNo})`
  return `${b.plans[0].tableName} 等 ${b.plans.length} 张表`
}

const envScopedBatches = computed(() =>
  envFilter.value === 'ALL' ? batches.value : batches.value.filter((b) => b.envCode === envFilter.value)
)

const statusCounts = computed(() => {
  const list = envScopedBatches.value
  return {
    ALL: list.length,
    PENDING_VERIFY: list.filter((b) => b.pendingVerifyCount > 0).length,
    COMPLETED: list.filter((b) => b.overallStatus === 'COMPLETED').length,
    ABNORMAL: list.filter((b) => ['PARTIAL_FAILED', 'FAILED', 'CANCELLED'].includes(b.overallStatus)).length,
  }
})

const filteredBatches = computed(() => {
  const kw = searchKeyword.value.trim().toLowerCase()
  return envScopedBatches.value.filter((b) => {
    if (statusTab.value === 'PENDING_VERIFY' && b.pendingVerifyCount === 0) return false
    if (statusTab.value === 'COMPLETED' && b.overallStatus !== 'COMPLETED') return false
    if (statusTab.value === 'ABNORMAL' && !['PARTIAL_FAILED', 'FAILED', 'CANCELLED'].includes(b.overallStatus)) return false
    if (kw) {
      const hit =
        b.batchNo.toLowerCase().includes(kw) ||
        (b.remark ?? '').toLowerCase().includes(kw) ||
        b.plans.some((p) => p.tableName.toLowerCase().includes(kw) || p.canonicalTargetKey.toLowerCase().includes(kw))
      if (!hit) return false
    }
    return true
  })
})

async function load() {
  loading.value = true
  try {
    const [bList, eList, lList] = await Promise.all([
      publishApi.listBatches(),
      envApi.listEnvironments(),
      publishApi.listTargetLocks(),
    ])
    batches.value = bList
    environments.value = eList
    locks.value = lList
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    loading.value = false
  }
}

async function openBatchSql(batch: PublishBatchView, singlePlan?: PublishPlanView) {
  let targetPlans = singlePlan ? [singlePlan] : batch.plans
  const hasLocked = targetPlans.some(isApprovalLockedPlan)

  if (!hasLocked) {
    actionLoadingId.value = batch.id
    try {
      targetPlans = await ensureBackendExported(targetPlans)
    } catch (e: any) {
      ElMessage.error(e.message)
      return
    } finally {
      actionLoadingId.value = null
    }
  }

  const sql = hasLocked ? '' : buildSqlBundle(batch, targetPlans)
  sqlDialog.locked = hasLocked
  sqlDialog.title = singlePlan
    ? `物化单 #${singlePlan.id} · ${singlePlan.tableName} (v${singlePlan.modelVersionNo})`
    : `物化批次 ${batch.batchNo} · 变更摘要与 DDL`
  sqlDialog.subtitle = `${batch.envCode}（${batch.envName || batch.envCode}）· 共 ${targetPlans.length} 张表${batch.remark ? ` · ${batch.remark}` : ''}`
  sqlDialog.batch = batch
  sqlDialog.plans = targetPlans
  sqlDialog.mergedSql = sql
  sqlDialog.filename = singlePlan
    ? `plan-${singlePlan.id}-${singlePlan.tableName}-v${singlePlan.modelVersionNo}-${batch.envCode}.sql`
    : `${batch.batchNo}-${batch.envCode}-${targetPlans.length}tables.sql`
  sqlDialog.visible = true
}

/**
 * Always sends ALL requested plan IDs to server-side exportPlansBatch so that:
 * - approval gates, legacy DROP INDEX checks (including historical completed plans),
 *   and atomic READY -> EXPORTED transitions are enforced on the server;
 * - unvalidated statuses (CANCELLED / FAILED / EXECUTION_UNKNOWN) are excluded by the
 *   server and never spliced back into the SQL bundle.
 */
async function ensureBackendExported(plans: PublishPlanView[]): Promise<PublishPlanView[]> {
  if (!plans.length) {
    throw new Error('当前批次没有可导出的有效发布单')
  }
  const hadReady = plans.some((p) => p.status === 'READY')
  const exported = await publishApi.exportPlansBatch(plans.map((p) => p.id))
  if (hadReady) {
    load()
  }
  return exported
}

async function downloadBatchSql(batch: PublishBatchView) {
  actionLoadingId.value = batch.id
  try {
    const validatedPlans = await ensureBackendExported(batch.plans)
    const sql = buildSqlBundle(batch, validatedPlans)
    const filename = `${batch.batchNo}-${batch.envCode}-${validatedPlans.length}tables.sql`
    triggerSqlDownload(sql, filename)
    ElMessage.success(`已导出并下载合并脚本 ${filename}`)
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    actionLoadingId.value = null
  }
}

async function downloadModalSql() {
  if (!sqlDialog.batch) return
  sqlDialog.exporting = true
  try {
    const validatedPlans = await ensureBackendExported(sqlDialog.plans)
    sqlDialog.plans = validatedPlans
    sqlDialog.mergedSql = buildSqlBundle(sqlDialog.batch, validatedPlans)
    triggerSqlDownload(sqlDialog.mergedSql, sqlDialog.filename)
    ElMessage.success(`已导出并下载脚本 ${sqlDialog.filename}`)
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    sqlDialog.exporting = false
  }
}

async function copyModalSql() {
  if (!sqlDialog.batch) return
  sqlDialog.exporting = true
  try {
    const validatedPlans = await ensureBackendExported(sqlDialog.plans)
    sqlDialog.plans = validatedPlans
    sqlDialog.mergedSql = buildSqlBundle(sqlDialog.batch, validatedPlans)
    await navigator.clipboard.writeText(sqlDialog.mergedSql)
    ElMessage.success('SQL 已通过校验并复制到剪贴板')
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    sqlDialog.exporting = false
  }
}

async function handleVerifyBatch(batch: PublishBatchView) {
  actionLoadingId.value = batch.id
  try {
    const res = await publishApi.verifyBatch(batch.id)
    if (res.failedCount === 0 && res.succeededCount > 0) {
      ElMessage.success(`批次 ${batch.batchNo} 核验全部通过（${res.succeededCount} 张表已更新线上版本基线）`)
    } else {
      verifyResultDialog.title = `批次 ${batch.batchNo} 核验结果`
      verifyResultDialog.result = res
      verifyResultDialog.visible = true
    }
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    actionLoadingId.value = null
  }
}

async function handleVerifySinglePlan(plan: PublishPlanView) {
  try {
    const res = await publishApi.verifyPlan(plan.id)
    if (res.newStatus === 'VERIFIED_SUCCEEDED') {
      ElMessage.success(`表 ${plan.tableName} 核验通过并已更新线上基线`)
    } else {
      ElMessage.warning(`核验结果：${res.newStatus}（${res.reason}）`)
    }
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

async function handleCancelBatch(batch: PublishBatchView) {
  try {
    await ElMessageBox.confirm(
      `确认撤销批次「${batch.batchNo}」中尚未完成的物化单？撤销后记录会归档留痕，无法再用于核验。`,
      '撤销物化批次',
      { type: 'warning', confirmButtonText: '确认撤销', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  actionLoadingId.value = batch.id
  try {
    const res = await publishApi.cancelBatch(batch.id)
    ElMessage.success(`已撤销 ${res.succeededCount} 张物化单`)
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    actionLoadingId.value = null
  }
}

async function handleCancelSinglePlan(plan: PublishPlanView) {
  try {
    await ElMessageBox.confirm(`确认撤销物化单 #${plan.id}（${plan.tableName}）？`, '撤销物化单', {
      type: 'warning',
    })
  } catch {
    return
  }
  try {
    await publishApi.cancelPlan(plan.id)
    ElMessage.success('已撤销该物化单')
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

async function handleCreateContinuationPlan(plan: PublishPlanView) {
  try {
    await ElMessageBox.confirm(
      `确认基于中断单 #${plan.id}（${plan.tableName} v${plan.modelVersionNo}）重新采集线上结构并生成续单？已执行的语句不会重复生成。`,
      '生成中断续单',
      { type: 'warning', confirmButtonText: '生成续单', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    const next = await publishApi.createContinuationPlan(plan.id)
    ElMessage.success(`已生成续单 #${next.id}（继承自 #${plan.id}，共 ${next.statements.length} 条待执行语句）`)
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

async function clearQuarantine(lock: TargetLockView) {
  try {
    const { value } = await ElMessageBox.prompt(
      `请确认已人工核查目标表 ${lock.canonicalTargetKey} 的线上状态，并输入解除隔离原因：`,
      '解除目标表隔离锁',
      { inputPlaceholder: '如：已核查线上表结构一致，允许恢复后续物化' }
    )
    await publishApi.clearQuarantine(lock.id, value || '管理员人工核查解除')
    ElMessage.success('隔离锁已解除')
    load()
  } catch (e: any) {
    if (e !== 'cancel') ElMessage.error(e.message)
  }
}

onMounted(load)
</script>

<template>
  <el-card shadow="never">
    <PageHeader
      title="物化记录"
      description="按物化批次（发布包）统一追踪模型同步台账；受控环境导出交外部执行完成后，在此一键整批核验线上结构"
    >
      <el-button :icon="Refresh" :loading="loading" @click="load">刷新</el-button>
    </PageHeader>

    <el-alert
      v-for="lk in locks.filter((l) => l.lockState === 'QUARANTINED')"
      :key="lk.id"
      type="error"
      :closable="false"
      show-icon
      style="margin-bottom: 14px"
    >
      <template #title>
        目标 <code>{{ lk.canonicalTargetKey }}</code> 已进入隔离保护（单号 #{{ lk.publishPlanId }}）：{{ lk.quarantineReason }}
        <el-button
          v-if="perms.canClearQuarantine.value"
          link
          type="primary"
          style="margin-left: 12px"
          @click="clearQuarantine(lk)"
        >
          核查并解除隔离
        </el-button>
      </template>
    </el-alert>

    <div class="status-tabs-bar">
      <div class="status-pills">
        <button type="button" class="st-tab" :class="{ active: statusTab === 'ALL' }" @click="statusTab = 'ALL'">
          全部 <span class="st-cnt">{{ statusCounts.ALL }}</span>
        </button>
        <button
          type="button"
          class="st-tab"
          :class="{ active: statusTab === 'PENDING_VERIFY' }"
          @click="statusTab = 'PENDING_VERIFY'"
        >
          待核验
          <span class="st-cnt" :class="{ 'is-warn': statusCounts.PENDING_VERIFY > 0 }">
            {{ statusCounts.PENDING_VERIFY }}
          </span>
        </button>
        <button
          type="button"
          class="st-tab"
          :class="{ active: statusTab === 'COMPLETED' }"
          @click="statusTab = 'COMPLETED'"
        >
          已完成 <span class="st-cnt">{{ statusCounts.COMPLETED }}</span>
        </button>
        <button
          type="button"
          class="st-tab"
          :class="{ active: statusTab === 'ABNORMAL' }"
          @click="statusTab = 'ABNORMAL'"
        >
          异常 / 已撤销
          <span class="st-cnt" :class="{ 'is-danger': statusCounts.ABNORMAL > 0 }">
            {{ statusCounts.ABNORMAL }}
          </span>
        </button>
      </div>

      <div class="right-filters">
        <el-radio-group v-model="envFilter" size="small">
          <el-radio-button value="ALL">全部环境</el-radio-button>
          <el-radio-button v-for="e in environments" :key="e.id" :value="e.envCode">{{ e.envCode }}</el-radio-button>
        </el-radio-group>
        <el-input
          v-model="searchKeyword"
          placeholder="搜索批次号 / 表名 / 说明"
          :prefix-icon="Search"
          clearable
          style="width: 210px"
        />
      </div>
    </div>

    <el-table v-loading="loading" :data="filteredBatches" row-key="id">
      <el-table-column type="expand">
        <template #default="{ row: batch }">
          <div class="batch-expand-wrap">
            <div class="expand-title">
              本批包含的 {{ batch.plans.length }} 张模型表物化明细
            </div>
            <el-table :data="batch.plans" size="small" border>
              <el-table-column label="单号" width="72">
                <template #default="{ row }">#{{ row.id }}</template>
              </el-table-column>
              <el-table-column label="模型表与目标物理库表" min-width="240">
                <template #default="{ row }">
                  <div class="target-cell">
                    <el-button
                      link
                      type="primary"
                      style="padding: 0; height: auto"
                      @click="router.push(`/modeling/tables/${row.modelTableId}`)"
                    >
                      <code>{{ row.tableName }}</code>
                    </el-button>
                    <el-tag size="small" type="info" effect="light">v{{ row.modelVersionNo }}</el-tag>
                    <el-tag v-if="row.planType === 'ROLLBACK'" size="small" type="warning" effect="plain">回滚单</el-tag>
                    <el-tag v-if="row.parentPlanId" size="small" type="info" effect="plain">续单 #{{ row.parentPlanId }}</el-tag>
                  </div>
                  <div class="target-sub">{{ row.canonicalTargetKey }}</div>
                </template>
              </el-table-column>
              <el-table-column label="风险评估" width="176">
                <template #default="{ row }">
                  <div style="display: flex; gap: 4px; flex-wrap: wrap">
                    <el-tag size="small" :type="dataRiskTag(row.maxDataRisk).type" effect="light">
                      {{ dataRiskTag(row.maxDataRisk).text }}
                    </el-tag>
                    <el-tag size="small" :type="runtimeTag(row.maxRuntimeImpact).type" effect="light">
                      {{ runtimeTag(row.maxRuntimeImpact).text }}
                    </el-tag>
                  </div>
                </template>
              </el-table-column>
              <el-table-column label="单表状态" width="110">
                <template #default="{ row }">
                  <el-tag size="small" :type="planStatusMeta(row.status).type" effect="light">
                    {{ planStatusMeta(row.status).label }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="单表操作" width="180" fixed="right">
                <template #default="{ row }">
                  <template v-if="perms.canManageModels.value">
                    <el-button link type="primary" size="small" @click="openBatchSql(batch, row)">查看 DDL</el-button>
                    <el-button
                      v-if="canVerifyInEnv(batch) && (row.status === 'EXPORTED' || row.status === 'VERIFY_FAILED')"
                      link
                      type="success"
                      size="small"
                      @click="handleVerifySinglePlan(row)"
                    >
                      核验
                    </el-button>
                    <el-button
                      v-if="canVerifyInEnv(batch) && (row.status === 'PARTIAL_FAILED' || row.status === 'EXECUTION_UNKNOWN')"
                      link
                      type="warning"
                      size="small"
                      @click="handleCreateContinuationPlan(row)"
                    >
                      生成续单
                    </el-button>
                    <el-button
                      v-if="['DRAFT', 'PENDING_APPROVAL', 'READY', 'VERIFY_FAILED'].includes(row.status)"
                      link
                      type="danger"
                      size="small"
                      @click="handleCancelSinglePlan(row)"
                    >
                      撤销
                    </el-button>
                  </template>
                  <span v-else style="font-size: 12px; color: var(--el-text-color-secondary)">只读</span>
                </template>
              </el-table-column>
            </el-table>
          </div>
        </template>
      </el-table-column>

      <el-table-column label="物化批次与内容" min-width="250">
        <template #default="{ row }">
          <div class="batch-no-row">
            <code>{{ row.batchNo }}</code>
            <span class="tables-chip">{{ tableSummaryLabel(row) }}</span>
          </div>
          <div v-if="row.remark" class="batch-remark">{{ row.remark }}</div>
        </template>
      </el-table-column>

      <el-table-column label="目标环境" width="136">
        <template #default="{ row }">
          <div class="env-cell">
            <el-tag :type="row.controlMode === 'DIRECT' ? 'primary' : 'danger'" effect="light">
              {{ row.envCode }}
            </el-tag>
            <span class="mode-sub">{{ row.controlMode === 'DIRECT' ? '直连' : '受控' }}</span>
          </div>
        </template>
      </el-table-column>

      <el-table-column label="方式" width="116">
        <template #default="{ row }">
          <el-tag size="small" :type="row.execMode === 'DIRECT_EXEC' ? 'success' : 'warning'" effect="plain">
            {{ row.execMode === 'DIRECT_EXEC' ? '直连同步' : '导出交外部' }}
          </el-tag>
        </template>
      </el-table-column>

      <el-table-column label="状态与进度" min-width="210">
        <template #default="{ row }">
          <div class="status-cell">
            <el-tag :type="batchStatusMeta(row).type" effect="light">{{ batchStatusMeta(row).label }}</el-tag>
            <span class="next-step">{{ batchStatusMeta(row).sub }}</span>
          </div>
        </template>
      </el-table-column>

      <el-table-column label="发起人与时间" width="168">
        <template #default="{ row }">
          <div class="actor-name">{{ row.createdBy || '-' }}</div>
          <div class="actor-time">{{ formatTime(row.createdAt) }}</div>
        </template>
      </el-table-column>

      <el-table-column label="操作" width="236" fixed="right">
        <template #default="{ row }">
          <template v-if="perms.canManageModels.value">
            <el-button link type="primary" @click="openBatchSql(row)">查看 SQL</el-button>
            <el-button link type="primary" @click="downloadBatchSql(row)">下载</el-button>
            <el-button
              v-if="canVerifyBatch(row)"
              link
              type="success"
              :loading="actionLoadingId === row.id"
              @click="handleVerifyBatch(row)"
            >
              整批核验
            </el-button>
            <el-button
              v-if="canCancelBatch(row)"
              link
              type="danger"
              :loading="actionLoadingId === row.id"
              @click="handleCancelBatch(row)"
            >
              撤销
            </el-button>
          </template>
          <span v-else style="font-size: 12px; color: var(--el-text-color-secondary)">只读</span>
        </template>
      </el-table-column>

      <template #empty>
        <el-empty description="当前筛选条件下暂无物化记录，可在「模型设计」页发起物化">
          <el-button type="primary" plain @click="router.push('/modeling')">前往模型设计</el-button>
        </el-empty>
      </template>
    </el-table>

    <!-- Batch / Single Plan DDL & Diff Modal -->
    <el-dialog v-model="sqlDialog.visible" :title="sqlDialog.title" width="760px" destroy-on-close>
      <el-alert
        v-if="sqlDialog.locked"
        type="warning"
        show-icon
        :closable="false"
        style="margin-bottom: 14px"
        title="审批门禁生效：包含待审批或已驳回的发布单，已锁定可执行 DDL"
        description="为防止未经审批的 SQL 绕过发布闭环，审批通过前仅展示变更摘要，禁止查看、复制或下载可执行 DDL。请先在「审批中心」完成审批。"
      />
      <div class="sql-meta-bar">
        <span class="sql-sub">{{ sqlDialog.subtitle }}</span>
        <div v-if="!sqlDialog.locked" style="display: flex; gap: 8px">
          <el-button size="small" :icon="CopyDocument" :loading="sqlDialog.exporting" @click="copyModalSql">
            复制 SQL
          </el-button>
          <el-button size="small" type="primary" plain :icon="Download" :loading="sqlDialog.exporting" @click="downloadModalSql">
            下载 .sql
          </el-button>
        </div>
      </div>

      <div v-for="p in sqlDialog.plans" :key="p.id" class="plan-sql-card">
        <div class="plan-sql-head">
          <div>
            <code>{{ p.tableName }}</code>
            <el-tag size="small" type="info" effect="light" style="margin-left: 6px">v{{ p.modelVersionNo }}</el-tag>
            <span class="target-inline">{{ p.canonicalTargetKey }}</span>
          </div>
          <el-tag size="small" :type="planStatusMeta(p.status).type" effect="light">
            {{ planStatusMeta(p.status).label }}
          </el-tag>
        </div>
        <ul v-if="p.statements.length" class="diff-list">
          <li v-for="(item, idx) in summarizePlan(p)" :key="idx" class="diff-item">
            <span class="diff-badge" :class="`is-${item.kind}`">{{ item.badge }}</span>
            <span>{{ item.text }}</span>
          </li>
        </ul>
        <template v-if="!isApprovalLockedPlan(p) && !sqlDialog.locked">
          <pre v-for="s in p.statements" :key="s.seqNo" class="ddl-block">{{ s.ddlSql }}</pre>
        </template>
      </div>
    </el-dialog>

    <!-- Batch Verification Result Modal -->
    <el-dialog v-model="verifyResultDialog.visible" :title="verifyResultDialog.title" width="660px" destroy-on-close>
      <template v-if="verifyResultDialog.result">
        <div class="res-tags">
          <el-tag type="info" effect="light">共核验 {{ verifyResultDialog.result.totalRequested }}</el-tag>
          <el-tag type="success" effect="light">通过 {{ verifyResultDialog.result.succeededCount }}</el-tag>
          <el-tag type="warning" effect="light">跳过 {{ verifyResultDialog.result.skippedCount }}</el-tag>
          <el-tag :type="verifyResultDialog.result.failedCount ? 'danger' : 'info'" effect="light">
            未通过 {{ verifyResultDialog.result.failedCount }}
          </el-tag>
        </div>
        <el-table :data="verifyResultDialog.result.items" size="small" border max-height="320">
          <el-table-column label="单号" width="70">
            <template #default="{ row }">#{{ row.planId }}</template>
          </el-table-column>
          <el-table-column label="模型表" width="170">
            <template #default="{ row }"><code>{{ row.tableName }}</code></template>
          </el-table-column>
          <el-table-column label="结果" width="90">
            <template #default="{ row }">
              <el-tag :type="outcomeTag(row.outcome).type" size="small" effect="light">
                {{ outcomeTag(row.outcome).label }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="message" label="核验说明" min-width="200" />
        </el-table>
      </template>
      <template #footer>
        <el-button type="primary" :icon="Check" @click="verifyResultDialog.visible = false">知道了</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<style scoped>
.status-tabs-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}

.status-pills {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.st-tab {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 12px;
  border-radius: 6px;
  border: 1px solid #e6eaf2;
  background: #ffffff;
  color: var(--el-text-color-regular);
  font-size: 13px;
  cursor: pointer;
  transition: all 0.15s;
}

.st-tab:hover {
  border-color: #b3d4ff;
  color: #1677ff;
}

.st-tab.active {
  background: #eff6ff;
  border-color: #1677ff;
  color: #1677ff;
  font-weight: 600;
}

.st-cnt {
  padding: 0 6px;
  border-radius: 10px;
  background: #f0f2f5;
  color: var(--el-text-color-secondary);
  font-size: 11px;
  font-weight: 500;
}

.st-tab.active .st-cnt {
  background: #dbeafe;
  color: #1677ff;
}

.st-cnt.is-warn {
  background: #fff7e6;
  color: #d46b08;
}

.st-cnt.is-danger {
  background: #fff2f0;
  color: #cf1322;
}

.right-filters {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.batch-expand-wrap {
  padding: 12px 18px;
  background: #f8fafc;
}

.expand-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--el-text-color-secondary);
  margin-bottom: 8px;
}

.batch-no-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.tables-chip {
  font-size: 12px;
  color: var(--el-text-color-regular);
}

.batch-remark {
  margin-top: 3px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.env-cell {
  display: flex;
  align-items: center;
  gap: 6px;
}

.mode-sub {
  font-size: 11px;
  color: var(--el-text-color-secondary);
}

.target-cell {
  display: flex;
  align-items: center;
  gap: 6px;
}

.target-sub {
  font-size: 11px;
  color: var(--el-text-color-secondary);
  margin-top: 2px;
}

.status-cell {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.next-step {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.actor-name {
  font-size: 13px;
  color: var(--el-text-color-primary);
}

.actor-time {
  font-size: 11px;
  color: var(--el-text-color-secondary);
}

.sql-meta-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 14px;
  flex-wrap: wrap;
}

.sql-sub {
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.plan-sql-card {
  margin-bottom: 14px;
  padding: 12px 14px;
  border: 1px solid #e6eaf2;
  border-radius: 6px;
  background: #f8fafc;
}

.plan-sql-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 8px;
  flex-wrap: wrap;
}

.target-inline {
  margin-left: 8px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.diff-list {
  list-style: none;
  margin: 0 0 10px;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.diff-item {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
}

.diff-badge {
  padding: 1px 6px;
  border-radius: 4px;
  font-size: 11px;
  font-weight: 600;
  flex: none;
}

.diff-badge.is-create,
.diff-badge.is-add {
  background: #f6ffed;
  color: #389e0d;
  border: 1px solid #b7eb8f;
}

.diff-badge.is-modify {
  background: #fffbe6;
  color: #d48806;
  border: 1px solid #ffe58f;
}

.diff-badge.is-drop {
  background: #fff2f0;
  color: #cf1322;
  border: 1px solid #ffccc7;
}

.ddl-block {
  margin: 0 0 8px;
  padding: 10px 12px;
  border-radius: 6px;
  background: #0f172a;
  color: #e2e8f0;
  font-size: 12px;
  font-family: 'JetBrains Mono', Menlo, Consolas, monospace;
  overflow: auto;
  white-space: pre-wrap;
}

.res-tags {
  display: flex;
  gap: 8px;
  margin-bottom: 12px;
}
</style>
