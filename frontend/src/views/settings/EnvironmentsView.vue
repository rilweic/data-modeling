<script setup lang="ts">
import { Edit, Plus } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { onMounted, reactive, ref } from 'vue'
import PageHeader from '../../components/PageHeader.vue'
import {
  envApi,
  type DatasourceView,
  type DbMappingView,
  type EnvControlMode,
  type EnvironmentView,
} from '../../api/modeling'
import { usePermissions } from '../../utils/rbac'

const perms = usePermissions()

const loading = ref(false)
const datasources = ref<DatasourceView[]>([])
const environments = ref<EnvironmentView[]>([])
const mappings = ref<DbMappingView[]>([])

const envDialog = reactive({
  visible: false,
  saving: false,
  editingId: null as number | null,
  envCode: '',
  envName: '',
  sortOrder: 10,
  controlMode: 'DIRECT' as EnvControlMode,
  description: '',
})

const dsDialog = reactive({
  visible: false,
  testing: false,
  saving: false,
  name: '',
  host: 'localhost',
  port: 13306,
  username: 'root',
  password: '',
})

const mapDialog = reactive({
  visible: false,
  saving: false,
  environmentId: 1,
  logicalDbName: 'dw_core',
  datasourceId: null as number | null,
  physicalSchema: 'dw_demo_dev',
})

const controlModeOptions: Array<{
  value: EnvControlMode
  title: string
  badge: string
  tagType: 'success' | 'danger' | 'warning'
  summary: string
  detail: string
}> = [
  {
    value: 'DIRECT',
    title: '非受控环境（直连同步）',
    badge: '直连执行',
    tagType: 'success',
    summary: '推荐用于 DEV / TEST 等开发测试环境',
    detail: '平台可直接连接目标物理库执行建表/改表 DDL。预览差异确认后一键完成物化同步；遇到删列等高危操作时，弹窗二次确认即可放行。',
  },
  {
    value: 'CONTROLLED_EXPORT_ONLY',
    title: '受控环境（仅导出 SQL 交外部执行）',
    badge: '严格受控',
    tagType: 'danger',
    summary: '推荐用于 PROD / UAT 等生产或核心环境',
    detail: '禁止平台直接修改数据库。物化时由平台比对线上结构、识别风险并打包生成规范 DDL 脚本，导出交由 DBA 或变更工单平台执行；外部执行完成后，回到平台点击「核验」确认结构一致并更新基线。',
  },
  {
    value: 'CONTROLLED_ALLOW_SAFE_DIRECT',
    title: '受控环境（允许低风险变更受控直连）',
    badge: '受控 · 安全可直连',
    tagType: 'warning',
    summary: '适用于半受控准生产环境或敏捷发版团队',
    detail: '新建表、新增可空列等无数据破坏且无锁表风险的安全变更，允许管理员二次确认后直连执行；删列、缩窄精度、改主键等高危变更仍强制导出交外部执行与核验。',
  },
]

function controlModeMeta(mode: string) {
  return (
    controlModeOptions.find((o) => o.value === mode) ?? {
      value: 'DIRECT' as EnvControlMode,
      title: '非受控环境（直连同步）',
      badge: '直连执行',
      tagType: 'success' as const,
      summary: '',
      detail: '',
    }
  )
}

function openCreateEnv() {
  envDialog.editingId = null
  envDialog.envCode = ''
  envDialog.envName = ''
  envDialog.sortOrder = (environments.value[environments.value.length - 1]?.sortOrder ?? 0) + 10
  envDialog.controlMode = 'DIRECT'
  envDialog.description = ''
  envDialog.visible = true
}

function openEditEnv(row: EnvironmentView) {
  envDialog.editingId = row.id
  envDialog.envCode = row.envCode
  envDialog.envName = row.envName || row.envCode
  envDialog.sortOrder = row.sortOrder
  envDialog.controlMode = row.controlMode || 'DIRECT'
  envDialog.description = row.description ?? ''
  envDialog.visible = true
}

async function saveEnv() {
  if (!envDialog.editingId && !envDialog.envCode.trim()) {
    ElMessage.warning('请填写环境编码（如 TEST / UAT）')
    return
  }
  envDialog.saving = true
  try {
    if (envDialog.editingId) {
      await envApi.updateEnvironment(envDialog.editingId, {
        envName: envDialog.envName || envDialog.envCode,
        sortOrder: envDialog.sortOrder,
        controlMode: envDialog.controlMode,
        description: envDialog.description,
      })
      ElMessage.success(`环境「${envDialog.envCode}」配置已更新`)
    } else {
      await envApi.createEnvironment({
        envCode: envDialog.envCode.trim().toUpperCase(),
        envName: envDialog.envName.trim() || envDialog.envCode.trim().toUpperCase(),
        sortOrder: envDialog.sortOrder,
        controlMode: envDialog.controlMode,
        description: envDialog.description,
      })
      ElMessage.success(`逻辑环境「${envDialog.envCode.trim().toUpperCase()}」已创建`)
    }
    envDialog.visible = false
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    envDialog.saving = false
  }
}

async function load() {
  loading.value = true
  try {
    const [ds, envs, maps] = await Promise.all([
      envApi.listDatasources(),
      envApi.listEnvironments(),
      envApi.listDbMappings(),
    ])
    datasources.value = ds
    environments.value = envs
    mappings.value = maps
    if (ds.length && !mapDialog.datasourceId) {
      mapDialog.datasourceId = ds[0].id
    }
    if (envs.length && !envs.some((e) => e.id === mapDialog.environmentId)) {
      mapDialog.environmentId = envs[0].id
    }
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    loading.value = false
  }
}

async function testConn() {
  dsDialog.testing = true
  try {
    const res = await envApi.testConnection({
      host: dsDialog.host,
      port: dsDialog.port,
      username: dsDialog.username,
      password: dsDialog.password,
    })
    if (res.success) {
      ElMessage.success(`连接成功：MySQL ${res.serverVersion}（${res.caseSensitivityMode}，${res.elapsedMillis} ms）`)
    } else {
      ElMessage.error(`连接失败：${res.message}`)
    }
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    dsDialog.testing = false
  }
}

async function saveDs() {
  if (!dsDialog.name.trim()) {
    ElMessage.warning('请填写数据源名称')
    return
  }
  dsDialog.saving = true
  try {
    await envApi.createDatasource({
      name: dsDialog.name,
      host: dsDialog.host,
      port: dsDialog.port,
      username: dsDialog.username,
      password: dsDialog.password,
    })
    ElMessage.success('数据源已保存')
    dsDialog.visible = false
    dsDialog.name = ''
    dsDialog.password = ''
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    dsDialog.saving = false
  }
}

async function saveMapping() {
  if (!mapDialog.datasourceId) {
    ElMessage.warning('请先创建并选择数据源')
    return
  }
  mapDialog.saving = true
  try {
    await envApi.upsertDbMapping({
      environmentId: mapDialog.environmentId,
      logicalDbName: mapDialog.logicalDbName,
      datasourceId: mapDialog.datasourceId,
      physicalSchema: mapDialog.physicalSchema,
    })
    ElMessage.success('环境库映射已保存')
    mapDialog.visible = false
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    mapDialog.saving = false
  }
}

onMounted(load)
</script>

<template>
  <div v-loading="loading">
    <!-- 1. Logical Environments & Controlled Mode Config -->
    <el-card shadow="never">
      <PageHeader
        title="逻辑环境与物化管控"
        description="按研发阶段定义环境（如 DEV / TEST / UAT / PROD）并配置是否启用「受控环境」；模型物化时将自动按环境策略决定直连执行或导出 SQL 核验"
      >
        <el-button v-if="perms.canManageWorkspaceConfig.value" type="primary" :icon="Plus" @click="openCreateEnv">
          新建逻辑环境
        </el-button>
      </PageHeader>

      <el-alert type="info" :closable="false" show-icon style="margin-bottom: 14px">
        <template #title>什么是「受控环境」？</template>
        <div class="info-explain">
          <strong>非受控环境</strong>（如开发库 DEV）允许建模平台直接连接数据库执行建表/改表 DDL，追求高频迭代效率；
          <strong>受控环境</strong>（如生产库 PROD）为保护核心数据安全，禁止或严格限制平台直接改表——物化时由平台比对线上结构、评估风险并打包导出规范 DDL 交由 DBA / 工单系统执行，执行完成后回到平台一键只读「核验」并更新线上基线。
        </div>
      </el-alert>

      <el-table :data="environments">
        <el-table-column prop="envCode" label="环境编码" width="110">
          <template #default="{ row }">
            <el-tag :type="row.controlMode === 'DIRECT' ? 'primary' : 'danger'" effect="light">
              {{ row.envCode }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="envName" label="环境名称" width="140">
          <template #default="{ row }">
            <strong>{{ row.envName || row.envCode }}</strong>
          </template>
        </el-table-column>
        <el-table-column label="物化管控模式" width="210">
          <template #default="{ row }">
            <el-tag :type="controlModeMeta(row.controlMode).tagType" effect="light">
              {{ controlModeMeta(row.controlMode).badge }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="description" label="策略与环境说明" min-width="260">
          <template #default="{ row }">
            <span class="env-desc">{{ row.description || controlModeMeta(row.controlMode).detail }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="sortOrder" label="排序" width="76" align="center" />
        <el-table-column v-if="perms.canManageWorkspaceConfig.value" label="操作" width="90" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" :icon="Edit" @click="openEditEnv(row)">编辑</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 2. Datasources -->
    <el-card shadow="never" style="margin-top: 16px">
      <PageHeader title="数据源与物理实例">
        <el-button v-if="perms.canManageWorkspaceConfig.value" type="primary" :icon="Plus" @click="dsDialog.visible = true">
          新建数据源
        </el-button>
      </PageHeader>
      <el-table :data="datasources">
        <el-table-column prop="name" label="数据源名称" min-width="160" />
        <el-table-column prop="engineType" label="引擎" width="110">
          <template #default="{ row }"><el-tag effect="light">{{ row.engineType }}</el-tag></template>
        </el-table-column>
        <el-table-column prop="instanceKey" label="物理实例标识" min-width="180">
          <template #default="{ row }"><code>{{ row.instanceKey }}</code></template>
        </el-table-column>
        <el-table-column prop="username" label="账号" width="120" />
        <el-table-column prop="caseSensitivityMode" label="大小写模式" width="160" />
      </el-table>
    </el-card>

    <!-- 3. Logical DB -> Physical Schema Mappings -->
    <el-card shadow="never" style="margin-top: 16px">
      <PageHeader title="逻辑库与物理库映射">
        <el-button v-if="perms.canManageWorkspaceConfig.value" type="primary" :icon="Plus" @click="mapDialog.visible = true">
          配置映射
        </el-button>
      </PageHeader>
      <el-table :data="mappings">
        <el-table-column prop="envCode" label="逻辑环境" width="110">
          <template #default="{ row }">
            <el-tag :type="row.envCode === 'PROD' ? 'danger' : 'primary'" effect="light">{{ row.envCode }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="logicalDbName" label="逻辑库名" min-width="150">
          <template #default="{ row }"><code>{{ row.logicalDbName }}</code></template>
        </el-table-column>
        <el-table-column prop="datasourceName" label="目标数据源" min-width="160" />
        <el-table-column prop="physicalSchema" label="物理库（Schema）" min-width="160">
          <template #default="{ row }"><code>{{ row.physicalSchema }}</code></template>
        </el-table-column>
        <el-table-column prop="mappingVersion" label="映射版本" width="100">
          <template #default="{ row }">v{{ row.mappingVersion }}</template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- Create / Edit Environment Dialog -->
    <el-dialog
      v-model="envDialog.visible"
      :title="envDialog.editingId ? `编辑逻辑环境 · ${envDialog.envCode}` : '新建逻辑环境'"
      width="620px"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <el-form label-width="96px">
        <el-form-item label="环境编码" required>
          <el-input
            v-model="envDialog.envCode"
            :disabled="Boolean(envDialog.editingId)"
            placeholder="大写英文，如 DEV / TEST / UAT / PROD"
          />
        </el-form-item>
        <el-form-item label="环境名称" required>
          <el-input v-model="envDialog.envName" placeholder="如：测试环境 / 预发环境 / 生产环境" />
        </el-form-item>
        <el-form-item label="排序权重">
          <el-input-number v-model="envDialog.sortOrder" :min="0" :max="999" />
        </el-form-item>
        <el-form-item label="物化管控" required>
          <div class="mode-cards">
            <button
              v-for="opt in controlModeOptions"
              :key="opt.value"
              type="button"
              class="mode-card"
              :class="{ active: envDialog.controlMode === opt.value }"
              @click="envDialog.controlMode = opt.value"
            >
              <div class="mode-card-head">
                <span class="mode-title">{{ opt.title }}</span>
                <el-tag :type="opt.tagType" size="small" effect="light">{{ opt.badge }}</el-tag>
              </div>
              <div class="mode-summary">{{ opt.summary }}</div>
              <div class="mode-detail">{{ opt.detail }}</div>
            </button>
          </div>
        </el-form-item>
        <el-form-item label="环境说明">
          <el-input
            v-model="envDialog.description"
            type="textarea"
            :rows="2"
            placeholder="可选，补充团队使用约定或 DBA 审批窗口说明"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="envDialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="envDialog.saving" @click="saveEnv">保存环境配置</el-button>
      </template>
    </el-dialog>

    <!-- Create Datasource Dialog -->
    <el-dialog v-model="dsDialog.visible" title="新建 MySQL 8.0 数据源" width="480px" :close-on-click-modal="false" destroy-on-close>
      <el-form label-width="96px">
        <el-form-item label="数据源名称" required><el-input v-model="dsDialog.name" placeholder="如：本地数仓 MySQL" /></el-form-item>
        <el-form-item label="主机地址" required><el-input v-model="dsDialog.host" /></el-form-item>
        <el-form-item label="端口" required><el-input-number v-model="dsDialog.port" :min="1" :max="65535" /></el-form-item>
        <el-form-item label="用户名" required><el-input v-model="dsDialog.username" /></el-form-item>
        <el-form-item label="密码"><el-input v-model="dsDialog.password" type="password" show-password /></el-form-item>
      </el-form>
      <template #footer>
        <el-button :loading="dsDialog.testing" @click="testConn">测试连接</el-button>
        <el-button @click="dsDialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="dsDialog.saving" @click="saveDs">保存</el-button>
      </template>
    </el-dialog>

    <!-- Configure Mapping Dialog -->
    <el-dialog v-model="mapDialog.visible" title="配置逻辑库 → 物理库映射" width="480px" :close-on-click-modal="false" destroy-on-close>
      <el-form label-width="104px">
        <el-form-item label="逻辑环境" required>
          <el-select v-model="mapDialog.environmentId" style="width: 100%">
            <el-option
              v-for="e in environments"
              :key="e.id"
              :label="`${e.envCode} · ${e.envName || e.envCode}`"
              :value="e.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="逻辑库名" required>
          <el-input v-model="mapDialog.logicalDbName" placeholder="如：dw_core" />
        </el-form-item>
        <el-form-item label="目标数据源" required>
          <el-select v-model="mapDialog.datasourceId" style="width: 100%">
            <el-option v-for="d in datasources" :key="d.id" :label="`${d.name} (${d.instanceKey})`" :value="d.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="物理库名" required>
          <el-input v-model="mapDialog.physicalSchema" placeholder="如：dw_demo_dev" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="mapDialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="mapDialog.saving" @click="saveMapping">保存映射</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.info-explain {
  font-size: 12px;
  line-height: 1.65;
  margin-top: 2px;
  color: var(--el-text-color-regular);
}

.env-desc {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.mode-cards {
  display: flex;
  flex-direction: column;
  gap: 8px;
  width: 100%;
}

.mode-card {
  width: 100%;
  text-align: left;
  padding: 10px 12px;
  border-radius: 6px;
  border: 1px solid #dcdfe6;
  background: #ffffff;
  cursor: pointer;
  transition: all 0.15s;
}

.mode-card:hover {
  border-color: #91caff;
}

.mode-card.active {
  border-color: #1677ff;
  background: #eff6ff;
}

.mode-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 4px;
}

.mode-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.mode-summary {
  font-size: 12px;
  font-weight: 500;
  color: #1677ff;
  margin-bottom: 3px;
}

.mode-detail {
  font-size: 12px;
  line-height: 1.55;
  color: var(--el-text-color-secondary);
}
</style>
