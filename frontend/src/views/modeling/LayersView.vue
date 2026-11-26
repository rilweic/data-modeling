<script setup lang="ts">
import { Plus } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { computed, onMounted, reactive, ref } from 'vue'
import { modelingApi, type LayerView, type ModelTableSummary } from '../../api/modeling'
import PageHeader from '../../components/PageHeader.vue'
import { usePermissions } from '../../utils/rbac'

const perms = usePermissions()

const loading = ref(false)
const layers = ref<LayerView[]>([])
const tables = ref<ModelTableSummary[]>([])

const layerDrawer = reactive({
  visible: false,
  saving: false,
  editingId: null as number | null,
  code: '',
  name: '',
  enforcementLevel: 'STRICT',
  namingTemplate: '',
  requireWordRoot: true,
})

const tableCountByLayer = computed(() => {
  const counts = new Map<number, number>()
  for (const t of tables.value) {
    counts.set(t.layerId, (counts.get(t.layerId) ?? 0) + 1)
  }
  return counts
})

async function load() {
  loading.value = true
  try {
    const [lList, tList] = await Promise.all([modelingApi.listLayers(), modelingApi.listTables()])
    layers.value = lList
    tables.value = tList
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    loading.value = false
  }
}

function openCreateLayer() {
  Object.assign(layerDrawer, {
    visible: true,
    editingId: null,
    code: '',
    name: '',
    enforcementLevel: 'STRICT',
    namingTemplate: '',
    requireWordRoot: true,
  })
}

function openEditLayer(row: LayerView) {
  Object.assign(layerDrawer, {
    visible: true,
    editingId: row.id,
    code: row.code,
    name: row.name,
    enforcementLevel: row.enforcementLevel,
    namingTemplate: row.namingTemplate ?? '',
    requireWordRoot: row.requireWordRoot,
  })
}

async function saveLayer() {
  if (!layerDrawer.name.trim() || (!layerDrawer.editingId && !layerDrawer.code.trim())) {
    ElMessage.warning('请填写分层编码与名称')
    return
  }
  layerDrawer.saving = true
  try {
    if (layerDrawer.editingId) {
      await modelingApi.updateLayer(layerDrawer.editingId, {
        name: layerDrawer.name,
        enforcementLevel: layerDrawer.enforcementLevel,
        namingTemplate: layerDrawer.namingTemplate,
        requireWordRoot: layerDrawer.requireWordRoot,
      })
    } else {
      await modelingApi.createLayer({
        code: layerDrawer.code,
        name: layerDrawer.name,
        enforcementLevel: layerDrawer.enforcementLevel,
        namingTemplate: layerDrawer.namingTemplate,
        requireWordRoot: layerDrawer.requireWordRoot,
      })
    }
    ElMessage.success('数仓分层规则已保存')
    layerDrawer.visible = false
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    layerDrawer.saving = false
  }
}

onMounted(load)
</script>

<template>
  <el-card shadow="never">
    <PageHeader
      title="数仓分层"
      description="配置各数仓分层的表命名模板、词根校验与标准约束级别，建模保存与落标稽核将自动按此校验"
    >
      <el-button v-if="perms.canManageWorkspaceConfig.value" type="primary" :icon="Plus" @click="openCreateLayer">
        新建分层
      </el-button>
    </PageHeader>

    <el-table v-loading="loading" :data="layers">
      <el-table-column prop="code" label="分层编码" width="120">
        <template #default="{ row }"><el-tag effect="light">{{ row.code }}</el-tag></template>
      </el-table-column>
      <el-table-column prop="name" label="分层名称" min-width="150" />
      <el-table-column label="标准约束级别" width="160">
        <template #default="{ row }">
          <el-tag :type="row.enforcementLevel === 'STRICT' ? 'danger' : 'warning'" effect="light">
            {{ row.enforcementLevel === 'STRICT' ? '强约束 (STRICT)' : '弱提示 (WARN)' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="namingTemplate" label="表命名模板" min-width="210">
        <template #default="{ row }"><code>{{ row.namingTemplate || '-' }}</code></template>
      </el-table-column>
      <el-table-column label="词根校验" width="110">
        <template #default="{ row }">
          <el-tag :type="row.requireWordRoot ? 'success' : 'info'" effect="light">
            {{ row.requireWordRoot ? '开启' : '关闭' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="已归属模型表" width="120">
        <template #default="{ row }">{{ tableCountByLayer.get(row.id) ?? 0 }} 张</template>
      </el-table-column>
      <el-table-column v-if="perms.canManageWorkspaceConfig.value" label="操作" width="120" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openEditLayer(row)">编辑规则</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog
      v-model="layerDrawer.visible"
      :title="layerDrawer.editingId ? '编辑数仓分层规则' : '新建数仓分层'"
      width="500px"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <el-form label-width="104px">
        <el-form-item label="分层编码" required>
          <el-input v-model="layerDrawer.code" :disabled="!!layerDrawer.editingId" placeholder="如：DWD / DWS / ADS" />
        </el-form-item>
        <el-form-item label="分层名称" required>
          <el-input v-model="layerDrawer.name" placeholder="如：明细事实层" />
        </el-form-item>
        <el-form-item label="约束级别" required>
          <el-select v-model="layerDrawer.enforcementLevel" style="width: 100%">
            <el-option value="STRICT" label="强约束 (STRICT) — 违规阻断保存" />
            <el-option value="WARN" label="弱提示 (WARN) — 允许放行，稽核扣分" />
          </el-select>
        </el-form-item>
        <el-form-item label="表命名模板">
          <el-input v-model="layerDrawer.namingTemplate" placeholder="如：dwd_{subject}_{biz}_di" />
        </el-form-item>
        <el-form-item label="词根校验">
          <el-switch v-model="layerDrawer.requireWordRoot" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="layerDrawer.visible = false">取消</el-button>
        <el-button type="primary" :loading="layerDrawer.saving" @click="saveLayer">保存</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>
