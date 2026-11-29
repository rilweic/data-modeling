<script setup lang="ts">
import { Search } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { computed, onMounted, reactive, ref } from 'vue'
import PageHeader from '../../components/PageHeader.vue'
import { governanceApi, type AuditLogView } from '../../api/governance'

const loading = ref(false)
const rows = ref<AuditLogView[]>([])
const keyword = ref('')
const resourceFilter = ref('')

const detailDrawer = reactive({
  visible: false,
  row: null as AuditLogView | null,
})

const actionLabels: Record<string, string> = {
  CREATE_WORD_ROOT: '新建词根',
  UPDATE_WORD_ROOT: '更新词根',
  UPDATE_WORD_ROOT_STATUS: '变更词根状态',
  UPDATE_WORD_ROOT_CATEGORY_ASSIGNMENT: '调整词根分类',
  DELETE_WORD_ROOT: '删除词根',
  CREATE_WORD_ROOT_CATEGORY: '新建词根分类',
  UPDATE_WORD_ROOT_CATEGORY: '更新词根分类',
  DELETE_WORD_ROOT_CATEGORY: '删除词根分类',
  INITIALIZE_WORD_ROOT_CATEGORIES: '初始化词根分类',
  CREATE_CODE_SET_CATEGORY: '新建码表目录',
  UPDATE_CODE_SET_CATEGORY: '更新码表目录',
  DELETE_CODE_SET_CATEGORY: '删除码表目录',
  CREATE_CLASSIFICATION: '新建分类分级',
  PUBLISH_CODE_SET: '发布码表版本',
  DEPRECATE_CODE_SET: '废弃码表',
  PUBLISH_DATA_ELEMENT: '发布数据元版本',
  DEPRECATE_DATA_ELEMENT: '废弃数据元',
  BATCH_UPGRADE_DATA_ELEMENT: '批量升级数据元引用',
  CREATE_SUBJECT_AREA: '新建主题域',
  UPDATE_SUBJECT_AREA: '更新主题域',
  DELETE_SUBJECT_AREA: '删除主题域',
  CREATE_LAYER: '新建数仓分层',
  UPDATE_LAYER: '更新数仓分层',
  PUBLISH_MODEL_VERSION: '定版模型快照',
  REVERSE_INGEST_TABLE: '逆向纳管物理表',
  CREATE_PUBLISH_PLAN: '生成物化单',
  VERIFY_PUBLISH_PLAN: '人工核验物化单',
  AUTO_EXECUTE_PLAN: '受控自动执行物化 DDL',
  CANCEL_PUBLISH_PLAN: '撤销物化单',
  CLEAR_TARGET_QUARANTINE: '解除目标隔离锁',
  RECONCILE_FROM_LIVE: '以线上为准回写草稿',
  CREATE_DATASOURCE: '新建数据源',
  UPSERT_DB_MAPPING: '配置环境库映射',
  DECIDE_APPROVAL: '审批裁决',
  CREATE_USER: '新建用户',
}

const resourceLabels: Record<string, string> = {
  WORD_ROOT: '词根',
  WORD_ROOT_CATEGORY: '词根分类',
  CODE_SET_CATEGORY: '码表目录',
  CLASSIFICATION: '分类分级',
  CODE_SET: '码表',
  DATA_ELEMENT: '数据元',
  SUBJECT_AREA: '主题域',
  LAYER: '数仓分层',
  MODEL_TABLE: '模型表',
  PUBLISH_PLAN: '物化单',
  TARGET_LOCK: '目标隔离锁',
  DATASOURCE: '数据源',
  DB_MAPPING: '环境库映射',
  APPROVAL: '审批单',
  USER: '用户',
}

function actionLabel(action: string) {
  return actionLabels[action] ?? action
}

function resourceLabel(res: string) {
  return resourceLabels[res] ?? res
}

function formatTime(ts?: string | null) {
  return ts ? ts.replace('T', ' ').slice(0, 19) : '-'
}

function prettyJson(raw: string | null): string {
  if (!raw) return '（无）'
  try {
    return JSON.stringify(JSON.parse(raw), null, 2)
  } catch {
    return raw
  }
}

const filteredRows = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return rows.value.filter((r) => {
    if (resourceFilter.value && r.resourceType !== resourceFilter.value) return false
    if (!kw) return true
    return (
      r.actorId.toLowerCase().includes(kw) ||
      r.action.toLowerCase().includes(kw) ||
      actionLabel(r.action).toLowerCase().includes(kw) ||
      r.resourceId.toLowerCase().includes(kw) ||
      (r.reason ?? '').toLowerCase().includes(kw)
    )
  })
})

function openSnapshot(row: AuditLogView) {
  detailDrawer.row = row
  detailDrawer.visible = true
}

async function load() {
  loading.value = true
  try {
    rows.value = await governanceApi.listAuditLogs()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<template>
  <el-card shadow="never">
    <PageHeader title="安全审计日志" description="只追加记录标准发布、建模变更、DDL 执行、审批与成员操作轨迹，支持查看变更前后快照">
      <el-button @click="load">刷新</el-button>
    </PageHeader>

    <div class="toolbar">
      <div class="toolbar-filters">
        <el-select v-model="resourceFilter" clearable placeholder="全部资源类型" style="width: 160px">
          <el-option v-for="(label, key) in resourceLabels" :key="key" :label="label" :value="key" />
        </el-select>
        <el-input
          v-model="keyword"
          placeholder="搜索操作人 / 动作 / 资源标识 / 备注"
          :prefix-icon="Search"
          clearable
          style="width: 280px"
        />
      </div>
      <span class="count-hint">共 {{ filteredRows.length }} 条</span>
    </div>

    <el-table v-loading="loading" :data="filteredRows">
      <el-table-column label="时间" width="176">
        <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column prop="actorId" label="操作人" width="110" />
      <el-table-column label="操作动作" width="170">
        <template #default="{ row }">
          <el-tooltip :content="row.action" placement="top">
            <el-tag effect="light">{{ actionLabel(row.action) }}</el-tag>
          </el-tooltip>
        </template>
      </el-table-column>
      <el-table-column label="资源类型" width="110">
        <template #default="{ row }">{{ resourceLabel(row.resourceType) }}</template>
      </el-table-column>
      <el-table-column prop="resourceId" label="资源标识" width="140">
        <template #default="{ row }"><code>{{ row.resourceId }}</code></template>
      </el-table-column>
      <el-table-column prop="reason" label="备注 / 原因" min-width="180">
        <template #default="{ row }">{{ row.reason || '-' }}</template>
      </el-table-column>
      <el-table-column label="详情" width="100" fixed="right">
        <template #default="{ row }">
          <el-button
            v-if="row.beforeJson || row.afterJson"
            link
            type="primary"
            @click="openSnapshot(row)"
          >
            查看快照
          </el-button>
          <span v-else class="muted">-</span>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog
      v-model="detailDrawer.visible"
      :title="detailDrawer.row ? `审计快照 · ${actionLabel(detailDrawer.row.action)}` : '审计快照'"
      width="680px"
      destroy-on-close
    >
      <template v-if="detailDrawer.row">
        <el-descriptions :column="2" border size="small" style="margin-bottom: 16px">
          <el-descriptions-item label="操作人">{{ detailDrawer.row.actorId }}</el-descriptions-item>
          <el-descriptions-item label="时间">{{ formatTime(detailDrawer.row.createdAt) }}</el-descriptions-item>
          <el-descriptions-item label="资源">{{ resourceLabel(detailDrawer.row.resourceType) }} ({{ detailDrawer.row.resourceId }})</el-descriptions-item>
          <el-descriptions-item label="动作代码"><code>{{ detailDrawer.row.action }}</code></el-descriptions-item>
          <el-descriptions-item v-if="detailDrawer.row.reason" label="备注" :span="2">
            {{ detailDrawer.row.reason }}
          </el-descriptions-item>
        </el-descriptions>

        <div class="snap-title">变更前（Before）</div>
        <pre class="snap-block">{{ prettyJson(detailDrawer.row.beforeJson) }}</pre>

        <div class="snap-title">变更后（After）</div>
        <pre class="snap-block">{{ prettyJson(detailDrawer.row.afterJson) }}</pre>
      </template>
    </el-dialog>
  </el-card>
</template>

<style scoped>
.count-hint {
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.muted {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.snap-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  margin: 12px 0 6px;
}

.snap-block {
  margin: 0;
  padding: 12px;
  border-radius: 6px;
  background: #f8fafc;
  border: 1px solid #e6eaf2;
  font-size: 12px;
  line-height: 1.5;
  overflow: auto;
  max-height: 240px;
}
</style>
