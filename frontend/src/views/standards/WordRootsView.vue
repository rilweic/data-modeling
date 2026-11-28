<script setup lang="ts">
import { ArrowDown, Check, Delete, Edit, Plus, Promotion, Search, Setting, Upload } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { computed, onMounted, reactive, ref } from 'vue'
import ExcelImportDrawer from '../../components/ExcelImportDrawer.vue'
import PageHeader from '../../components/PageHeader.vue'
import {
  standardsApi,
  type BatchStandardPublishResult,
  type TranslationResult,
  type WordRoot,
  type WordRootCategory,
} from '../../api/standards'
import { usePermissions } from '../../utils/rbac'

const TAG_TYPES = ['info', 'primary', 'success', 'warning', 'danger'] as const
const FIXED_TAG_TYPE: Record<string, (typeof TAG_TYPES)[number]> = {
  COMMON: 'info',
  ENTITY: 'primary',
  TIME_METRIC: 'success',
  STATUS_TYPE: 'warning',
  BIZ_DOMAIN: 'danger',
}

const ALL_CATEGORY = '__ALL__'

const perms = usePermissions()
const loading = ref(false)
const batchPublishing = ref(false)
const rows = ref<WordRoot[]>([])
const categories = ref<WordRootCategory[]>([])
const keyword = ref('')
const activeCategory = ref(ALL_CATEGORY)
const selectedRows = ref<WordRoot[]>([])

const translateInput = ref('')
const translateResult = ref<TranslationResult | null>(null)

const drawerVisible = ref(false)
const importDrawerVisible = ref(false)
const saving = ref(false)
const form = reactive({
  cnName: '',
  enAbbr: '',
  enFull: '',
  category: 'COMMON',
  status: 'PUBLISHED',
})

const catDialogVisible = ref(false)
const catSaving = ref(false)
const editingCatId = ref<number | null>(null)
const catForm = reactive({
  code: '',
  name: '',
  sortOrder: 60,
})

const batchResultDialog = reactive({
  visible: false,
  result: null as BatchStandardPublishResult | null,
})

const categoryByCode = computed(() => {
  const m = new Map<string, WordRootCategory>()
  for (const c of categories.value) m.set(c.code, c)
  return m
})

function categoryMeta(code?: string) {
  const key = code || 'COMMON'
  const found = categoryByCode.value.get(key)
  const idx = categories.value.findIndex((c) => c.code === key)
  const type = FIXED_TAG_TYPE[key] ?? TAG_TYPES[(idx >= 0 ? idx : 0) % TAG_TYPES.length]
  return { label: found ? found.name : key, type }
}

const filteredRows = computed(() => {
  if (activeCategory.value === ALL_CATEGORY) return rows.value
  return rows.value.filter((r) => (r.category || 'COMMON') === activeCategory.value)
})

const totalCount = computed(() => rows.value.length)

const categoryCounts = computed(() => {
  const counts: Record<string, number> = {}
  for (const c of categories.value) counts[c.code] = 0
  for (const r of rows.value) {
    const k = r.category || 'COMMON'
    counts[k] = (counts[k] ?? 0) + 1
  }
  return counts
})

async function load() {
  loading.value = true
  try {
    const [rootList, catList] = await Promise.all([
      standardsApi.listWordRoots(keyword.value),
      standardsApi.listWordRootCategories(),
    ])
    rows.value = rootList
    categories.value = catList
    if (activeCategory.value !== ALL_CATEGORY && !catList.some((c) => c.code === activeCategory.value)) {
      activeCategory.value = ALL_CATEGORY
    }
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    loading.value = false
  }
}

function defaultCategoryCode() {
  if (activeCategory.value !== ALL_CATEGORY) return activeCategory.value
  if (categories.value.some((c) => c.code === 'COMMON')) return 'COMMON'
  return categories.value[0]?.code ?? 'COMMON'
}

function openCreate() {
  Object.assign(form, {
    cnName: '',
    enAbbr: '',
    enFull: '',
    category: defaultCategoryCode(),
    status: 'PUBLISHED',
  })
  drawerVisible.value = true
}

function openCategoryManager() {
  resetCatForm()
  catDialogVisible.value = true
}

function resetCatForm() {
  editingCatId.value = null
  const maxOrder = categories.value.reduce((m, c) => Math.max(m, c.sortOrder), 0)
  Object.assign(catForm, { code: '', name: '', sortOrder: maxOrder + 10 })
}

function startEditCategory(cat: WordRootCategory) {
  editingCatId.value = cat.id
  Object.assign(catForm, { code: cat.code, name: cat.name, sortOrder: cat.sortOrder })
}

async function submitCategory() {
  if (!catForm.name.trim() || (editingCatId.value === null && !catForm.code.trim())) {
    ElMessage.warning('请填写完整的分类编码与名称')
    return
  }
  catSaving.value = true
  try {
    if (editingCatId.value !== null) {
      await standardsApi.updateWordRootCategory(editingCatId.value, {
        name: catForm.name.trim(),
        sortOrder: catForm.sortOrder,
      })
      ElMessage.success('分类已更新')
    } else {
      await standardsApi.createWordRootCategory({
        code: catForm.code.trim().toUpperCase(),
        name: catForm.name.trim(),
        sortOrder: catForm.sortOrder,
      })
      ElMessage.success('分类已新增')
    }
    resetCatForm()
    await load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    catSaving.value = false
  }
}

async function deleteCategory(cat: WordRootCategory) {
  try {
    await ElMessageBox.confirm(`确认删除词根分类「${cat.name} (${cat.code})」？`, '删除词根分类', {
      type: 'warning',
      confirmButtonText: '确认删除',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  try {
    await standardsApi.deleteWordRootCategory(cat.id)
    ElMessage.success('分类已删除')
    if (editingCatId.value === cat.id) resetCatForm()
    await load()
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

async function changeRowCategory(row: WordRoot, nextCategory: string) {
  if (row.category === nextCategory) return
  try {
    await standardsApi.updateWordRootCategoryAssignment(row.id, nextCategory)
    ElMessage.success(`词根「${row.cnName}」已调整至「${categoryMeta(nextCategory).label}」`)
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

async function handleTranslate() {
  if (!translateInput.value.trim()) {
    ElMessage.warning('请输入需要翻译的中文业务词组')
    return
  }
  try {
    translateResult.value = await standardsApi.translatePhrase(translateInput.value)
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

async function submit() {
  if (!form.cnName.trim() || !form.enAbbr.trim() || !form.enFull.trim()) {
    ElMessage.warning('请完整填写中文词根、英文简称和英文全称')
    return
  }
  saving.value = true
  try {
    await standardsApi.createWordRoot(form)
    ElMessage.success('词根已保存')
    drawerVisible.value = false
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    saving.value = false
  }
}

async function publishSingle(row: WordRoot) {
  try {
    await standardsApi.updateWordRootStatus(row.id, 'PUBLISHED')
    ElMessage.success(`词根「${row.cnName}」已发布`)
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

async function handleBatchPublish() {
  if (!selectedRows.value.length) return
  try {
    await ElMessageBox.confirm(
      `确认批量发布选中的 ${selectedRows.value.length} 个词根？（已发布的词根会自动跳过）`,
      '批量发布词根',
      { type: 'info', confirmButtonText: '确认发布', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  batchPublishing.value = true
  try {
    const res = await standardsApi.batchPublishWordRoots(selectedRows.value.map((r) => r.id))
    if (res.failedCount === 0) {
      ElMessage.success(`批量发布完成：成功 ${res.succeededCount} 个，跳过 ${res.skippedCount} 个`)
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
  <el-card shadow="never">
    <PageHeader title="词根库" description="维护统一中英文业务词根与可配置分类标签，支持字段中文名自动分词翻译、Excel 导入与批量发布">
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
        <el-button :icon="Setting" @click="openCategoryManager">分类管理</el-button>
        <el-button :icon="Upload" @click="importDrawerVisible = true">Excel 导入</el-button>
        <el-button type="primary" :icon="Plus" @click="openCreate">新建词根</el-button>
      </template>
    </PageHeader>

    <div class="translator-box">
      <span class="translator-label">分词翻译试算</span>
      <el-input
        v-model="translateInput"
        placeholder="输入中文业务词组，例如：项目任务预算金额"
        style="width: 300px"
        clearable
        @keyup.enter="handleTranslate"
      />
      <el-button @click="handleTranslate">翻译</el-button>
      <template v-if="translateResult">
        <code class="result-code">{{ translateResult.enName || '(无命中词根)' }}</code>
        <el-tag v-if="translateResult.unmatchedSegments.length" type="warning" effect="light">
          未命中：{{ translateResult.unmatchedSegments.join('、') }}
        </el-tag>
        <el-tag v-else-if="translateResult.enName" type="success" effect="light">全部命中词根库</el-tag>
      </template>
    </div>

    <div class="toolbar">
      <div class="cat-pills">
        <button
          type="button"
          class="cat-pill"
          :class="{ active: activeCategory === ALL_CATEGORY }"
          @click="activeCategory = ALL_CATEGORY"
        >
          全部 <span class="cat-cnt">{{ totalCount }}</span>
        </button>
        <button
          v-for="c in categories"
          :key="c.code"
          type="button"
          class="cat-pill"
          :class="{ active: activeCategory === c.code }"
          @click="activeCategory = c.code"
        >
          {{ c.name }} <span class="cat-cnt">{{ categoryCounts[c.code] ?? 0 }}</span>
        </button>
      </div>
      <el-input
        v-model="keyword"
        placeholder="搜索中文词根 / 英文简称 / 英文全称"
        :prefix-icon="Search"
        clearable
        style="width: 260px"
        @change="load"
      />
    </div>

    <el-table v-loading="loading" :data="filteredRows" @selection-change="(val: WordRoot[]) => (selectedRows = val)">
      <el-table-column v-if="perms.canManageStandards.value" type="selection" width="46" />
      <el-table-column prop="cnName" label="中文词根" min-width="150" />
      <el-table-column prop="enAbbr" label="英文简称" width="160">
        <template #default="{ row }"><code>{{ row.enAbbr }}</code></template>
      </el-table-column>
      <el-table-column prop="enFull" label="英文全称" min-width="180" />
      <el-table-column label="词根分类" width="150">
        <template #default="{ row }">
          <el-dropdown
            v-if="perms.canManageStandards.value && categories.length"
            trigger="click"
            @command="(cmd: string) => changeRowCategory(row, cmd)"
          >
            <el-tag :type="categoryMeta(row.category).type" size="small" effect="light" class="clickable-cat-tag">
              {{ categoryMeta(row.category).label }}
              <el-icon style="margin-left: 3px; vertical-align: -1px"><ArrowDown /></el-icon>
            </el-tag>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item
                  v-for="c in categories"
                  :key="c.code"
                  :command="c.code"
                  :disabled="c.code === row.category"
                >
                  {{ c.name }}
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <el-tag v-else :type="categoryMeta(row.category).type" size="small" effect="light">
            {{ categoryMeta(row.category).label }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="status" label="状态" width="110">
        <template #default="{ row }">
          <el-tag :type="row.status === 'PUBLISHED' ? 'success' : 'warning'" effect="light">
            {{ row.status === 'PUBLISHED' ? '已发布' : row.status === 'DRAFT' ? '草稿' : row.status }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column v-if="perms.canManageStandards.value" label="操作" width="100" fixed="right">
        <template #default="{ row }">
          <el-button
            v-if="row.status !== 'PUBLISHED' && row.status !== 'DEPRECATED'"
            link
            type="success"
            @click="publishSingle(row)"
          >
            发布
          </el-button>
          <span v-else style="font-size: 12px; color: var(--el-text-color-secondary)">-</span>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="drawerVisible" title="新建词根" width="460px" :close-on-click-modal="false" destroy-on-close>
      <el-form :model="form" label-width="88px">
        <el-form-item label="中文词根" required>
          <el-input v-model="form.cnName" placeholder="如：订单" />
        </el-form-item>
        <el-form-item label="英文简称" required>
          <el-input v-model="form.enAbbr" placeholder="如：ord（自动转小写）" />
        </el-form-item>
        <el-form-item label="英文全称" required>
          <el-input v-model="form.enFull" placeholder="如：order" />
        </el-form-item>
        <el-form-item label="词根分类">
          <el-select v-model="form.category" style="width: 100%">
            <el-option v-for="c in categories" :key="c.code" :label="`${c.name} (${c.code})`" :value="c.code" />
          </el-select>
        </el-form-item>
        <el-form-item label="初始状态">
          <el-radio-group v-model="form.status">
            <el-radio value="PUBLISHED">直接发布</el-radio>
            <el-radio value="DRAFT">保存草稿（稍后批量发布）</el-radio>
          </el-radio-group>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="drawerVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submit">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="catDialogVisible" title="词根分类管理" width="660px" :close-on-click-modal="false" destroy-on-close>
      <div class="cat-form-bar">
        <el-input
          v-model="catForm.code"
          placeholder="分类编码，如 FINANCE"
          :disabled="editingCatId !== null"
          style="width: 170px"
        />
        <el-input v-model="catForm.name" placeholder="分类名称，如 财务专用" style="flex: 1" />
        <el-input-number v-model="catForm.sortOrder" :min="0" :max="9999" :step="10" controls-position="right" style="width: 110px" />
        <el-button type="primary" :loading="catSaving" @click="submitCategory">
          {{ editingCatId ? '保存修改' : '新增分类' }}
        </el-button>
        <el-button v-if="editingCatId" @click="resetCatForm">取消</el-button>
      </div>

      <el-table :data="categories" size="small" border max-height="360">
        <el-table-column prop="sortOrder" label="排序" width="70" />
        <el-table-column prop="code" label="分类编码" width="150">
          <template #default="{ row }"><code>{{ row.code }}</code></template>
        </el-table-column>
        <el-table-column prop="name" label="分类名称" min-width="150" />
        <el-table-column label="词根数" width="80">
          <template #default="{ row }">{{ categoryCounts[row.code] ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="操作" width="130" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" :icon="Edit" @click="startEditCategory(row)">编辑</el-button>
            <el-tooltip
              v-if="(categoryCounts[row.code] ?? 0) > 0"
              content="该分类下仍有词根，请先点击表格中的分类标签调整归属后再删除"
              placement="top"
            >
              <el-button link type="danger" :icon="Delete" disabled>删除</el-button>
            </el-tooltip>
            <el-button v-else link type="danger" :icon="Delete" @click="deleteCategory(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>

      <template #footer>
        <el-button @click="catDialogVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="batchResultDialog.visible" title="词根批量发布结果" width="600px" destroy-on-close>
      <template v-if="batchResultDialog.result">
        <div style="display: flex; gap: 8px; margin-bottom: 12px">
          <el-tag type="info">共处理 {{ batchResultDialog.result.totalRequested }}</el-tag>
          <el-tag type="success">成功 {{ batchResultDialog.result.succeededCount }}</el-tag>
          <el-tag type="warning">跳过 {{ batchResultDialog.result.skippedCount }}</el-tag>
          <el-tag type="danger">失败 {{ batchResultDialog.result.failedCount }}</el-tag>
        </div>
        <el-table :data="batchResultDialog.result.items" size="small" border max-height="320">
          <el-table-column prop="code" label="英文简称" width="120" />
          <el-table-column prop="name" label="中文词根" width="120" />
          <el-table-column label="结果" width="90">
            <template #default="{ row }">
              <el-tag :type="row.outcome === 'SUCCEEDED' ? 'success' : row.outcome === 'SKIPPED' ? 'warning' : 'danger'" size="small">
                {{ row.outcome === 'SUCCEEDED' ? '成功' : row.outcome === 'SKIPPED' ? '跳过' : '失败' }}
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
      title="批量导入词根（Excel）"
      description="按英文简称（自动转小写）唯一匹配，支持下载标准 .xlsx 模板后批量维护导入。"
      conflict-label="同简称处理"
      :download-template="standardsApi.downloadWordRootTemplate"
      :do-import="(file, strategy) => standardsApi.importWordRoots(file, strategy)"
      @imported="load"
    />
  </el-card>
</template>

<style scoped>
.translator-box {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding: 12px 16px;
  margin-bottom: 14px;
  background: #fafafa;
  border: 1px solid #f0f0f0;
  border-radius: 6px;
}

.translator-label {
  font-size: 13px;
  color: var(--el-text-color-regular);
  font-weight: 500;
}

.result-code {
  font-size: 13px;
  color: #1677ff;
  background: #e6f4ff;
  padding: 3px 8px;
  border-radius: 4px;
}

.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}

.cat-pills {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.cat-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 5px 11px;
  border-radius: 6px;
  border: 1px solid #e6eaf2;
  background: #fff;
  color: var(--el-text-color-regular);
  font-size: 13px;
  cursor: pointer;
  transition: all 0.15s;
}

.cat-pill:hover {
  border-color: #b3d4ff;
  color: #1677ff;
}

.cat-pill.active {
  background: #eff6ff;
  border-color: #1677ff;
  color: #1677ff;
  font-weight: 600;
}

.cat-cnt {
  padding: 0 6px;
  border-radius: 10px;
  background: #f0f2f5;
  color: var(--el-text-color-secondary);
  font-size: 11px;
}

.cat-pill.active .cat-cnt {
  background: #dbeafe;
  color: #1677ff;
}

.clickable-cat-tag {
  cursor: pointer;
}

.cat-form-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 14px;
}
</style>
