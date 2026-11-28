<script setup lang="ts">
import { ArrowLeft, Check, Delete, Folder, FolderAdd, Plus, Promotion, Search, Upload } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import ExcelImportDrawer from '../../components/ExcelImportDrawer.vue'
import PageHeader from '../../components/PageHeader.vue'
import {
  standardsApi,
  type BatchStandardPublishResult,
  type CodeSetCategory,
  type CodeSetItemInput,
  type CodeSetSummary,
} from '../../api/standards'
import { usePermissions } from '../../utils/rbac'

const route = useRoute()
const router = useRouter()
const perms = usePermissions()
const loading = ref(false)
const batchPublishing = ref(false)
const rows = ref<CodeSetSummary[]>([])
const categories = ref<CodeSetCategory[]>([])
const selectedCategory = ref<'ALL' | 'UNASSIGNED' | number>('ALL')
const keyword = ref('')
const selectedRows = ref<CodeSetSummary[]>([])
const mode = ref<'list' | 'form'>('list')
const importDrawerVisible = ref(false)

const saving = ref(false)
const editingId = ref<number | null>(null)
const form = reactive({
  categoryId: null as number | null,
  code: '',
  name: '',
  changeSummary: '',
  lockVersion: 1,
  items: [] as CodeSetItemInput[],
})

const catDialogVisible = ref(false)
const catForm = reactive({ saving: false, parentId: null as number | null, code: '', name: '', sortOrder: 10 })

const batchResultDialog = reactive({
  visible: false,
  result: null as BatchStandardPublishResult | null,
})

interface CatTreeNode {
  id: number
  label: string
  code: string
  parentId: number | null
  children?: CatTreeNode[]
}

const categoryTree = computed<CatTreeNode[]>(() => {
  const byParent = new Map<number | null, CodeSetCategory[]>()
  for (const c of categories.value) {
    const list = byParent.get(c.parentId ?? null) ?? []
    list.push(c)
    byParent.set(c.parentId ?? null, list)
  }
  const build = (parentId: number | null): CatTreeNode[] =>
    (byParent.get(parentId) ?? []).map((c) => {
      const kids = build(c.id)
      return {
        id: c.id,
        label: c.name,
        code: c.code,
        parentId: c.parentId,
        ...(kids.length ? { children: kids } : {}),
      }
    })
  return build(null)
})

const categoryPathMap = computed(() => {
  const byId = new Map<number, CodeSetCategory>()
  for (const c of categories.value) byId.set(c.id, c)
  const paths = new Map<number, string>()
  for (const c of categories.value) {
    const parts: string[] = []
    const visited = new Set<number>()
    let cur: CodeSetCategory | undefined = c
    while (cur && !visited.has(cur.id)) {
      visited.add(cur.id)
      parts.unshift(cur.name)
      cur = cur.parentId ? byId.get(cur.parentId) : undefined
    }
    paths.set(c.id, parts.join(' / '))
  }
  return paths
})

function collectDescendants(rootId: number): Set<number> {
  const kidsMap = new Map<number, number[]>()
  for (const c of categories.value) {
    if (c.parentId != null) {
      const l = kidsMap.get(c.parentId) ?? []
      l.push(c.id)
      kidsMap.set(c.parentId, l)
    }
  }
  const ids = new Set<number>()
  const q = [rootId]
  while (q.length) {
    const cur = q.shift()!
    if (ids.has(cur)) continue
    ids.add(cur)
    const kids = kidsMap.get(cur)
    if (kids) q.push(...kids)
  }
  return ids
}

function countInCategory(catId: number): number {
  const allowed = collectDescendants(catId)
  return rows.value.filter((r) => r.categoryId != null && allowed.has(r.categoryId)).length
}

const unassignedCount = computed(() => rows.value.filter((r) => r.categoryId === null).length)

const filteredRows = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return rows.value.filter((r) => {
    if (selectedCategory.value === 'UNASSIGNED' && r.categoryId !== null) return false
    if (typeof selectedCategory.value === 'number') {
      const allowed = collectDescendants(selectedCategory.value)
      if (r.categoryId === null || !allowed.has(r.categoryId)) return false
    }
    if (kw && !r.code.toLowerCase().includes(kw) && !r.name.toLowerCase().includes(kw)) return false
    return true
  })
})

const currentCategoryTitle = computed(() => {
  if (selectedCategory.value === 'ALL') return '全部码表'
  if (selectedCategory.value === 'UNASSIGNED') return '未分类码表'
  return categoryPathMap.value.get(selectedCategory.value) ?? '码表管理'
})

async function load() {
  loading.value = true
  try {
    const [csList, catList] = await Promise.all([
      standardsApi.listCodeSets(),
      standardsApi.listCodeSetCategories(),
    ])
    rows.value = csList
    categories.value = catList

    const editIdQ = Number(route.query.editId)
    if (editIdQ && !Number.isNaN(editIdQ)) {
      const found = csList.find((c) => c.id === editIdQ)
      if (found) {
        router.replace({ path: '/standards/code-sets' })
        await openEdit(found)
      }
    }
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    loading.value = false
  }
}

function openCreate() {
  editingId.value = null
  Object.assign(form, {
    categoryId: typeof selectedCategory.value === 'number' ? selectedCategory.value : null,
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
      categoryId: draft.categoryId ?? row.categoryId ?? null,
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

function openDetail(row: CodeSetSummary, tab?: 'items' | 'versions' | 'references') {
  router.push({
    path: `/standards/code-sets/${row.id}`,
    ...(tab ? { query: { tab } } : {}),
  })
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
        categoryId: form.categoryId,
        name: form.name,
        items: form.items,
        changeSummary: form.changeSummary,
        lockVersion: form.lockVersion,
      })
    } else {
      await standardsApi.createCodeSet({
        categoryId: form.categoryId,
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

async function handleBatchPublish() {
  if (!selectedRows.value.length) return
  try {
    await ElMessageBox.confirm(
      `确认批量发布选中的 ${selectedRows.value.length} 个码表？系统将逐个校验审批门禁并生成不可变快照版本。`,
      '批量发布码表',
      { type: 'info', confirmButtonText: '确认批量发布', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  batchPublishing.value = true
  try {
    const res = await standardsApi.batchPublishCodeSets(selectedRows.value.map((r) => r.id))
    if (res.failedCount === 0) {
      ElMessage.success(`批量发布成功：共发布 ${res.succeededCount} 个码表`)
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

function openCreateCategory() {
  Object.assign(catForm, {
    parentId: typeof selectedCategory.value === 'number' ? selectedCategory.value : null,
    code: '',
    name: '',
    sortOrder: 10,
  })
  catDialogVisible.value = true
}

async function submitCategory() {
  if (!catForm.code.trim() || !catForm.name.trim()) {
    ElMessage.warning('请填写目录编码和名称')
    return
  }
  catForm.saving = true
  try {
    await standardsApi.createCodeSetCategory({
      parentId: catForm.parentId,
      code: catForm.code,
      name: catForm.name,
      sortOrder: catForm.sortOrder,
    })
    ElMessage.success('码表目录已创建')
    catDialogVisible.value = false
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    catForm.saving = false
  }
}

async function handleDeleteCategory(node: CatTreeNode) {
  try {
    await ElMessageBox.confirm(`确认删除码表目录「${node.label}」？`, '删除目录', { type: 'warning' })
  } catch {
    return
  }
  try {
    await standardsApi.deleteCodeSetCategory(node.id)
    ElMessage.success('目录已删除')
    if (selectedCategory.value === node.id) selectedCategory.value = 'ALL'
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

onMounted(load)
</script>

<template>
  <div v-if="mode === 'list'" class="cs-workspace" v-loading="loading">
    <aside class="cat-sidebar">
      <div class="cat-head">
        <span>码表分类目录</span>
        <el-button
          v-if="perms.canManageStandards.value"
          link
          type="primary"
          size="small"
          :icon="FolderAdd"
          @click="openCreateCategory"
        >
          新建
        </el-button>
      </div>

      <div
        class="cat-special-item"
        :class="{ active: selectedCategory === 'ALL' }"
        @click="selectedCategory = 'ALL'"
      >
        <span>全部码表</span>
        <span class="cat-badge">{{ rows.length }}</span>
      </div>
      <div
        v-if="unassignedCount > 0"
        class="cat-special-item"
        :class="{ active: selectedCategory === 'UNASSIGNED' }"
        @click="selectedCategory = 'UNASSIGNED'"
      >
        <span>未分类码表</span>
        <span class="cat-badge">{{ unassignedCount }}</span>
      </div>

      <el-divider style="margin: 8px 0" />

      <el-tree
        :data="categoryTree"
        node-key="id"
        default-expand-all
        :expand-on-click-node="false"
        :current-node-key="typeof selectedCategory === 'number' ? selectedCategory : undefined"
        highlight-current
        @node-click="(n: CatTreeNode) => (selectedCategory = n.id)"
      >
        <template #default="{ data }">
          <div class="tree-row">
            <span class="tree-label">
              <el-icon style="margin-right: 4px; color: #1677ff"><Folder /></el-icon>
              {{ data.label }}
            </span>
            <span class="tree-right">
              <span class="cat-badge">{{ countInCategory(data.id) }}</span>
              <el-button
                v-if="perms.canManageStandards.value"
                link
                type="danger"
                size="small"
                :icon="Delete"
                class="del-cat-btn"
                @click.stop="handleDeleteCategory(data)"
              />
            </span>
          </div>
        </template>
      </el-tree>
    </aside>

    <el-card shadow="never" class="cs-main-panel">
      <PageHeader :title="currentCategoryTitle" description="租户级码表目录树与不可变枚举值域管理，点击码表名称进入全页详情">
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
          <el-button type="primary" :icon="Plus" @click="openCreate">新建码表</el-button>
        </template>
      </PageHeader>

      <div style="margin-bottom: 12px">
        <el-input
          v-model="keyword"
          placeholder="搜索码表编码或名称"
          :prefix-icon="Search"
          clearable
          style="width: 260px"
        />
      </div>

      <el-table :data="filteredRows" @selection-change="(val: CodeSetSummary[]) => (selectedRows = val)">
        <el-table-column v-if="perms.canManageStandards.value" type="selection" width="46" />
        <el-table-column prop="code" label="码表编码" width="180">
          <template #default="{ row }">
            <el-button link type="primary" style="padding: 0" @click="openDetail(row)">
              <code>{{ row.code }}</code>
            </el-button>
          </template>
        </el-table-column>
        <el-table-column prop="name" label="码表名称" min-width="180">
          <template #default="{ row }">
            <el-button link type="primary" style="padding: 0" @click="openDetail(row)">
              {{ row.name }}
            </el-button>
          </template>
        </el-table-column>
        <el-table-column label="所属分类目录" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">
            {{ row.categoryId ? (categoryPathMap.get(row.categoryId) || `#${row.categoryId}`) : '未分类' }}
          </template>
        </el-table-column>
        <el-table-column label="已发布版本" width="110">
          <template #default="{ row }">
            <el-tag v-if="row.latestVersion > 0" type="success" effect="light">v{{ row.latestVersion }}</el-tag>
            <el-tag v-else type="info" effect="light">未发布</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="status" label="状态" width="96">
          <template #default="{ row }">
            <el-tag :type="row.status === 'ACTIVE' ? 'success' : 'info'" effect="light">
              {{ row.status === 'ACTIVE' ? '启用' : row.status }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="230" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row)">详情</el-button>
            <template v-if="perms.canManageStandards.value">
              <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
              <el-button link type="success" @click="publish(row)">发布</el-button>
            </template>
            <el-button link @click="openDetail(row, 'versions')">版本</el-button>
          </template>
        </el-table-column>
      </el-table>

      <el-dialog v-model="catDialogVisible" title="新建码表分类目录" width="440px" :close-on-click-modal="false" destroy-on-close>
        <el-form label-width="88px">
          <el-form-item label="上级目录">
            <el-tree-select
              v-model="catForm.parentId"
              :data="categoryTree"
              :props="{ value: 'id', label: 'label', children: 'children' }"
              check-strictly
              clearable
              placeholder="不选则作为顶级目录"
              style="width: 100%"
            />
          </el-form-item>
          <el-form-item label="目录编码" required>
            <el-input v-model="catForm.code" placeholder="如：BIZ_FINANCE" />
          </el-form-item>
          <el-form-item label="目录名称" required>
            <el-input v-model="catForm.name" placeholder="如：财务与结算码表" />
          </el-form-item>
          <el-form-item label="排序权重">
            <el-input-number v-model="catForm.sortOrder" :min="1" :max="999" />
          </el-form-item>
        </el-form>
        <template #footer>
          <el-button @click="catDialogVisible = false">取消</el-button>
          <el-button type="primary" :loading="catForm.saving" @click="submitCategory">创建</el-button>
        </template>
      </el-dialog>

      <el-dialog v-model="batchResultDialog.visible" title="码表批量发布结果" width="620px" destroy-on-close>
        <template v-if="batchResultDialog.result">
          <div style="display: flex; gap: 8px; margin-bottom: 12px">
            <el-tag type="info">共处理 {{ batchResultDialog.result.totalRequested }}</el-tag>
            <el-tag type="success">成功 {{ batchResultDialog.result.succeededCount }}</el-tag>
            <el-tag type="warning">跳过 {{ batchResultDialog.result.skippedCount }}</el-tag>
            <el-tag type="danger">失败 {{ batchResultDialog.result.failedCount }}</el-tag>
          </div>
          <el-table :data="batchResultDialog.result.items" size="small" border max-height="320">
            <el-table-column prop="code" label="码表编码" width="150" />
            <el-table-column prop="name" label="码表名称" width="140" />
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
        title="批量导入码表（Excel）"
        description="每行填写一条枚举项，相同「码表编码」自动归组为一个码表。若某码表内存在非法行或重复枚举值编码，该码表整组跳过以保证枚举完整性。"
        conflict-label="同码表编码处理"
        show-auto-publish
        :download-template="standardsApi.downloadCodeSetTemplate"
        :do-import="(file, strategy, autoPub) => standardsApi.importCodeSets(file, strategy, autoPub)"
        @imported="load"
      />
    </el-card>
  </div>

  <el-card v-else shadow="never">
    <PageHeader :title="editingId ? '编辑码表草稿' : '新建码表'">
      <el-button :icon="ArrowLeft" @click="mode = 'list'">返回列表</el-button>
    </PageHeader>
    <el-form :model="form" label-width="96px" style="max-width: 720px">
      <el-form-item label="所属目录">
        <el-tree-select
          v-model="form.categoryId"
          :data="categoryTree"
          :props="{ value: 'id', label: 'label', children: 'children' }"
          check-strictly
          clearable
          placeholder="选择码表所属分类目录（可选）"
          style="width: 100%"
        />
      </el-form-item>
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
          <div v-for="(it, idx) in form.items" :key="idx" style="display: flex; gap: 8px; margin-bottom: 8px">
            <el-input v-model="it.itemCode" placeholder="编码" style="width: 150px" />
            <el-input v-model="it.itemLabel" placeholder="含义" style="flex: 1" />
            <el-input-number v-model="it.sortOrder" :min="1" style="width: 100px" />
            <el-button link type="danger" @click="form.items.splice(idx, 1)">删除</el-button>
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
.cs-workspace {
  display: flex;
  gap: 14px;
  align-items: flex-start;
}

.cat-sidebar {
  flex: none;
  width: 248px;
  background: #fff;
  border: 1px solid var(--el-border-color-light);
  border-radius: 8px;
  padding: 12px;
}

.cat-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  margin-bottom: 10px;
}

.cat-special-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 6px 10px;
  border-radius: 6px;
  font-size: 13px;
  cursor: pointer;
  color: var(--el-text-color-regular);
}

.cat-special-item:hover {
  background: #f5f7fa;
}

.cat-special-item.active {
  background: #eff6ff;
  color: #1677ff;
  font-weight: 600;
}

.cat-badge {
  font-size: 11px;
  padding: 0 6px;
  border-radius: 10px;
  background: #f0f2f5;
  color: var(--el-text-color-secondary);
}

.tree-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  padding-right: 4px;
  font-size: 13px;
}

.tree-label {
  display: inline-flex;
  align-items: center;
  overflow: hidden;
  text-overflow: ellipsis;
}

.tree-right {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.del-cat-btn {
  opacity: 0;
  padding: 0 2px;
}

.tree-row:hover .del-cat-btn {
  opacity: 1;
}

.cs-main-panel {
  flex: 1;
  min-width: 0;
}
</style>
