<script setup lang="ts">
import { Plus } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { onMounted, reactive, ref } from 'vue'
import PageHeader from '../../components/PageHeader.vue'
import { governanceApi, type UserSummaryView } from '../../api/governance'
import { roleLabelOf, usePermissions } from '../../utils/rbac'

const perms = usePermissions()
const loading = ref(false)
const drawerVisible = ref(false)
const rows = ref<UserSummaryView[]>([])
const form = reactive({
  saving: false,
  username: '',
  displayName: '',
  password: '',
  roleCode: 'DW_DEVELOPER',
})

function formatTime(ts?: string | null) {
  return ts ? ts.replace('T', ' ').slice(0, 16) : '-'
}

function roleTagType(roleCode: string): 'danger' | 'warning' | 'primary' | 'success' | 'info' {
  if (roleCode === 'TENANT_ADMIN') return 'danger'
  if (roleCode === 'WORKSPACE_ADMIN') return 'warning'
  if (roleCode === 'STANDARD_ADMIN') return 'primary'
  if (roleCode === 'DW_DEVELOPER') return 'success'
  return 'info'
}

async function load() {
  loading.value = true
  try {
    rows.value = await governanceApi.listUsers()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    loading.value = false
  }
}

async function create() {
  if (!form.username.trim() || !form.displayName.trim() || !form.password) {
    ElMessage.warning('请完整填写用户信息')
    return
  }
  form.saving = true
  try {
    await governanceApi.createUser({
      username: form.username,
      displayName: form.displayName,
      password: form.password,
      roleCode: form.roleCode,
    })
    ElMessage.success('用户已创建')
    drawerVisible.value = false
    Object.assign(form, { username: '', displayName: '', password: '', roleCode: 'DW_DEVELOPER' })
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    form.saving = false
  }
}

onMounted(load)
</script>

<template>
  <el-card shadow="never">
    <PageHeader title="用户管理" description="管理租户内成员账号与角色权限（仅租户管理员可创建成员）">
      <el-button v-if="perms.canManageUsers.value" type="primary" :icon="Plus" @click="drawerVisible = true">
        新建用户
      </el-button>
    </PageHeader>

    <el-table v-loading="loading" :data="rows">
      <el-table-column prop="username" label="用户名" width="160">
        <template #default="{ row }"><code>{{ row.username }}</code></template>
      </el-table-column>
      <el-table-column prop="displayName" label="显示名" min-width="160" />
      <el-table-column label="角色" width="180">
        <template #default="{ row }">
          <el-tag :type="roleTagType(row.roleCode)" effect="light">{{ roleLabelOf(row.roleCode) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag :type="row.status === 'ACTIVE' ? 'success' : 'info'" effect="light">
            {{ row.status === 'ACTIVE' ? '启用' : '停用' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="创建时间" width="170">
        <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="drawerVisible" title="新建用户" width="460px" :close-on-click-modal="false" destroy-on-close>
      <el-form label-width="88px">
        <el-form-item label="用户名" required><el-input v-model="form.username" /></el-form-item>
        <el-form-item label="显示名" required><el-input v-model="form.displayName" /></el-form-item>
        <el-form-item label="初始密码" required><el-input v-model="form.password" type="password" show-password /></el-form-item>
        <el-form-item label="角色" required>
          <el-select v-model="form.roleCode" style="width: 100%">
            <el-option value="TENANT_ADMIN" label="租户管理员" />
            <el-option value="STANDARD_ADMIN" label="标准管理员" />
            <el-option value="WORKSPACE_ADMIN" label="架构师 / 工作空间管理员" />
            <el-option value="DW_DEVELOPER" label="数仓开发" />
            <el-option value="VIEWER" label="只读访客" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="drawerVisible = false">取消</el-button>
        <el-button type="primary" :loading="form.saving" @click="create">保存</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>
