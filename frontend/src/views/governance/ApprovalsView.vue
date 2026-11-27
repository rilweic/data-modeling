<script setup lang="ts">
import { Plus, Setting } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { onMounted, reactive, ref } from 'vue'
import PageHeader from '../../components/PageHeader.vue'
import { governanceApi, type ApprovalConfigView, type ApprovalView } from '../../api/governance'
import { useAuthStore } from '../../stores/auth'
import { usePermissions } from '../../utils/rbac'

const auth = useAuthStore()
const perms = usePermissions()
const loading = ref(false)
const drawerVisible = ref(false)
const configDialogVisible = ref(false)
const configSaving = ref(false)
const rows = ref<ApprovalView[]>([])
const statusFilter = ref('')

const policyForm = reactive<ApprovalConfigView>({
  requirePublishApproval: false,
  requireApprovalForControlled: false,
  requireApprovalForProd: false,
  requireStandardApproval: false,
})

const form = reactive({
  saving: false,
  resourceType: 'PUBLISH_PLAN',
  resourceId: '',
  title: '',
})

const resourceTypeLabels: Record<string, string> = {
  PUBLISH_PLAN: '模型物化单',
  PUBLISH_BATCH: '物化批次',
  DATA_ELEMENT: '数据元发布',
  CODE_SET: '码表发布',
  MODEL_TABLE: '模型表变更',
}

function resourceTypeLabel(type: string) {
  return resourceTypeLabels[type] ?? type
}

function statusMeta(status: string): { label: string; type: 'success' | 'warning' | 'danger' | 'info' } {
  if (status === 'APPROVED') return { label: '已通过', type: 'success' }
  if (status === 'CONSUMED') return { label: '已生效', type: 'info' }
  if (status === 'CANCELLED') return { label: '已撤回', type: 'info' }
  if (status === 'REJECTED') return { label: '已驳回', type: 'danger' }
  if (status === 'PENDING') return { label: '待审批', type: 'warning' }
  return { label: status, type: 'info' }
}

function canWithdraw(row: ApprovalView): boolean {
  if (row.status !== 'PENDING') return false
  return row.requesterId === auth.user?.username || perms.canDecideApprovals.value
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
  const normalizedId = form.resourceId.trim().replace(/^#/, '')
  if (!normalizedId || !form.title.trim()) {
    ElMessage.warning('请填写资源标识与审批标题')
    return
  }
  if (!/^\d+$/.test(normalizedId)) {
    ElMessage.warning('资源标识必须为纯数字 ID（如：4）')
    return
  }
  form.saving = true
  try {
    await governanceApi.createApproval({
      resourceType: form.resourceType,
      resourceId: normalizedId,
      title: form.title.trim(),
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

async function withdraw(row: ApprovalView) {
  try {
    const { value } = await ElMessageBox.prompt('撤回原因（可选）', `撤回审批单 #${row.id}`, {
      confirmButtonText: '确认撤回',
      cancelButtonText: '取消',
    })
    await governanceApi.withdrawApproval(row.id, value || '')
    ElMessage.success('审批单已撤回')
    load()
  } catch {
    // cancelled
  }
}

async function openPolicyDialog() {
  try {
    const cfg = await governanceApi.getApprovalConfig()
    policyForm.requirePublishApproval = cfg.requirePublishApproval
    policyForm.requireApprovalForControlled = cfg.requireApprovalForControlled
    policyForm.requireApprovalForProd = cfg.requireApprovalForProd
    policyForm.requireStandardApproval = cfg.requireStandardApproval
    configDialogVisible.value = true
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

async function savePolicy() {
  configSaving.value = true
  try {
    await governanceApi.updateApprovalConfig({ ...policyForm })
    ElMessage.success('审批策略已更新')
    configDialogVisible.value = false
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    configSaving.value = false
  }
}

onMounted(load)
</script>

<template>
  <el-card shadow="never">
    <PageHeader title="审批中心" description="集中处理模型发布、数据元与码表变更审批申请">
      <el-button v-if="perms.canManageWorkspaceConfig.value" :icon="Setting" @click="openPolicyDialog">
        审批策略设置
      </el-button>
      <el-button v-if="perms.canRunAudit.value" type="primary" :icon="Plus" @click="drawerVisible = true">
        发起审批
      </el-button>
    </PageHeader>

    <div class="toolbar">
      <el-radio-group v-model="statusFilter" @change="load">
        <el-radio-button value="">全部</el-radio-button>
        <el-radio-button value="PENDING">待审批</el-radio-button>
        <el-radio-button value="APPROVED">已通过</el-radio-button>
        <el-radio-button value="CONSUMED">已生效</el-radio-button>
        <el-radio-button value="REJECTED">已驳回</el-radio-button>
        <el-radio-button value="CANCELLED">已撤回</el-radio-button>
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
      <el-table-column v-if="perms.canRunAudit.value" label="操作" width="168" fixed="right">
        <template #default="{ row }">
          <template v-if="row.status === 'PENDING'">
            <template v-if="perms.canDecideApprovals.value">
              <el-button link type="success" @click="decide(row, true)">通过</el-button>
              <el-button link type="danger" @click="decide(row, false)">驳回</el-button>
            </template>
            <el-button v-if="canWithdraw(row)" link type="warning" @click="withdraw(row)">撤回</el-button>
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
            <el-option value="PUBLISH_BATCH" label="物化批次" />
            <el-option value="DATA_ELEMENT" label="数据元发布" />
            <el-option value="CODE_SET" label="码表发布" />
          </el-select>
        </el-form-item>
        <el-form-item label="资源标识" required><el-input v-model="form.resourceId" placeholder="请输入纯数字 ID（如：4）" /></el-form-item>
        <el-form-item label="标题" required><el-input v-model="form.title" placeholder="如：dwd_trd_order_di 物化至 PROD" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="drawerVisible = false">取消</el-button>
        <el-button type="primary" :loading="form.saving" @click="create">提交</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="configDialogVisible" title="审批门禁策略设置" width="520px" :close-on-click-modal="false">
      <el-alert
        type="info"
        :closable="false"
        show-icon
        style="margin-bottom: 16px"
        title="开启对应门禁后，未通过审批的物化单或数据标准将被后端强制拦截，无法导出、执行或发布新版本。"
      />
      <el-form label-width="190px">
        <el-form-item label="全部模型物化强制审批">
          <el-switch v-model="policyForm.requirePublishApproval" />
        </el-form-item>
        <el-form-item label="受控环境物化强制审批">
          <el-switch v-model="policyForm.requireApprovalForControlled" />
        </el-form-item>
        <el-form-item label="生产环境 (PROD) 强制审批">
          <el-switch v-model="policyForm.requireApprovalForProd" />
        </el-form-item>
        <el-form-item label="数据元/码表发布强制审批">
          <el-switch v-model="policyForm.requireStandardApproval" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="configDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="configSaving" @click="savePolicy">保存策略</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>
