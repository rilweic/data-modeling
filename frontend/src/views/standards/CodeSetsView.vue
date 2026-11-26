<script setup lang="ts">
import { ArrowLeft, Plus, Upload } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { onMounted, reactive, ref } from 'vue'
import ExcelImportDrawer from '../../components/ExcelImportDrawer.vue'
import PageHeader from '../../components/PageHeader.vue'
import {
  standardsApi,
  type CodeSetItemInput,
  type CodeSetSummary,
  type CodeSetVersionSnapshot,
} from '../../api/standards'
import { usePermissions } from '../../utils/rbac'

const perms = usePermissions()
const loading = ref(false)
const rows = ref<CodeSetSummary[]>([])
const mode = ref<'list' | 'form'>('list')
const importDrawerVisible = ref(false)

const saving = ref(false)
const editingId = ref<number | null>(null)
const form = reactive({
  code: '',
  name: '',
  changeSummary: '',
  lockVersion: 1,
  items: [] as CodeSetItemInput[],
})

const drawerVisible = ref(false)
const drawerTitle = ref('')
const versions = ref<CodeSetVersionSnapshot[]>([])

async function load() {
  loading.value = true
  try {
    rows.value = await standardsApi.listCodeSets()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    loading.value = false
  }
}

function openCreate() {
  editingId.value = null
  Object.assign(form, {
    code: '',
    name: '',
    changeSummary: '初始版本',
    lockVersion: 1,
    items: [{ itemCode: '1', itemLabel: '', sortOrder: 1 }],
  })
  mode.value = 'form'
}

async function openEdit(row: CodeSetSummary) {
  try {
    const draft = await standardsApi.getCodeSetDraft(row.id)
    editingId.value = row.id
    Object.assign(form, {
      code: draft.code,
      name: draft.name,
      changeSummary: draft.changeSummary ?? '',
      lockVersion: draft.lockVersion,
      items: draft.items.map((i) => ({ ...i })),
    })
    mode.value = 'form'
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

async function submitDraft() {
  if (!form.code.trim() || !form.name.trim()) {
    ElMessage.warning('请填写码表编码与名称')
    return
  }
  saving.value = true
  try {
    if (editingId.value) {
      await standardsApi.saveCodeSetDraft(editingId.value, {
        name: form.name,
        items: form.items,
        changeSummary: form.changeSummary,
        lockVersion: form.lockVersion,
      })
    } else {
      await standardsApi.createCodeSet({
        code: form.code,
        name: form.name,
        items: form.items,
        changeSummary: form.changeSummary,
      })
    }
    ElMessage.success('码表草稿已保存')
    mode.value = 'list'
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    saving.value = false
  }
}

async function publish(row: CodeSetSummary) {
  try {
    await ElMessageBox.confirm(`确认将码表「${row.name}」发布为不可变版本 v${row.latestVersion + 1}？`, '发布码表版本', {
      type: 'info',
    })
  } catch {
    return
  }
  try {
    const ver = await standardsApi.publishCodeSet(row.id)
    ElMessage.success(`已发布不可变版本 v${ver.versionNo}`)
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

async function openVersions(row: CodeSetSummary) {
  drawerTitle.value = `${row.name}（${row.code}）不可变版本历史`
  versions.value = await standardsApi.listCodeSetVersions(row.id)
  drawerVisible.value = true
}

onMounted(load)
</script>

<template>
  <el-card v-if="mode === 'list'" shadow="never">
    <PageHeader title="码表管理" description="维护统一业务枚举值域与不可变版本，支持按码表编码分组 Excel 批量导入">
      <template v-if="perms.canManageStandards.value">
        <el-button :icon="Upload" @click="importDrawerVisible = true">Excel 导入</el-button>
        <el-button type="primary" :icon="Plus" @click="openCreate">新建码表</el-button>
      </template>
    </PageHeader>

    <el-table v-loading="loading" :data="rows">
      <el-table-column prop="code" label="码表编码" width="180">
        <template #default="{ row }"><code>{{ row.code }}</code></template>
      </el-table-column>
      <el-table-column prop="name" label="码表名称" min-width="200" />
      <el-table-column label="已发布版本" width="120">
        <template #default="{ row }">
          <el-tag v-if="row.latestVersion > 0" type="success" effect="light">v{{ row.latestVersion }}</el-tag>
          <el-tag v-else type="info" effect="light">未发布</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="status" label="状态" width="110">
        <template #default="{ row }">
          <el-tag :type="row.status === 'ACTIVE' ? 'success' : 'info'" effect="light">
            {{ row.status === 'ACTIVE' ? '启用' : row.status }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="210" fixed="right">
        <template #default="{ row }">
          <template v-if="perms.canManageStandards.value">
            <el-button link type="primary" @click="openEdit(row)">编辑草稿</el-button>
            <el-button link type="success" @click="publish(row)">发布</el-button>
          </template>
          <el-button link @click="openVersions(row)">版本历史</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="drawerVisible" :title="drawerTitle" width="600px" destroy-on-close>
      <el-empty v-if="!versions.length" description="尚未发布任何不可变版本" />
      <el-timeline v-else>
        <el-timeline-item
          v-for="v in versions"
          :key="v.id"
          :timestamp="`v${v.versionNo} · ${v.publishedBy} · ${v.publishedAt}`"
          placement="top"
        >
          <div class="version-card">
            <div style="font-weight: 600; margin-bottom: 8px">{{ v.name }}</div>
            <div style="display: flex; flex-wrap: wrap; gap: 6px">
              <el-tag v-for="it in v.items" :key="it.itemCode" effect="light">{{ it.itemCode }}: {{ it.itemLabel }}</el-tag>
            </div>
            <div v-if="v.changeSummary" style="margin-top: 8px; font-size: 12px; color: var(--el-text-color-secondary)">
              变更说明：{{ v.changeSummary }}
            </div>
          </div>
        </el-timeline-item>
      </el-timeline>
    </el-dialog>

    <ExcelImportDrawer
      v-model="importDrawerVisible"
      title="批量导入码表（Excel）"
      description="每行填写一条枚举项，相同「码表编码」自动归组为一个码表。若某码表内存在非法行或重复枚举值编码，该码表整组跳过以保证枚举完整性。"
      conflict-label="同码表编码处理"
      show-auto-publish
      :download-template="standardsApi.downloadCodeSetTemplate"
      :do-import="(file, strategy, autoPub) => standardsApi.importCodeSets(file, strategy, autoPub)"
      @imported="load"
    />
  </el-card>

  <el-card v-else shadow="never">
    <PageHeader :title="editingId ? '编辑码表草稿' : '新建码表'">
      <el-button :icon="ArrowLeft" @click="mode = 'list'">返回列表</el-button>
    </PageHeader>
    <el-form :model="form" label-width="96px" style="max-width: 680px">
      <el-form-item label="码表编码" required>
        <el-input v-model="form.code" :disabled="!!editingId" placeholder="如：ORD_STATUS" />
      </el-form-item>
      <el-form-item label="码表名称" required>
        <el-input v-model="form.name" placeholder="如：订单状态" />
      </el-form-item>
      <el-form-item label="变更说明">
        <el-input v-model="form.changeSummary" />
      </el-form-item>
      <el-form-item label="枚举项">
        <div style="width: 100%">
          <div v-for="(item, idx) in form.items" :key="idx" style="display: flex; gap: 8px; margin-bottom: 8px">
            <el-input v-model="item.itemCode" placeholder="代码值" style="width: 160px" />
            <el-input v-model="item.itemLabel" placeholder="业务含义" />
            <el-button type="danger" plain @click="form.items.splice(idx, 1)">删除</el-button>
          </div>
          <el-button size="small" @click="form.items.push({ itemCode: '', itemLabel: '', sortOrder: form.items.length + 1 })">
            + 添加枚举项
          </el-button>
        </div>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" :loading="saving" @click="submitDraft">保存草稿</el-button>
        <el-button @click="mode = 'list'">取消</el-button>
      </el-form-item>
    </el-form>
  </el-card>
</template>

<style scoped>
.version-card {
  padding: 12px 14px;
  border: 1px solid #f0f0f0;
  border-radius: 6px;
  background: #fafafa;
}
</style>
