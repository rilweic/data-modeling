<script setup lang="ts">
import { Plus } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { onMounted, reactive, ref } from 'vue'
import PageHeader from '../../components/PageHeader.vue'
import { standardsApi, type Classification } from '../../api/standards'
import { usePermissions } from '../../utils/rbac'

const perms = usePermissions()
const loading = ref(false)
const rows = ref<Classification[]>([])
const drawerVisible = ref(false)
const saving = ref(false)
const form = reactive({ code: '', name: '', securityLevel: 2 })

async function load() {
  loading.value = true
  try {
    rows.value = await standardsApi.listClassifications()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    loading.value = false
  }
}

function openCreate() {
  Object.assign(form, { code: '', name: '', securityLevel: 2 })
  drawerVisible.value = true
}

async function submit() {
  if (!form.code.trim() || !form.name.trim()) {
    ElMessage.warning('请填写分类编码与名称')
    return
  }
  saving.value = true
  try {
    await standardsApi.createClassification(form)
    ElMessage.success('分类分级已保存')
    drawerVisible.value = false
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    saving.value = false
  }
}

function levelLabel(lv: number) {
  return ['', 'L1 公开', 'L2 内部', 'L3 敏感', 'L4 高度敏感'][lv] ?? `L${lv}`
}

function levelTagType(lv: number) {
  if (lv >= 3) return 'danger'
  if (lv === 2) return 'warning'
  return 'success'
}

onMounted(load)
</script>

<template>
  <el-card shadow="never">
    <PageHeader title="数据分类分级">
      <el-button v-if="perms.canManageStandards.value" type="primary" :icon="Plus" @click="openCreate">新建分类分级</el-button>
    </PageHeader>

    <el-table v-loading="loading" :data="rows">
      <el-table-column prop="code" label="分类编码" width="180">
        <template #default="{ row }"><code>{{ row.code }}</code></template>
      </el-table-column>
      <el-table-column prop="name" label="分类名称" min-width="220" />
      <el-table-column prop="securityLevel" label="安全等级" width="160">
        <template #default="{ row }">
          <el-tag :type="levelTagType(row.securityLevel)" effect="light">{{ levelLabel(row.securityLevel) }}</el-tag>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="drawerVisible" title="新建数据分类分级" width="460px" :close-on-click-modal="false" destroy-on-close>
      <el-form :model="form" label-width="88px">
        <el-form-item label="分类编码" required>
          <el-input v-model="form.code" placeholder="如：FIN_L3" />
        </el-form-item>
        <el-form-item label="分类名称" required>
          <el-input v-model="form.name" placeholder="如：财务敏感数据" />
        </el-form-item>
        <el-form-item label="安全等级" required>
          <el-select v-model="form.securityLevel" style="width: 100%">
            <el-option :value="1" label="L1 - 公开" />
            <el-option :value="2" label="L2 - 内部" />
            <el-option :value="3" label="L3 - 敏感" />
            <el-option :value="4" label="L4 - 高度敏感" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="drawerVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submit">保存</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>
