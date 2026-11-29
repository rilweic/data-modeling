<script setup lang="ts">
import { ArrowDown, Check, Plus, Promotion, Search, Upload } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { modelingApi, type SubjectAreaView } from '../../api/modeling'
import {
  standardsApi,
  type BatchStandardPublishResult,
  type Classification,
  type CodeSetSummary,
  type DataElementSummary,
  type TranslationResult,
} from '../../api/standards'
import ExcelImportDrawer from '../../components/ExcelImportDrawer.vue'
import PageHeader from '../../components/PageHeader.vue'
import SubjectAreaSidebar, { type DomainSelection } from '../../components/SubjectAreaSidebar.vue'
import SubjectAreaTreeSelect from '../../components/SubjectAreaTreeSelect.vue'
import WordRootTranslateHelper from '../../components/WordRootTranslateHelper.vue'
import { usePermissions } from '../../utils/rbac'

const router = useRouter()
const perms = usePermissions()
const logicalTypes = ['STRING', 'TEXT', 'INT', 'BIGINT', 'DECIMAL', 'DOUBLE', 'BOOLEAN', 'DATE', 'DATETIME', 'TIMESTAMP', 'JSON']

const loading = ref(false)
const rows = ref<DataElementSummary[]>([])
const classifications = ref<Classification[]>([])
const codeSets = ref<CodeSetSummary[]>([])
const subjectAreas = ref<SubjectAreaView[]>([])
const keyword = ref('')
const selectedDomain = ref<DomainSelection>('ALL')

const importDrawerVisible = ref(false)
const formDrawerVisible = ref(false)
const saving = ref(false)
const batchPublishing = ref(false)
const selectedRows = ref<DataElementSummary[]>([])
const batchResultDialog = reactive({
  visible: false,
  result: null as BatchStandardPublishResult | null,
})
const editingId = ref<number | null>(null)
const translateResult = ref<TranslationResult | null>(null)
const form = reactive({
  code: '',
  subjectAreaId: null as number | null,
  cnName: '',
  enName: '',
  logicalType: 'STRING',
  lengthVal: 64 as number | null,
  scaleVal: null as number | null,
  nullableDefault: true,
  defaultValue: '',
  codeSetId: null as number | null,
  classificationId: null as number | null,
  changeSummary: '',
  lockVersion: 1,
})

async function load() {
  loading.value = true
  try {
    const [elList, classList, csList, saList] = await Promise.all([
      standardsApi.listDataElements(keyword.value),
      standardsApi.listClassifications(),
      standardsApi.listCodeSets(),
      modelingApi.listSubjectAreas(),
    ])
    rows.value = elList
    classifications.value = classList
    codeSets.value = csList
    subjectAreas.value = saList
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    loading.value = false
  }
}

function className(id: number | null) {
  if (!id) return '-'
  const found = classifications.value.find((c) => c.id === id)
  return found ? `${found.name} (L${found.securityLevel})` : `#${id}`
}

const subjectAreaPathMap = computed(() => {
  const byId = new Map<number, SubjectAreaView>()
  for (const sa of subjectAreas.value) byId.set(sa.id, sa)
  const paths = new Map<number, string>()
  for (const sa of subjectAreas.value) {
    const parts: string[] = []
    const visited = new Set<number>()
    let cur: SubjectAreaView | undefined = sa
    while (cur && !visited.has(cur.id)) {
      visited.add(cur.id)
      parts.unshift(cur.name)
      cur = cur.parentId ? byId.get(cur.parentId) : undefined
    }
    paths.set(sa.id, parts.join(' / '))
  }
  return paths
})

function subjectAreaLabel(id: number | null) {
  if (!id) return '-'
  return subjectAreaPathMap.value.get(id) ?? `#${id}`
}

function collectSubjectAreaDescendants(rootId: number): Set<number> {
  const childrenByParent = new Map<number, number[]>()
  for (const sa of subjectAreas.value) {
    if (sa.parentId != null) {
      const list = childrenByParent.get(sa.parentId) ?? []
      list.push(sa.id)
      childrenByParent.set(sa.parentId, list)
    }
  }
  const ids = new Set<number>()
  const queue = [rootId]
  while (queue.length) {
    const cur = queue.shift()!
    if (ids.has(cur)) continue
    ids.add(cur)
    const kids = childrenByParent.get(cur)
    if (kids) queue.push(...kids)
  }
  return ids
}

const unassignedCount = computed(() => rows.value.filter((r) => r.subjectAreaId === null).length)

function domainTreeElementCount(domainId: number): number {
  const allowedIds = collectSubjectAreaDescendants(domainId)
  return rows.value.filter((r) => r.subjectAreaId != null && allowedIds.has(r.subjectAreaId)).length
}

const currentDomainObj = computed<SubjectAreaView | null>(() => {
  if (typeof selectedDomain.value !== 'number') return null
  return subjectAreas.value.find((s) => s.id === selectedDomain.value) ?? null
})

const filteredRows = computed(() => {
  if (selectedDomain.value === 'ALL') return rows.value
  if (selectedDomain.value === 'UNASSIGNED') return rows.value.filter((r) => r.subjectAreaId === null)
  const allowedIds = collectSubjectAreaDescendants(selectedDomain.value)
  return rows.value.filter((r) => r.subjectAreaId != null && allowedIds.has(r.subjectAreaId))
})

const listHeaderTitle = computed(() => {
  if (selectedDomain.value === 'ALL') return '全部数据元'
  if (selectedDomain.value === 'UNASSIGNED') return '未归属域数据元'
  return subjectAreaLabel(selectedDomain.value)
})

const listHeaderDesc = computed(() => {
  if (currentDomainObj.value) {
    const owner = currentDomainObj.value.ownerId ? ` · 负责人：${currentDomainObj.value.ownerId}` : ''
    return `主题域编码 ${currentDomainObj.value.code}${owner} · 当前展示 ${filteredRows.value.length} 个数据元`
  }
  if (selectedDomain.value === 'UNASSIGNED') {
    return '尚未归属到业务主题域的通用/存量数据元，编辑草稿即可指定所属主题域'
  }
  return `共 ${rows.value.length} 个数据元，点击任意数据元可进入全页详情查看发布对比、版本历史与下游模型影响`
})

function openDetail(row: DataElementSummary, tab?: 'overview' | 'versions' | 'impact') {
  router.push({
    path: `/standards/data-elements/${row.id}`,
    ...(tab ? { query: { tab } } : {}),
  })
}

function openCreate() {
  editingId.value = null
  translateResult.value = null
  Object.assign(form, {
    code: '',
    subjectAreaId: typeof selectedDomain.value === 'number' ? selectedDomain.value : null,
    cnName: '',
    enName: '',
    logicalType: 'STRING',
    lengthVal: 64,
    scaleVal: null,
    nullableDefault: true,
    defaultValue: '',
    codeSetId: null,
    classificationId: null,
    changeSummary: '初始版本',
    lockVersion: 1,
  })
  formDrawerVisible.value = true
}

async function openEdit(row: DataElementSummary) {
  try {
    const draft = await standardsApi.getDataElementDraft(row.id)
    editingId.value = row.id
    translateResult.value = null
    Object.assign(form, {
      code: draft.code,
      subjectAreaId: draft.subjectAreaId,
      cnName: draft.cnName,
      enName: draft.enName,
      logicalType: draft.logicalType,
      lengthVal: draft.lengthVal,
      scaleVal: draft.scaleVal,
      nullableDefault: draft.nullableDefault,
      defaultValue: draft.defaultValue ?? '',
      codeSetId: draft.codeSetId,
      classificationId: draft.classificationId,
      changeSummary: draft.changeSummary ?? '',
      lockVersion: draft.lockVersion,
    })
    formDrawerVisible.value = true
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

async function autoTranslate() {
  if (!form.cnName.trim()) {
    ElMessage.warning('请先填写中文名')
    return
  }
  try {
    const res = await standardsApi.translatePhrase(form.cnName)
    translateResult.value = res
    const preferred = res.enFullName || res.enName
    if (res.unmatchedSegments.length === 0 && preferred) {
      form.enName = preferred
      ElMessage.success(`已优先填入英文全称 ${preferred}`)
    } else {
      ElMessage.warning(`存在未收录词段（${res.unmatchedSegments.join('、')}），未覆盖英文名`)
    }
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

async function submitDraft() {
  if (!form.code.trim() || !form.cnName.trim() || !form.enName.trim()) {
    ElMessage.warning('请完整填写标准编码、中文名与标准英文名')
    return
  }
  saving.value = true
  try {
    const selectedCs = codeSets.value.find((c) => c.id === form.codeSetId)
    const payload = {
      code: form.code,
      subjectAreaId: form.subjectAreaId,
      cnName: form.cnName,
      enName: form.enName,
      logicalType: form.logicalType,
      lengthVal: form.lengthVal,
      scaleVal: form.scaleVal,
      nullableDefault: form.nullableDefault,
      defaultValue: form.defaultValue || null,
      codeSetId: form.codeSetId,
      codeSetVersion: selectedCs && selectedCs.latestVersion > 0 ? selectedCs.latestVersion : null,
      classificationId: form.classificationId,
      changeSummary: form.changeSummary,
      lockVersion: form.lockVersion,
    }
    if (editingId.value) {
      await standardsApi.saveDataElementDraft(editingId.value, payload)
    } else {
      await standardsApi.createDataElement(payload)
    }
    ElMessage.success('数据元草稿已保存')
    formDrawerVisible.value = false
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    saving.value = false
  }
}

function handleMoreCommand(cmd: string, row: DataElementSummary) {
  if (cmd === 'versions') openDetail(row, 'versions')
  else if (cmd === 'impact') openDetail(row, 'impact')
}

async function handleBatchPublish() {
  if (!selectedRows.value.length) return
  try {
    await ElMessageBox.confirm(
      `确认批量发布选中的 ${selectedRows.value.length} 个数据元？系统将逐个校验审批门禁与引用完整性并生成不可变快照版本。`,
      '批量发布数据元',
      { type: 'info', confirmButtonText: '确认批量发布', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  batchPublishing.value = true
  try {
    const res = await standardsApi.batchPublishDataElements(selectedRows.value.map((r) => r.id))
    if (res.failedCount === 0) {
      ElMessage.success(`批量发布成功：共发布 ${res.succeededCount} 个数据元`)
    } else {
      batchResultDialog.result = res
      batchResultDialog.visible = true
    }
    selectedRows.value = []
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    batchPublishing.value = false
  }
}

onMounted(load)
</script>

<template>
  <div class="de-workspace" v-loading="loading">
    <SubjectAreaSidebar
      v-model="selectedDomain"
      :subject-areas="subjectAreas"
      all-label="全部数据元"
      :total-count="rows.length"
      :unassigned-count="unassignedCount"
      :count-for-domain="domainTreeElementCount"
    />

    <el-card shadow="never" class="de-main-panel">
      <PageHeader :title="listHeaderTitle" :description="listHeaderDesc">
        <template v-if="perms.canManageStandards.value">
          <el-button
            v-if="selectedRows.length > 0"
            type="success"
            :icon="Promotion"
            :loading="batchPublishing"
            @click="handleBatchPublish"
          >
            批量发布 ({{ selectedRows.length }})
          </el-button>
          <el-button :icon="Upload" @click="importDrawerVisible = true">Excel 导入</el-button>
          <el-button type="primary" :icon="Plus" @click="openCreate">
            {{ currentDomainObj ? `在「${currentDomainObj.name}」新建数据元` : '新建数据元' }}
          </el-button>
        </template>
      </PageHeader>

      <div class="toolbar">
        <div class="toolbar-filters">
          <el-input
            v-model="keyword"
            placeholder="搜索标准编码 / 中文名 / 英文名"
            :prefix-icon="Search"
            clearable
            style="width: 280px"
            @change="load"
          />
        </div>
      </div>

      <el-table :data="filteredRows" @selection-change="(val: DataElementSummary[]) => (selectedRows = val)">
        <el-table-column v-if="perms.canManageStandards.value" type="selection" width="46" />
        <el-table-column prop="code" label="标准编码" width="165">
          <template #default="{ row }">
            <el-button link type="primary" class="code-link" @click="openDetail(row)">
              <code>{{ row.code }}</code>
            </el-button>
          </template>
        </el-table-column>
        <el-table-column prop="cnName" label="中文名" min-width="130">
          <template #default="{ row }">
            <el-button link type="primary" class="name-link" @click="openDetail(row)">
              {{ row.cnName }}
            </el-button>
          </template>
        </el-table-column>
        <el-table-column prop="enName" label="标准英文名" min-width="140">
          <template #default="{ row }"><code>{{ row.enName }}</code></template>
        </el-table-column>
        <el-table-column label="所属主题域" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">{{ subjectAreaLabel(row.subjectAreaId) }}</template>
        </el-table-column>
        <el-table-column label="当前分类分级" min-width="135">
          <template #default="{ row }">{{ className(row.currentClassificationId) }}</template>
        </el-table-column>
        <el-table-column label="版本与草稿状态" width="200">
          <template #default="{ row }">
            <div class="ver-status-cell">
              <template v-if="row.latestVersion > 0">
                <el-tag type="success" effect="light">v{{ row.latestVersion }}</el-tag>
                <el-tag v-if="row.draftModified" type="warning" effect="light">草稿已修改</el-tag>
                <span v-else class="synced-text">与发布版本一致</span>
              </template>
              <el-tag v-else type="info" effect="light">未发布 · 草稿</el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="210" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button link type="primary" @click="openDetail(row)">详情</el-button>
              <el-button v-if="perms.canManageStandards.value" link type="primary" @click="openEdit(row)">
                编辑
              </el-button>
              <el-dropdown trigger="click" @command="(cmd: string) => handleMoreCommand(cmd, row)">
                <el-button link class="more-btn">
                  更多<el-icon style="margin-left: 2px"><ArrowDown /></el-icon>
                </el-button>
                <template #dropdown>
                  <el-dropdown-menu>
                    <el-dropdown-item command="versions">版本历史</el-dropdown-item>
                    <el-dropdown-item command="impact">下游影响与升级</el-dropdown-item>
                  </el-dropdown-menu>
                </template>
              </el-dropdown>
            </div>
          </template>
        </el-table-column>
      </el-table>

      <el-dialog
        v-model="formDrawerVisible"
        :title="editingId ? '编辑数据元草稿' : '新建数据元'"
        width="680px"
        :close-on-click-modal="false"
        destroy-on-close
      >
        <el-form :model="form" label-width="96px">
          <el-row :gutter="16">
            <el-col :span="12">
              <el-form-item label="标准编码" required>
                <el-input v-model="form.code" :disabled="!!editingId" placeholder="如：DE_ORD_AMT" />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="所属主题域">
                <SubjectAreaTreeSelect
                  v-model="form.subjectAreaId"
                  :subject-areas="subjectAreas"
                  placeholder="请选择主题域（可选）"
                  style="width: 100%"
                />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="中文名" required>
                <div style="display: flex; gap: 6px; width: 100%">
                  <el-input v-model="form.cnName" placeholder="如：订单金额" @input="translateResult = null" />
                  <el-button @click="autoTranslate">翻译</el-button>
                </div>
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="标准英文名" required>
                <el-input v-model="form.enName" placeholder="如：ord_amt" />
              </el-form-item>
            </el-col>
            <el-col v-if="translateResult" :span="24">
              <WordRootTranslateHelper
                :result="translateResult"
                :current-en-name="form.enName"
                @select-en-name="(val) => (form.enName = val)"
                @retranslate="autoTranslate"
              />
            </el-col>
            <el-col :span="12">
              <el-form-item label="逻辑类型" required>
                <el-select v-model="form.logicalType" style="width: 100%">
                  <el-option v-for="t in logicalTypes" :key="t" :label="t" :value="t" />
                </el-select>
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="长度 / 小数位">
                <div style="display: flex; gap: 8px; width: 100%">
                  <el-input-number v-model="form.lengthVal" :min="0" :controls="false" placeholder="长度/精度" style="flex: 1" />
                  <el-input-number v-model="form.scaleVal" :min="0" :controls="false" placeholder="小数位" style="flex: 1" />
                </div>
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="关联码表">
                <el-select v-model="form.codeSetId" clearable placeholder="可选" style="width: 100%">
                  <el-option
                    v-for="cs in codeSets"
                    :key="cs.id"
                    :label="`${cs.name} (${cs.code}${cs.latestVersion ? ` v${cs.latestVersion}` : ' 未发布'})`"
                    :value="cs.id"
                  />
                </el-select>
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="安全分类分级">
                <el-select v-model="form.classificationId" clearable placeholder="可选" style="width: 100%">
                  <el-option v-for="c in classifications" :key="c.id" :label="`${c.name} (L${c.securityLevel})`" :value="c.id" />
                </el-select>
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="默认可空">
                <el-switch v-model="form.nullableDefault" />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="默认值">
                <el-input v-model="form.defaultValue" placeholder="可选" />
              </el-form-item>
            </el-col>
            <el-col :span="24">
              <el-form-item label="变更说明">
                <el-input v-model="form.changeSummary" placeholder="记录本次变更原因" />
              </el-form-item>
            </el-col>
          </el-row>
        </el-form>
        <template #footer>
          <el-button @click="formDrawerVisible = false">取消</el-button>
          <el-button type="primary" :loading="saving" @click="submitDraft">保存草稿</el-button>
        </template>
      </el-dialog>

      <el-dialog v-model="batchResultDialog.visible" title="数据元批量发布结果" width="620px" destroy-on-close>
        <template v-if="batchResultDialog.result">
          <div style="display: flex; gap: 8px; margin-bottom: 12px">
            <el-tag type="info">共处理 {{ batchResultDialog.result.totalRequested }}</el-tag>
            <el-tag type="success">成功 {{ batchResultDialog.result.succeededCount }}</el-tag>
            <el-tag type="warning">跳过 {{ batchResultDialog.result.skippedCount }}</el-tag>
            <el-tag type="danger">失败 {{ batchResultDialog.result.failedCount }}</el-tag>
          </div>
          <el-table :data="batchResultDialog.result.items" size="small" border max-height="320">
            <el-table-column prop="code" label="标准编码" width="150" />
            <el-table-column prop="name" label="中文名" width="130" />
            <el-table-column label="结果" width="84">
              <template #default="{ row }">
                <el-tag :type="row.outcome === 'SUCCEEDED' ? 'success' : 'danger'" size="small">
                  {{ row.outcome === 'SUCCEEDED' ? '成功' : '失败' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="message" label="说明" />
          </el-table>
        </template>
        <template #footer>
          <el-button type="primary" :icon="Check" @click="batchResultDialog.visible = false">知道了</el-button>
        </template>
      </el-dialog>

      <ExcelImportDrawer
        v-model="importDrawerVisible"
        title="批量导入数据元（Excel）"
        description="按标准编码唯一匹配。留空「标准英文名」时自动按词根库分词翻译；下载的模板附带当前租户可用的主题域、分类分级及已发布码表编码清单。"
        conflict-label="同编码处理"
        show-auto-publish
        :download-template="standardsApi.downloadDataElementTemplate"
        :do-import="(file, strategy, autoPub) => standardsApi.importDataElements(file, strategy, autoPub)"
        @imported="load"
      />
    </el-card>
  </div>
</template>

<style scoped>
.de-workspace {
  display: flex;
  gap: 16px;
  align-items: stretch;
  min-height: 100%;
}

.de-main-panel {
  flex: 1;
  min-width: 0;
}

.code-link,
.name-link {
  padding: 0;
  height: auto;
}

.ver-status-cell {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.synced-text {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.row-actions {
  display: inline-flex;
  align-items: center;
  gap: 12px;
}

.row-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.more-btn {
  color: var(--el-text-color-regular);
}
</style>
