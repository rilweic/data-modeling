<script setup lang="ts">
import { Plus } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { onMounted, reactive, ref, watch } from 'vue'
import PageHeader from '../../components/PageHeader.vue'
import {
  governanceApi,
  type UserSummaryView,
  type WorkspaceMemberView,
  type WorkspaceView,
} from '../../api/governance'
import { useAuthStore } from '../../stores/auth'
import { roleLabelOf, usePermissions } from '../../utils/rbac'

const perms = usePermissions()
const auth = useAuthStore()
const activeTab = ref<'users' | 'workspaces'>('users')
const loading = ref(false)
const drawerVisible = ref(false)
const rows = ref<UserSummaryView[]>([])
const workspaces = ref<WorkspaceView[]>([])
const selectedWorkspaceId = ref<number | null>(null)
const members = ref<WorkspaceMemberView[]>([])
const membersLoading = ref(false)

const wsDialogVisible = ref(false)
const wsForm = reactive({ saving: false, code: '', name: '' })
const memberDialogVisible = ref(false)
const memberForm = reactive({ saving: false, username: '', roleCode: 'DW_DEVELOPER' })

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
    const [uList, wsList] = await Promise.all([
      governanceApi.listUsers(),
      governanceApi.listWorkspaces(),
    ])
    rows.value = uList
    workspaces.value = wsList
    if (!selectedWorkspaceId.value && wsList.length > 0) {
      selectedWorkspaceId.value = auth.activeWorkspaceId || wsList[0].id
    }
    if (selectedWorkspaceId.value) {
      await loadMembers(selectedWorkspaceId.value)
    }
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    loading.value = false
  }
}

async function loadMembers(wsId: number) {
  membersLoading.value = true
  try {
    members.value = await governanceApi.listWorkspaceMembers(wsId)
  } catch (e: any) {
    members.value = []
    ElMessage.error(e.message)
  } finally {
    membersLoading.value = false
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
    await load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    form.saving = false
  }
}

async function createWorkspace() {
  if (!wsForm.code.trim() || !wsForm.name.trim()) {
    ElMessage.warning('请填写工作空间编码与名称')
    return
  }
  wsForm.saving = true
  try {
    const created = await governanceApi.createWorkspace({ code: wsForm.code, name: wsForm.name })
    ElMessage.success(`工作空间「${created.name}」已创建并初始化默认分层与环境`)
    wsDialogVisible.value = false
    Object.assign(wsForm, { code: '', name: '' })
    await auth.refreshWorkspaces()
    selectedWorkspaceId.value = created.id
    await load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    wsForm.saving = false
  }
}

async function assignMember() {
  if (!selectedWorkspaceId.value || !memberForm.username) {
    ElMessage.warning('请选择用户与工作空间角色')
    return
  }
  memberForm.saving = true
  try {
    await governanceApi.assignWorkspaceMember(selectedWorkspaceId.value, {
      username: memberForm.username,
      roleCode: memberForm.roleCode,
    })
    ElMessage.success('工作空间成员授权已更新')
    memberDialogVisible.value = false
    await loadMembers(selectedWorkspaceId.value)
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    memberForm.saving = false
  }
}

async function removeMember(m: WorkspaceMemberView) {
  if (!selectedWorkspaceId.value) return
  try {
    await ElMessageBox.confirm(`确认移除成员「${m.username}」在当前工作空间的访问权限？`, '移除成员', {
      type: 'warning',
    })
  } catch {
    return
  }
  try {
    await governanceApi.removeWorkspaceMember(selectedWorkspaceId.value, m.username)
    ElMessage.success('已移除该成员')
    await loadMembers(selectedWorkspaceId.value)
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

watch(selectedWorkspaceId, (id) => {
  if (id) loadMembers(id)
})

onMounted(load)
</script>

<template>
  <el-card shadow="never">
    <PageHeader title="用户与工作空间管理" description="两级权限治理：租户级账号管理与工作空间级成员授权（TENANT_ADMIN 拥有全工作空间权限）">
      <el-button v-if="perms.canManageUsers.value" type="primary" :icon="Plus" @click="drawerVisible = true">
        新建用户
      </el-button>
      <el-button v-if="perms.canManageUsers.value" type="success" plain :icon="Plus" @click="wsDialogVisible = true">
        新建工作空间
      </el-button>
    </PageHeader>

    <el-tabs v-model="activeTab">
      <el-tab-pane :label="`租户账号 (${rows.length})`" name="users">
        <el-table v-loading="loading" :data="rows">
          <el-table-column prop="username" label="用户名" width="160">
            <template #default="{ row }"><code>{{ row.username }}</code></template>
          </el-table-column>
          <el-table-column prop="displayName" label="显示名" min-width="160" />
          <el-table-column label="默认 / 租户角色" width="200">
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
      </el-tab-pane>

      <el-tab-pane :label="`工作空间与成员授权 (${workspaces.length})`" name="workspaces">
        <div style="display: flex; align-items: center; justify-content: space-between; margin-bottom: 12px; gap: 12px">
          <div style="display: flex; align-items: center; gap: 10px">
            <span style="font-size: 13px; color: var(--el-text-color-secondary)">选择工作空间：</span>
            <el-select v-model="selectedWorkspaceId" style="width: 260px">
              <el-option
                v-for="ws in workspaces"
                :key="ws.id"
                :label="`${ws.name} (${ws.code})`"
                :value="ws.id"
              />
            </el-select>
          </div>
          <el-button
            v-if="selectedWorkspaceId && perms.canManageWorkspaceConfig.value"
            type="primary"
            plain
            :icon="Plus"
            @click="memberDialogVisible = true"
          >
            授予成员角色
          </el-button>
        </div>

        <el-table v-loading="membersLoading" :data="members" border>
          <el-table-column prop="username" label="用户名" width="160">
            <template #default="{ row }"><code>{{ row.username }}</code></template>
          </el-table-column>
          <el-table-column prop="displayName" label="显示名" min-width="150" />
          <el-table-column label="工作空间角色" width="200">
            <template #default="{ row }">
              <el-tag :type="roleTagType(row.workspaceRoleCode)" effect="light">
                {{ roleLabelOf(row.workspaceRoleCode) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="更新时间" width="170">
            <template #default="{ row }">{{ formatTime(row.updatedAt) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="120">
            <template #default="{ row }">
              <el-button
                v-if="perms.canManageWorkspaceConfig.value"
                link
                type="danger"
                size="small"
                @click="removeMember(row)"
              >
                移除
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
    </el-tabs>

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

    <el-dialog v-model="wsDialogVisible" title="新建工作空间" width="460px" :close-on-click-modal="false" destroy-on-close>
      <el-form label-width="100px">
        <el-form-item label="空间编码" required>
          <el-input v-model="wsForm.code" placeholder="如 dw_finance" />
        </el-form-item>
        <el-form-item label="空间名称" required>
          <el-input v-model="wsForm.name" placeholder="如 财务主题数仓工作空间" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="wsDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="wsForm.saving" @click="createWorkspace">创建并初始化</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="memberDialogVisible" title="授予工作空间成员角色" width="460px" :close-on-click-modal="false" destroy-on-close>
      <el-form label-width="96px">
        <el-form-item label="选择用户" required>
          <el-select v-model="memberForm.username" filterable style="width: 100%">
            <el-option
              v-for="u in rows"
              :key="u.username"
              :label="`${u.displayName} (${u.username})`"
              :value="u.username"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="工作空间角色" required>
          <el-select v-model="memberForm.roleCode" style="width: 100%">
            <el-option value="WORKSPACE_ADMIN" label="架构师 / 工作空间管理员" />
            <el-option value="DW_DEVELOPER" label="数仓开发" />
            <el-option value="VIEWER" label="只读访客" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="memberDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="memberForm.saving" @click="assignMember">保存授权</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>
