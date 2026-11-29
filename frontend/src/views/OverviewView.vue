<script setup lang="ts">
import { ArrowRight, DataAnalysis, DocumentChecked, List, Promotion } from '@element-plus/icons-vue'
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { governanceApi, type ApprovalView } from '../api/governance'
import {
  modelingApi,
  publishApi,
  type ComplianceReportView,
  type ModelTableSummary,
  type PublishPlanView,
} from '../api/modeling'
import { standardsApi, type DataElementSummary } from '../api/standards'
import PageHeader from '../components/PageHeader.vue'

const router = useRouter()
const loading = ref(false)

const stats = reactive({
  wordRoots: 0,
  draftWordRoots: 0,
  deprecatedWordRoots: 0,
  dataElements: 0,
  codeSets: 0,
  classifications: 0,
  modelTables: 0,
})

const pendingApprovals = ref<ApprovalView[]>([])
const plans = ref<PublishPlanView[]>([])
const reports = ref<ComplianceReportView[]>([])
const elements = ref<DataElementSummary[]>([])
const tables = ref<ModelTableSummary[]>([])

const latestAuditByTableEnv = computed(() => {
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

const pendingPlansCount = computed(
  () =>
    plans.value.filter((p) =>
      ['READY', 'EXPORTED', 'VERIFY_FAILED', 'FAILED', 'UNKNOWN', 'EXECUTING', 'NEEDS_APPROVAL'].includes(p.status)
    ).length
)

const schemaDriftedCount = computed(
  () =>
    latestAuditByTableEnv.value.filter(
      (r) => r.schemaDriftStatus === 'DRIFTED' || r.schemaDriftStatus === 'TARGET_DROPPED'
    ).length
)

const versionDriftFieldsCount = computed(() =>
  latestAuditByTableEnv.value.reduce((sum, r) => sum + (r.versionDriftCount || 0), 0)
)

const modifiedElementsCount = computed(
  () => elements.value.filter((e) => e.draftModified || e.latestVersion === 0).length
)

const unpublishedTablesCount = computed(() => tables.value.filter((t) => t.latestPublishedVersion === 0).length)

const recentPlans = computed(() => plans.value.slice(0, 5))
const recentAudits = computed(() => latestAuditByTableEnv.value.slice(0, 5))

function planStatusLabel(status: string): { text: string; type: 'success' | 'warning' | 'danger' | 'info' } {
  const map: Record<string, { text: string; type: 'success' | 'warning' | 'danger' | 'info' }> = {
    READY: { text: '待处理', type: 'warning' },
    NEEDS_APPROVAL: { text: '待审批', type: 'warning' },
    EXPORTED: { text: '已导出待核验', type: 'warning' },
    EXECUTING: { text: '执行中', type: 'warning' },
    SUCCEEDED: { text: '执行成功', type: 'success' },
    VERIFIED_SUCCEEDED: { text: '核验通过', type: 'success' },
    VERIFY_FAILED: { text: '核验未通过', type: 'danger' },
    FAILED: { text: '执行失败', type: 'danger' },
    UNKNOWN: { text: '结果待确认', type: 'danger' },
    VERIFIED_STALE: { text: '已过期', type: 'info' },
    CANCELLED: { text: '已撤销', type: 'info' },
  }
  return map[status] ?? { text: status, type: 'info' }
}

function driftLabel(status: string): { text: string; type: 'success' | 'warning' | 'danger' | 'info' } {
  const map: Record<string, { text: string; type: 'success' | 'warning' | 'danger' | 'info' }> = {
    NONE: { text: '与线上一致', type: 'success' },
    DRIFTED: { text: '存在结构漂移', type: 'danger' },
    TARGET_DROPPED: { text: '目标表缺失', type: 'danger' },
    NOT_DEPLOYED: { text: '尚未部署', type: 'info' },
    UNKNOWN: { text: '无法采集', type: 'warning' },
  }
  return map[status] ?? { text: status, type: 'info' }
}

function formatTime(ts?: string | null) {
  if (!ts) return '-'
  return ts.replace('T', ' ').slice(0, 16)
}

async function load() {
  loading.value = true
  try {
    const [roots, elList, codeSets, classes, tList, pList, rList, approvals] = await Promise.all([
      standardsApi.listWordRoots(),
      standardsApi.listDataElements(),
      standardsApi.listCodeSets(),
      standardsApi.listClassifications(),
      modelingApi.listTables(),
      publishApi.listPlans(),
      publishApi.listAuditReports(),
      governanceApi.listApprovals('PENDING'),
    ])
    stats.wordRoots = roots.filter((r) => r.status === 'PUBLISHED').length
    stats.draftWordRoots = roots.filter((r) => r.status === 'DRAFT').length
    stats.deprecatedWordRoots = roots.filter((r) => r.status === 'DEPRECATED').length
    stats.dataElements = elList.length
    stats.codeSets = codeSets.length
    stats.classifications = classes.length
    stats.modelTables = tList.length
    elements.value = elList
    tables.value = tList
    plans.value = pList
    reports.value = rList
    pendingApprovals.value = approvals
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<template>
  <div class="workbench" v-loading="loading">
    <el-card shadow="never">
      <PageHeader
        title="工作台"
        description="优先关注待处理审批、待核验物化单与线上漂移风险，快速进入标准与建模工作流"
      >
        <el-button :icon="List" @click="router.push('/standards/data-elements')">管理数据元</el-button>
        <el-button :icon="Promotion" @click="router.push('/publish')">物化记录</el-button>
        <el-button type="primary" :icon="DataAnalysis" @click="router.push('/modeling')">进入模型设计</el-button>
      </PageHeader>

      <div class="section-label">待办与风险</div>
      <div class="action-grid">
        <div
          class="action-card"
          :class="{ 'is-warn': pendingApprovals.length > 0 }"
          @click="router.push('/governance/approvals')"
        >
          <div class="card-head">
            <span class="card-title">待审批事项</span>
            <el-tag :type="pendingApprovals.length > 0 ? 'warning' : 'success'" size="small" effect="light">
              {{ pendingApprovals.length > 0 ? '需处理' : '已清空' }}
            </el-tag>
          </div>
          <div class="card-num">{{ pendingApprovals.length }}</div>
          <div class="card-sub">
            <span>前往审批中心处理</span>
            <el-icon><ArrowRight /></el-icon>
          </div>
        </div>

        <div
          class="action-card"
          :class="{ 'is-warn': pendingPlansCount > 0 }"
          @click="router.push('/publish')"
        >
          <div class="card-head">
            <span class="card-title">待处理 / 异常物化</span>
            <el-tag :type="pendingPlansCount > 0 ? 'warning' : 'success'" size="small" effect="light">
              {{ pendingPlansCount > 0 ? '待跟进' : '正常' }}
            </el-tag>
          </div>
          <div class="card-num">{{ pendingPlansCount }}</div>
          <div class="card-sub">
            <span>待导出、待核验或失败物化单</span>
            <el-icon><ArrowRight /></el-icon>
          </div>
        </div>

        <div
          class="action-card"
          :class="{ 'is-danger': schemaDriftedCount > 0 }"
          @click="router.push('/audit')"
        >
          <div class="card-head">
            <span class="card-title">线上结构漂移表</span>
            <el-tag :type="schemaDriftedCount > 0 ? 'danger' : 'success'" size="small" effect="light">
              {{ schemaDriftedCount > 0 ? '存在漂移' : '一致' }}
            </el-tag>
          </div>
          <div class="card-num">{{ schemaDriftedCount }}</div>
          <div class="card-sub">
            <span>查看列级差异并双向和解</span>
            <el-icon><ArrowRight /></el-icon>
          </div>
        </div>

        <div
          class="action-card"
          :class="{ 'is-warn': versionDriftFieldsCount > 0 || modifiedElementsCount > 0 }"
          @click="router.push('/audit')"
        >
          <div class="card-head">
            <span class="card-title">数据元版本漂移</span>
            <el-tag :type="versionDriftFieldsCount > 0 ? 'warning' : 'success'" size="small" effect="light">
              {{ versionDriftFieldsCount > 0 ? '建议升级' : '最新' }}
            </el-tag>
          </div>
          <div class="card-num">{{ versionDriftFieldsCount }}</div>
          <div class="card-sub">
            <span>
              {{ modifiedElementsCount > 0 ? `另有 ${modifiedElementsCount} 个数据元草稿未发布` : '所有已绑定字段已对齐' }}
            </span>
            <el-icon><ArrowRight /></el-icon>
          </div>
        </div>
      </div>

      <div class="section-label" style="margin-top: 24px">数据资产概览</div>
      <div class="asset-strip">
        <div class="asset-item" @click="router.push('/modeling')">
          <div class="asset-name">模型表</div>
          <div class="asset-val">
            {{ stats.modelTables }}
            <span v-if="unpublishedTablesCount > 0" class="asset-note">{{ unpublishedTablesCount }} 张未定版</span>
          </div>
        </div>
        <div class="asset-item" @click="router.push('/standards/data-elements')">
          <div class="asset-name">数据元</div>
          <div class="asset-val">
            {{ stats.dataElements }}
            <span v-if="modifiedElementsCount > 0" class="asset-note">{{ modifiedElementsCount }} 项有变更</span>
          </div>
        </div>
        <div class="asset-item" @click="router.push('/standards/word-roots')">
          <div class="asset-name">词根库（已发布）</div>
          <div class="asset-val">
            {{ stats.wordRoots }}
            <span v-if="stats.draftWordRoots > 0" class="asset-note">{{ stats.draftWordRoots }} 个待发布</span>
            <span v-else-if="stats.deprecatedWordRoots > 0" class="asset-note muted-note">{{ stats.deprecatedWordRoots }} 已废弃</span>
          </div>
        </div>
        <div class="asset-item" @click="router.push('/standards/code-sets')">
          <div class="asset-name">码表</div>
          <div class="asset-val">{{ stats.codeSets }}</div>
        </div>
        <div class="asset-item" @click="router.push('/standards/classifications')">
          <div class="asset-name">分类分级</div>
          <div class="asset-val">{{ stats.classifications }}</div>
        </div>
      </div>
    </el-card>

    <div class="activity-grid">
      <el-card shadow="never">
        <template #header>
          <div class="panel-header">
            <span>最近物化活动</span>
            <el-button link type="primary" @click="router.push('/publish')">查看全部</el-button>
          </div>
        </template>
        <el-empty v-if="!recentPlans.length" description="暂无物化记录" :image-size="64" />
        <el-table v-else :data="recentPlans" size="small">
          <el-table-column label="单号" width="64">
            <template #default="{ row }">#{{ row.id }}</template>
          </el-table-column>
          <el-table-column label="模型表" min-width="150">
            <template #default="{ row }">
              <code>{{ row.tableName }}</code>
              <span class="ver-pill">v{{ row.modelVersionNo }}</span>
            </template>
          </el-table-column>
          <el-table-column label="环境" width="70">
            <template #default="{ row }">
              <el-tag :type="row.envCode === 'PROD' ? 'danger' : 'primary'" size="small" effect="light">
                {{ row.envCode }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="110">
            <template #default="{ row }">
              <el-tag :type="planStatusLabel(row.status).type" size="small" effect="light">
                {{ planStatusLabel(row.status).text }}
              </el-tag>
            </template>
          </el-table-column>
        </el-table>
      </el-card>

      <el-card shadow="never">
        <template #header>
          <div class="panel-header">
            <span>最近稽核结果（按表与环境最新）</span>
            <el-button link type="primary" :icon="DocumentChecked" @click="router.push('/audit')">前往稽核</el-button>
          </div>
        </template>
        <el-empty v-if="!recentAudits.length" description="暂无稽核记录" :image-size="64" />
        <el-table v-else :data="recentAudits" size="small">
          <el-table-column label="模型表" min-width="140">
            <template #default="{ row }"><code>{{ row.tableName }}</code></template>
          </el-table-column>
          <el-table-column prop="envCode" label="环境" width="66" />
          <el-table-column label="得分" width="76">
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
          <el-table-column label="漂移状态" width="112">
            <template #default="{ row }">
              <el-tag :type="driftLabel(row.schemaDriftStatus).type" size="small" effect="light">
                {{ driftLabel(row.schemaDriftStatus).text }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="时间" width="128">
            <template #default="{ row }">
              <span class="time-text">{{ formatTime(row.auditedAt) }}</span>
            </template>
          </el-table-column>
        </el-table>
      </el-card>
    </div>
  </div>
</template>

<style scoped>
.workbench {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.section-label {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-regular);
  margin-bottom: 12px;
}

.action-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
}

.action-card {
  padding: 16px 18px;
  border: 1px solid #e6eaf2;
  border-radius: 8px;
  background: #ffffff;
  cursor: pointer;
  transition: border-color 0.2s, box-shadow 0.2s, background 0.2s;
}

.action-card:hover {
  border-color: #91caff;
  box-shadow: 0 2px 8px rgba(22, 119, 255, 0.08);
}

.action-card.is-warn {
  border-left: 3px solid #faad14;
  background: #fffdf5;
}

.action-card.is-danger {
  border-left: 3px solid #ff4d4f;
  background: #fff8f8;
}

.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.card-title {
  font-size: 13px;
  font-weight: 500;
  color: var(--el-text-color-regular);
}

.card-num {
  margin: 10px 0 8px;
  font-size: 28px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  line-height: 1.15;
}

.card-sub {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.asset-strip {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 12px;
}

.asset-item {
  padding: 12px 16px;
  border-radius: 6px;
  border: 1px solid #edf0f5;
  background: #f8fafc;
  cursor: pointer;
  transition: border-color 0.2s, background 0.2s;
}

.asset-item:hover {
  border-color: #91caff;
  background: #f0f7ff;
}

.asset-name {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.asset-val {
  margin-top: 4px;
  font-size: 20px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.asset-note {
  font-size: 11px;
  font-weight: 400;
  color: #d48806;
}

.asset-note.muted-note {
  color: var(--el-text-color-secondary);
}

.activity-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
}

.panel-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.ver-pill {
  margin-left: 6px;
  font-size: 11px;
  color: var(--el-text-color-secondary);
}

.time-text {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

@media (max-width: 1100px) {
  .action-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .asset-strip {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
  .activity-grid {
    grid-template-columns: 1fr;
  }
}
</style>
