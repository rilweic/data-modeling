<script setup lang="ts">
import { Plus } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { onMounted, reactive, ref } from 'vue'
import PageHeader from '../../components/PageHeader.vue'
import { governanceApi, type ApprovalView } from '../../api/governance'
import { usePermissions } from '../../utils/rbac'

const perms = usePermissions()
const loading = ref(false)
const drawerVisible = ref(false)
const rows = ref<ApprovalView[]>([])
const statusFilter = ref('')

const form = reactive({
  saving: false,
  resourceType: 'PUBLISH_PLAN',
  resourceId: '',
  title: '',
})

const resourceTypeLabels: Record<string, string> = {
  PUBLISH_PLAN: '模型物化单',
  DATA_ELEMENT: '数据元发布',
  CODE_SET: '码表发布',
  MODEL_TABLE: '模型表变更',
}

function resourceTypeLabel(type: string) {
  return resourceTypeLabels[type] ?? type
}

function statusMeta(status: string): { label: string; type: 'success' | 'warning' | 'danger' | 'info' } {
  if (status === 'APPROVED') return { label: '已通过', type: 'success' }
  if (status === 'REJECTED') return { label: '已驳回', type: 'danger' }
  if (status === 'PENDING') return { label: '待审批', type: 'warning' }
  return { label: status, type: 'info' }
}

function formatTime(ts?: string | null) {
  return ts ? ts.replace('T', ' ').slice(0, 16) : '-'
}

async function load() {
  loading.value = true
  try {
    rows.value = await governanceApi.listApprovals(statusFilter.value || undefined)
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    loading.value = false
  }
}

async function create() {
  if (!form.resourceId.trim() || !form.title.trim()) {
    ElMessage.warning('请填写资源标识与审批标题')
    return
  }
  form.saving = true
  try {
    await governanceApi.createApproval({
      resourceType: form.resourceType,
      resourceId: form.resourceId,
      title: form.title,
    })
    ElMessage.success('审批申请已提交')
    drawerVisible.value = false
    form.resourceId = ''
    form.title = ''
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    form.saving = false
  }
}

async function decide(row: ApprovalView, approve: boolean) {
  try {
    const { value } = await ElMessageBox.prompt(approve ? '审批意见（可选）' : '驳回原因', approve ? '通过审批' : '驳回审批', {
      confirmButtonText: approve ? '通过' : '驳回',
      cancelButtonText: '取消',
    })
    await governanceApi.decideApproval(row.id, approve, value || '')
    ElMessage.success(approve ? '已通过' : '已驳回')
    load()
  } catch {
    // cancelled
  }
}

onMounted(load)
</script>

<template>
  <el-card shadow="never">
    <PageHeader title="审批中心" description="集中处理模型发布、数据元与码表变更审批申请">
      <el-button v-if="perms.canRunAudit.value" type="primary" :icon="Plus" @click="drawerVisible = true">
        发起审批
      </el-button>
    </PageHeader>

    <div class="toolbar">
      <el-radio-group v-model="statusFilter" @change="load">
        <el-radio-button value="">全部</el-radio-button>
        <el-radio-button value="PENDING">待审批</el-radio-button>
        <el-radio-button value="APPROVED">已通过</el-radio-button>
        <el-radio-button value="REJECTED">已驳回</el-radio-button>
      </el-radio-group>
    </div>

    <el-table v-loading="loading" :data="rows">
      <el-table-column prop="id" label="单号" width="76">
        <template #default="{ row }">#{{ row.id }}</template>
      </el-table-column>
      <el-table-column label="审批类型" width="130">
        <template #default="{ row }">
          <el-tag effect="light">{{ resourceTypeLabel(row.resourceType) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="title" label="标题与资源" min-width="240">
        <template #default="{ row }">
          <div>{{ row.title }}</div>
          <div style="font-size: 11px; color: var(--el-text-color-secondary)">
            对象：<code>{{ row.resourceId }}</code> · 提交于 {{ formatTime(row.createdAt) }}
          </div>
        </template>
      </el-table-column>
      <el-table-column prop="requesterId" label="申请人" width="110" />
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag :type="statusMeta(row.status).type" effect="light">
            {{ statusMeta(row.status).label }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="approverId" label="审批人" width="110">
        <template #default="{ row }">{{ row.approverId || '-' }}</template>
      </el-table-column>
      <el-table-column prop="decisionComment" label="审批意见" min-width="160">
        <template #default="{ row }">{{ row.decisionComment || '-' }}</template>
      </el-table-column>
      <el-table-column v-if="perms.canDecideApprovals.value" label="操作" width="130" fixed="right">
        <template #default="{ row }">
          <template v-if="row.status === 'PENDING'">
            <el-button link type="success" @click="decide(row, true)">通过</el-button>
            <el-button link type="danger" @click="decide(row, false)">驳回</el-button>
          </template>
          <span v-else style="font-size: 12px; color: var(--el-text-color-secondary)">已处理</span>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="drawerVisible" title="发起审批" width="460px" :close-on-click-modal="false" destroy-on-close>
      <el-form label-width="88px">
        <el-form-item label="审批类型">
          <el-select v-model="form.resourceType" style="width: 100%">
            <el-option value="PUBLISH_PLAN" label="模型物化单" />
            <el-option value="DATA_ELEMENT" label="数据元发布" />
            <el-option value="CODE_SET" label="码表发布" />
          </el-select>
        </el-form-item>
        <el-form-item label="资源标识" required><el-input v-model="form.resourceId" placeholder="如：#4" /></el-form-item>
        <el-form-item label="标题" required><el-input v-model="form.title" placeholder="如：dwd_trd_order_di 物化至 PROD" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="drawerVisible = false">取消</el-button>
        <el-button type="primary" :loading="form.saving" @click="create">提交</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>
