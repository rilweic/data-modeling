<script setup lang="ts">
import { ArrowDown, ArrowUp, Check, Delete, Edit, Plus, Promotion, Search, Setting, Upload } from '@element-plus/icons-vue'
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
const DEFAULT_CATEGORY_CODES = new Set(Object.keys(FIXED_TAG_TYPE))

const perms = usePermissions()
const loading = ref(false)
const batchPublishing = ref(false)
const rows = ref<WordRoot[]>([])
const categories = ref<WordRootCategory[]>([])
const keyword = ref('')
const activeCategory = ref(ALL_CATEGORY)
const statusFilter = ref<'ALL' | 'PUBLISHED' | 'DRAFT' | 'DEPRECATED'>('ALL')
const selectedRows = ref<WordRoot[]>([])
const page = ref(1)
const pageSize = ref(20)
const total = ref(0)
const filteredTotal = ref(0)
const categoryCounts = ref<Record<string, number>>({})
const visibleCategoryCounts = ref<Record<string, number>>({})

const translateInput = ref('')
const translateResult = ref<TranslationResult | null>(null)

const drawerVisible = ref(false)
const importDrawerVisible = ref(false)
const saving = ref(false)
const editingRootId = ref<number | null>(null)
const editingRootStatus = ref<string>('DRAFT')
const form = reactive({
  cnName: '',
  enAbbr: '',
  enFull: '',
  category: 'COMMON',
  status: 'PUBLISHED',
})

const catDialogVisible = ref(false)
const catFormVisible = ref(false)
const catSaving = ref(false)
const catInitializing = ref(false)
const editingCatId = ref<number | null>(null)
const catForm = reactive({ code: '', name: '' })

const reassignVisible = ref(false)
const reassignSaving = ref(false)
const reassignSource = ref<WordRootCategory | null>(null)
const reassignTarget = ref('')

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

function statusMeta(status?: string): { label: string; type: 'success' | 'warning' | 'info' } {
  if (status === 'PUBLISHED') return { label: '已发布', type: 'success' }
  if (status === 'DRAFT') return { label: '草稿', type: 'warning' }
  if (status === 'DEPRECATED') return { label: '已废弃', type: 'info' }
  return { label: status || '-', type: 'info' }
}

function rowClassName({ row }: { row: WordRoot }) {
  return row.status === 'DEPRECATED' ? 'is-deprecated-row' : ''
}

const reassignTargets = computed(() =>
  categories.value.filter((c) => c.code !== reassignSource.value?.code)
)
const reassignCount = computed(() => {
  const code = reassignSource.value?.code
  return code ? categoryCounts.value[code] ?? 0 : 0
})

let loadSeq = 0

async function load() {
  const seq = ++loadSeq
  loading.value = true
  try {
    const [pageRes, catList] = await Promise.all([
      standardsApi.pageWordRoots({
        keyword: keyword.value.trim() || undefined,
        category: activeCategory.value === ALL_CATEGORY ? undefined : activeCategory.value,
        status: statusFilter.value === 'ALL' ? undefined : statusFilter.value,
        page: page.value,
        size: pageSize.value,
      }),
      standardsApi.listWordRootCategories(),
    ])
    if (seq !== loadSeq) return

    categories.value = catList
    if (activeCategory.value !== ALL_CATEGORY && !catList.some((c) => c.code === activeCategory.value)) {
      activeCategory.value = ALL_CATEGORY
      page.value = 1
      return await load()
    }
    if (pageRes.items.length === 0 && page.value > 1 && pageRes.total > 0) {
      page.value = Math.max(1, Math.ceil(pageRes.total / pageSize.value))
      return await load()
    }

    rows.value = pageRes.items
    total.value = pageRes.total
    filteredTotal.value = pageRes.filteredTotal
    categoryCounts.value = pageRes.totalCategoryCounts ?? {}
    visibleCategoryCounts.value = pageRes.filteredCategoryCounts ?? {}
    selectedRows.value = []
  } catch (e: any) {
    if (seq === loadSeq) ElMessage.error(e.message)
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function selectCategory(code: string) {
  if (activeCategory.value === code) return
  activeCategory.value = code
  page.value = 1
  load()
}

function handleFilterChange() {
  page.value = 1
  load()
}

function handlePageChange(nextPage: number) {
  page.value = nextPage
  load()
}

function handlePageSizeChange(nextSize: number) {
  pageSize.value = nextSize
  page.value = 1
  load()
}

function defaultCategoryCode() {
  if (activeCategory.value !== ALL_CATEGORY) return activeCategory.value
  if (categories.value.some((c) => c.code === 'COMMON')) return 'COMMON'
  return categories.value[0]?.code ?? 'COMMON'
}

function openCreate(prefillCnName?: string) {
  editingRootId.value = null
  editingRootStatus.value = 'DRAFT'
  Object.assign(form, {
    cnName: typeof prefillCnName === 'string' ? prefillCnName : '',
    enAbbr: '',
    enFull: '',
    category: defaultCategoryCode(),
    status: 'PUBLISHED',
  })
  drawerVisible.value = true
}

function openEdit(row: WordRoot) {
  editingRootId.value = row.id
  editingRootStatus.value = row.status
  Object.assign(form, {
    cnName: row.cnName,
    enAbbr: row.enAbbr,
    enFull: row.enFull,
    category: row.category || defaultCategoryCode(),
    status: row.status,
  })
  drawerVisible.value = true
}

async function refreshAfterMutation() {
  await load()
  if (translateResult.value && translateInput.value.trim()) {
    await handleTranslate()
  }
}

function openCategoryManager() {
  catDialogVisible.value = true
}

function openCreateCategory() {
  editingCatId.value = null
  Object.assign(catForm, { code: '', name: '' })
  catFormVisible.value = true
}

function startEditCategory(cat: WordRootCategory) {
  editingCatId.value = cat.id
  Object.assign(catForm, { code: cat.code, name: cat.name })
  catFormVisible.value = true
}

async function submitCategory() {
  if (!catForm.name.trim() || (editingCatId.value === null && !catForm.code.trim())) {
    ElMessage.warning('请填写完整的分类编码与名称')
    return
  }
  catSaving.value = true
  try {
    if (editingCatId.value !== null) {
      await standardsApi.updateWordRootCategory(editingCatId.value, { name: catForm.name.trim() })
      ElMessage.success('分类已更新')
    } else {
      await standardsApi.createWordRootCategory({
        code: catForm.code.trim().toUpperCase(),
        name: catForm.name.trim(),
      })
      ElMessage.success('分类已新增')
    }
    catFormVisible.value = false
    await load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    catSaving.value = false
  }
}

async function initializeCategories() {
  catInitializing.value = true
  try {
    await standardsApi.initializeWordRootCategories()
    ElMessage.success('已初始化默认分类')
    await load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    catInitializing.value = false
  }
}

async function moveCategory(index: number, delta: number) {
  const next = [...categories.value]
  const target = index + delta
  if (target < 0 || target >= next.length) return
  ;[next[index], next[target]] = [next[target], next[index]]
  try {
    await standardsApi.reorderWordRootCategories(next.map((c) => c.id))
    categories.value = next
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

function requestDeleteCategory(cat: WordRootCategory) {
  const used = categoryCounts.value[cat.code] ?? 0
  if (used > 0) {
    reassignSource.value = cat
    reassignTarget.value = ''
    reassignVisible.value = true
    return
  }
  deleteCategory(cat)
}

async function deleteCategory(cat: WordRootCategory, reassignTo?: string) {
  if (!reassignTo) {
    try {
      await ElMessageBox.confirm(`确认删除词根分类「${cat.name} (${cat.code})」？`, '删除词根分类', {
        type: 'warning',
        confirmButtonText: '确认删除',
        cancelButtonText: '取消',
      })
    } catch {
      return
    }
  }
  try {
    await standardsApi.deleteWordRootCategory(cat.id, reassignTo)
    ElMessage.success(reassignTo ? '词根已迁移，分类已删除' : '分类已删除')
    reassignVisible.value = false
    await load()
  } catch (e: any) {
    ElMessage.error(e.message)
    // 词根数可能已过期（其他用户新增了词根），刷新后按最新计数决定是否引导迁移
    await load()
  }
}

async function confirmReassignDelete() {
  if (!reassignSource.value || !reassignTarget.value) return
  reassignSaving.value = true
  try {
    await deleteCategory(reassignSource.value, reassignTarget.value)
  } finally {
    reassignSaving.value = false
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
    if (editingRootId.value !== null) {
      await standardsApi.updateWordRoot(editingRootId.value, {
        cnName: form.cnName,
        enAbbr: editingRootStatus.value === 'DRAFT' ? form.enAbbr : undefined,
        enFull: form.enFull,
        category: form.category,
      })
      ElMessage.success('词根已更新')
    } else {
      await standardsApi.createWordRoot(form)
      ElMessage.success('词根已保存')
    }
    drawerVisible.value = false
    await refreshAfterMutation()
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
    await refreshAfterMutation()
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

async function deprecateSingle(row: WordRoot) {
  try {
    await ElMessageBox.confirm(
      `确认废弃词根「${row.cnName} (${row.enAbbr})」？废弃后将不再参与中文分词翻译，可随时恢复启用。`,
      '废弃词根',
      { type: 'warning', confirmButtonText: '确认废弃', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    await standardsApi.updateWordRootStatus(row.id, 'DEPRECATED')
    ElMessage.success(`词根「${row.cnName}」已废弃`)
    await refreshAfterMutation()
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

async function restoreSingle(row: WordRoot) {
  try {
    await ElMessageBox.confirm(
      `确认恢复发布词根「${row.cnName} (${row.enAbbr})」？恢复后将重新参与分词翻译。`,
      '恢复发布词根',
      { type: 'info', confirmButtonText: '确认恢复', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    await standardsApi.updateWordRootStatus(row.id, 'PUBLISHED')
    ElMessage.success(`词根「${row.cnName}」已恢复发布`)
    await refreshAfterMutation()
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

async function deleteSingle(row: WordRoot) {
  try {
    await ElMessageBox.confirm(
      `确认删除草稿词根「${row.cnName} (${row.enAbbr})」？删除后无法恢复。`,
      '删除草稿词根',
      { type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    await standardsApi.deleteWordRoot(row.id)
    ElMessage.success(`词根「${row.cnName}」已删除`)
    await refreshAfterMutation()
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
    await refreshAfterMutation()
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
        <el-button type="primary" :icon="Plus" @click="openCreate()">新建词根</el-button>
      </template>
    </PageHeader>

    <div class="translator-box">
      <div class="translator-row">
        <span class="translator-label">分词翻译试算</span>
        <el-input
          v-model="translateInput"
          placeholder="输入中文业务词组，例如：项目经理"
          style="width: 300px"
          clearable
          @keyup.enter="handleTranslate"
        />
        <el-button @click="handleTranslate">翻译</el-button>
        <template v-if="translateResult">
          <template v-if="translateResult.unmatchedSegments.length === 0 && (translateResult.enFullName || translateResult.enName)">
            <span class="result-pair">
              <span class="result-tag">全称</span>
              <code class="result-code">{{ translateResult.enFullName || translateResult.enName }}</code>
            </span>
            <span v-if="translateResult.enName && translateResult.enName !== translateResult.enFullName" class="result-pair">
              <span class="result-tag">简称</span>
              <code class="result-code abbr">{{ translateResult.enName }}</code>
            </span>
            <el-tag type="success" effect="light">全部命中词根库</el-tag>
          </template>
          <el-tag v-else-if="translateResult.unmatchedSegments.length" type="warning" effect="light">
            存在未收录词段，暂不生成残缺译名
          </el-tag>
        </template>
      </div>
      <div v-if="translateResult?.segments?.length" class="translator-segments">
        <template v-for="(seg, idx) in translateResult.segments" :key="`${seg.text}-${idx}`">
          <span v-if="idx > 0" class="seg-plus">+</span>
          <el-tooltip v-if="seg.matched" :content="`英文全称：${seg.enFull || seg.enAbbr}`" placement="top">
            <span class="seg-chip matched">
              {{ seg.text }} <code>{{ seg.enAbbr }}</code>
            </span>
          </el-tooltip>
          <span v-else class="seg-chip unmatched">
            {{ seg.text }} <span class="seg-miss">未收录</span>
            <el-button
              v-if="perms.canManageStandards.value"
              link
              type="primary"
              size="small"
              :icon="Plus"
              style="padding: 0 2px; height: auto; font-size: 12px"
              @click="openCreate(seg.text)"
            >
              补录
            </el-button>
          </span>
        </template>
      </div>
    </div>

    <div class="toolbar">
      <div class="cat-pills">
        <button
          type="button"
          class="cat-pill"
          :class="{ active: activeCategory === ALL_CATEGORY }"
          @click="selectCategory(ALL_CATEGORY)"
        >
          全部 <span class="cat-cnt">{{ filteredTotal }}</span>
        </button>
        <button
          v-for="c in categories"
          :key="c.code"
          type="button"
          class="cat-pill"
          :class="{ active: activeCategory === c.code }"
          @click="selectCategory(c.code)"
        >
          {{ c.name }} <span class="cat-cnt">{{ visibleCategoryCounts[c.code] ?? 0 }}</span>
        </button>
      </div>
      <div class="toolbar-right">
        <el-select v-model="statusFilter" style="width: 118px" @change="handleFilterChange">
          <el-option label="全部状态" value="ALL" />
          <el-option label="已发布" value="PUBLISHED" />
          <el-option label="草稿" value="DRAFT" />
          <el-option label="已废弃" value="DEPRECATED" />
        </el-select>
        <el-input
          v-model="keyword"
          placeholder="搜索中文词根 / 英文简称 / 英文全称"
          :prefix-icon="Search"
          clearable
          style="width: 250px"
          @keyup.enter="handleFilterChange"
          @clear="handleFilterChange"
          @change="handleFilterChange"
        />
      </div>
    </div>

    <el-table
      v-loading="loading"
      :data="rows"
      :row-class-name="rowClassName"
      @selection-change="(val: WordRoot[]) => (selectedRows = val)"
    >
      <el-table-column v-if="perms.canManageStandards.value" type="selection" width="46" />
      <el-table-column prop="cnName" label="中文词根" min-width="150" />
      <el-table-column prop="enAbbr" label="英文简称" width="160">
        <template #default="{ row }"><code class="abbr-code">{{ row.enAbbr }}</code></template>
      </el-table-column>
      <el-table-column prop="enFull" label="英文全称" min-width="180" />
      <el-table-column label="词根分类" width="150">
        <template #default="{ row }">
          <el-dropdown
            v-if="perms.canManageStandards.value && categories.length && row.status !== 'DEPRECATED'"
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
      <el-table-column prop="status" label="状态" width="106">
        <template #default="{ row }">
          <el-tag :type="statusMeta(row.status).type" effect="light">
            {{ statusMeta(row.status).label }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column v-if="perms.canManageStandards.value" label="操作" width="175" fixed="right">
        <template #default="{ row }">
          <template v-if="row.status === 'DRAFT'">
            <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
            <el-button link type="success" @click="publishSingle(row)">发布</el-button>
            <el-button link type="danger" @click="deleteSingle(row)">删除</el-button>
          </template>
          <template v-else-if="row.status === 'PUBLISHED'">
            <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
            <el-button link type="danger" @click="deprecateSingle(row)">废弃</el-button>
          </template>
          <template v-else-if="row.status === 'DEPRECATED'">
            <el-button link type="primary" @click="restoreSingle(row)">恢复发布</el-button>
          </template>
        </template>
      </el-table-column>
    </el-table>

    <div class="pagination-bar">
      <el-pagination
        background
        layout="total, sizes, prev, pager, next, jumper"
        :total="total"
        :current-page="page"
        :page-size="pageSize"
        :page-sizes="[10, 20, 50, 100]"
        @current-change="handlePageChange"
        @size-change="handlePageSizeChange"
      />
    </div>

    <el-dialog
      v-model="drawerVisible"
      :title="editingRootId === null ? '新建词根' : '编辑词根'"
      width="460px"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <el-form :model="form" label-width="88px">
        <el-form-item label="中文词根" required>
          <el-input v-model="form.cnName" placeholder="如：订单" />
        </el-form-item>
        <el-form-item label="英文简称" required>
          <el-input
            v-model="form.enAbbr"
            :disabled="editingRootId !== null && editingRootStatus === 'PUBLISHED'"
            placeholder="如：ord（自动转小写）"
          />
          <div v-if="editingRootId !== null && editingRootStatus === 'PUBLISHED'" class="field-hint">
            已发布词根不可修改英文简称；如需替换，请废弃后新建词根
          </div>
        </el-form-item>
        <el-form-item label="英文全称" required>
          <el-input v-model="form.enFull" placeholder="如：order" />
        </el-form-item>
        <el-form-item label="词根分类">
          <el-select v-model="form.category" style="width: 100%">
            <el-option v-for="c in categories" :key="c.code" :label="`${c.name} (${c.code})`" :value="c.code" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="editingRootId === null" label="初始状态">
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

    <el-dialog v-model="catDialogVisible" title="词根分类管理" width="720px" :close-on-click-modal="false">
      <div class="cat-toolbar">
        <span class="cat-hint">分类编码是词根引用的稳定标识，创建后不可修改；删除仍被引用的分类时可指定迁移目标。</span>
        <el-button type="primary" :icon="Plus" @click="openCreateCategory">新建分类</el-button>
      </div>

      <el-table v-if="categories.length" :data="categories" size="small" border max-height="380">
        <el-table-column label="顺序" width="100">
          <template #default="{ $index }">
            <el-button link :icon="ArrowUp" :disabled="$index === 0" @click="moveCategory($index, -1)" />
            <el-button
              link
              :icon="ArrowDown"
              :disabled="$index === categories.length - 1"
              @click="moveCategory($index, 1)"
            />
          </template>
        </el-table-column>
        <el-table-column prop="code" label="分类编码" width="150">
          <template #default="{ row }"><code>{{ row.code }}</code></template>
        </el-table-column>
        <el-table-column prop="name" label="分类名称" min-width="140" />
        <el-table-column label="词根数" width="80">
          <template #default="{ row }">{{ categoryCounts[row.code] ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="来源" width="80">
          <template #default="{ row }">
            <el-tag :type="DEFAULT_CATEGORY_CODES.has(row.code) ? 'info' : 'success'" size="small" effect="plain">
              {{ DEFAULT_CATEGORY_CODES.has(row.code) ? '默认' : '自定义' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="130" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" :icon="Edit" @click="startEditCategory(row)">编辑</el-button>
            <el-button link type="danger" :icon="Delete" @click="requestDeleteCategory(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>

      <el-empty v-else description="尚未配置词根分类">
        <el-button :loading="catInitializing" @click="initializeCategories">初始化默认分类</el-button>
        <el-button type="primary" :icon="Plus" @click="openCreateCategory">新建分类</el-button>
      </el-empty>

      <template #footer>
        <el-button @click="catDialogVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="catFormVisible"
      :title="editingCatId === null ? '新建词根分类' : '编辑词根分类'"
      width="440px"
      append-to-body
      :close-on-click-modal="false"
    >
      <el-form :model="catForm" label-width="80px">
        <el-form-item label="分类编码" required>
          <el-input
            v-model="catForm.code"
            :disabled="editingCatId !== null"
            placeholder="如 FINANCE（创建后不可修改）"
          />
        </el-form-item>
        <el-form-item label="分类名称" required>
          <el-input v-model="catForm.name" placeholder="如 财务专用" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="catFormVisible = false">取消</el-button>
        <el-button type="primary" :loading="catSaving" @click="submitCategory">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="reassignVisible" title="迁移词根后删除分类" width="460px" append-to-body>
      <p class="reassign-hint">
        分类「{{ reassignSource?.name }}」下还有 {{ reassignCount }} 个词根，删除前请选择迁移目标。
      </p>
      <el-select v-model="reassignTarget" placeholder="选择目标分类" style="width: 100%">
        <el-option v-for="c in reassignTargets" :key="c.code" :label="`${c.name} (${c.code})`" :value="c.code" />
      </el-select>
      <template #footer>
        <el-button @click="reassignVisible = false">取消</el-button>
        <el-button type="danger" :loading="reassignSaving" :disabled="!reassignTarget" @click="confirmReassignDelete">
          迁移并删除
        </el-button>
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
      @imported="refreshAfterMutation"
    />
  </el-card>
</template>

<style scoped>
.translator-box {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px 16px;
  margin-bottom: 14px;
  background: #fafafa;
  border: 1px solid #f0f0f0;
  border-radius: 6px;
}

.translator-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.translator-segments {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  font-size: 12px;
}

.seg-plus {
  color: var(--el-text-color-secondary);
}

.seg-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 8px;
  border-radius: 4px;
}

.seg-chip.matched {
  background: #f6ffed;
  border: 1px solid #b7eb8f;
  color: #237804;
}

.seg-chip.matched code {
  color: #1677ff;
  font-weight: 600;
}

.seg-chip.unmatched {
  background: #fffbe6;
  border: 1px dashed #faad14;
  color: #ad6800;
}

.seg-miss {
  font-size: 11px;
  color: #d48806;
}

.translator-label {
  font-size: 13px;
  color: var(--el-text-color-regular);
  font-weight: 500;
}

.result-pair {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.result-tag {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.result-code {
  font-size: 13px;
  color: #1677ff;
  background: #e6f4ff;
  padding: 3px 8px;
  border-radius: 4px;
}

.result-code.abbr {
  color: var(--el-text-color-regular);
  background: #f0f2f5;
}

.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}

.toolbar-right {
  display: flex;
  align-items: center;
  gap: 8px;
}

.field-hint {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.4;
  color: var(--el-text-color-secondary);
}

:deep(.is-deprecated-row) {
  color: var(--el-text-color-secondary);
  background: #fafafa;
}

:deep(.is-deprecated-row) .abbr-code {
  text-decoration: line-through;
  color: var(--el-text-color-secondary);
}

.pagination-bar {
  display: flex;
  justify-content: flex-end;
  margin-top: 16px;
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

.cat-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
}

.cat-hint {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  line-height: 1.5;
}

.reassign-hint {
  margin: 0 0 12px;
  font-size: 13px;
  color: var(--el-text-color-regular);
  line-height: 1.6;
}
</style>
