<script setup lang="ts">
import { Check, Close, Link, Search } from '@element-plus/icons-vue'
import { computed, ref, watch } from 'vue'
import type { SubjectAreaView } from '../api/modeling'
import type { Classification, DataElementSummary } from '../api/standards'
import type { DomainSelection } from '../utils/categoryTree'
import DomainTreeSidebar from './DomainTreeSidebar.vue'

const props = withDefaults(
  defineProps<{
    modelValue: boolean
    dataElements: DataElementSummary[]
    subjectAreas: SubjectAreaView[]
    classifications: Classification[]
    currentDataElementId: number | null
    currentDataElementVersion?: number | null
    preferredSubjectAreaId?: number | null
    columnHint?: { colName?: string; cnName?: string; index?: number } | null
  }>(),
  {
    currentDataElementVersion: null,
    preferredSubjectAreaId: null,
    columnHint: null,
  }
)

const emit = defineEmits<{
  (e: 'update:modelValue', val: boolean): void
  (e: 'select', de: DataElementSummary): void
  (e: 'unbind'): void
}>()

const logicalTypes = ['STRING', 'TEXT', 'INT', 'BIGINT', 'DECIMAL', 'DOUBLE', 'BOOLEAN', 'DATE', 'DATETIME', 'TIMESTAMP', 'JSON']

const selectedDomain = ref<DomainSelection>('ALL')
const keyword = ref('')
const selectedType = ref('')
const selectedId = ref<number | null>(null)
const page = ref(1)
const pageSize = ref(10)

const activePublishedElements = computed(() =>
  props.dataElements.filter((de) => de.latestVersion > 0 && de.status !== 'DEPRECATED')
)

const currentBoundElement = computed(() => {
  if (!props.currentDataElementId) return null
  return props.dataElements.find((de) => de.id === props.currentDataElementId) ?? null
})

const classificationMap = computed(() => {
  const m = new Map<number, Classification>()
  for (const c of props.classifications) m.set(c.id, c)
  return m
})

const subjectAreaMap = computed(() => {
  const m = new Map<number, SubjectAreaView>()
  for (const sa of props.subjectAreas) m.set(sa.id, sa)
  return m
})

const subjectAreaPathMap = computed(() => {
  const paths = new Map<number, string>()
  for (const sa of props.subjectAreas) {
    const parts: string[] = []
    const visited = new Set<number>()
    let cur: SubjectAreaView | undefined = sa
    while (cur && !visited.has(cur.id)) {
      visited.add(cur.id)
      parts.unshift(cur.name)
      cur = cur.parentId ? subjectAreaMap.value.get(cur.parentId) : undefined
    }
    paths.set(sa.id, parts.join(' / '))
  }
  return paths
})

function subjectAreaLabel(id: number | null): string {
  if (!id) return '未归属域'
  return subjectAreaPathMap.value.get(id) ?? `#${id}`
}

function collectDescendantIds(rootId: number): Set<number> {
  const childrenByParent = new Map<number, number[]>()
  for (const sa of props.subjectAreas) {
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

const searchFilteredElements = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  const tp = selectedType.value
  return activePublishedElements.value.filter((de) => {
    if (tp && (de.logicalType ?? '').toUpperCase() !== tp) return false
    if (
      kw &&
      !de.cnName.toLowerCase().includes(kw) &&
      !de.enName.toLowerCase().includes(kw) &&
      !de.code.toLowerCase().includes(kw)
    ) {
      return false
    }
    return true
  })
})

const unassignedCount = computed(() => searchFilteredElements.value.filter((de) => de.subjectAreaId === null).length)

function countForDomain(domainId: number): number {
  const allowed = collectDescendantIds(domainId)
  return searchFilteredElements.value.filter((de) => de.subjectAreaId != null && allowed.has(de.subjectAreaId)).length
}

const filteredElements = computed(() => {
  if (selectedDomain.value === 'ALL') return searchFilteredElements.value
  if (selectedDomain.value === 'UNASSIGNED') {
    return searchFilteredElements.value.filter((de) => de.subjectAreaId === null)
  }
  const allowed = collectDescendantIds(selectedDomain.value)
  return searchFilteredElements.value.filter((de) => de.subjectAreaId != null && allowed.has(de.subjectAreaId))
})

const pagedElements = computed(() => {
  const start = (page.value - 1) * pageSize.value
  return filteredElements.value.slice(start, start + pageSize.value)
})

const selectedElement = computed(() => {
  if (!selectedId.value) return null
  return activePublishedElements.value.find((de) => de.id === selectedId.value) ?? null
})

const preferredDomainName = computed(() => {
  if (!props.preferredSubjectAreaId) return ''
  return subjectAreaMap.value.get(props.preferredSubjectAreaId)?.name ?? ''
})

const quickSearchText = computed(() => {
  const cn = props.columnHint?.cnName?.trim()
  if (cn) return cn
  const en = props.columnHint?.colName?.trim()
  if (en) return en
  return ''
})

const columnContextText = computed(() => {
  const colName = props.columnHint?.colName?.trim()
  const cnName = props.columnHint?.cnName?.trim()
  if (colName && cnName) return `${colName}（${cnName}）`
  if (colName) return colName
  if (cnName) return cnName
  if (props.columnHint?.index != null) return `第 ${props.columnHint.index + 1} 行字段`
  return '当前字段'
})

function formatType(de: DataElementSummary): string {
  const t = (de.logicalType || '').toUpperCase()
  if (!t) return '-'
  if (t === 'DECIMAL') {
    if (de.lengthVal != null && de.scaleVal != null) return `DECIMAL(${de.lengthVal}, ${de.scaleVal})`
    if (de.lengthVal != null) return `DECIMAL(${de.lengthVal})`
    return 'DECIMAL'
  }
  if (de.lengthVal != null && ['STRING', 'DATETIME', 'TIMESTAMP'].includes(t)) {
    return `${t}(${de.lengthVal})`
  }
  return t
}

function securityLevelTagType(level: number): 'info' | 'primary' | 'warning' | 'danger' {
  if (level >= 4) return 'danger'
  if (level === 3) return 'warning'
  if (level === 2) return 'primary'
  return 'info'
}

function togglePreferredDomain() {
  if (!props.preferredSubjectAreaId) return
  selectedDomain.value = selectedDomain.value === props.preferredSubjectAreaId ? 'ALL' : props.preferredSubjectAreaId
}

function handleRowClick(row: DataElementSummary) {
  selectedId.value = row.id
}

function confirmPick(de: DataElementSummary) {
  emit('select', de)
  emit('update:modelValue', false)
}

function handleConfirm() {
  if (!selectedElement.value) return
  confirmPick(selectedElement.value)
}

function handleUnbind() {
  emit('unbind')
  emit('update:modelValue', false)
}

function close() {
  emit('update:modelValue', false)
}

watch([selectedDomain, keyword, selectedType, pageSize], () => {
  page.value = 1
})

watch(
  () => props.modelValue,
  (open) => {
    if (!open) return
    selectedDomain.value = 'ALL'
    keyword.value = ''
    selectedType.value = ''
    page.value = 1
    const existing = props.currentDataElementId
      ? activePublishedElements.value.find((de) => de.id === props.currentDataElementId) ?? null
      : null
    selectedId.value = existing ? existing.id : null
    if (existing) {
      const idx = filteredElements.value.findIndex((de) => de.id === existing.id)
      if (idx >= 0) {
        page.value = Math.floor(idx / pageSize.value) + 1
      }
    }
  }
)
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    width="1060px"
    top="5vh"
    destroy-on-close
    append-to-body
    class="de-picker-dialog"
    @update:model-value="(val: boolean) => emit('update:modelValue', val)"
  >
    <template #header>
      <div class="picker-header">
        <div class="picker-header-main">
          <span class="picker-title">选择数据元</span>
          <el-tag size="small" effect="plain" type="info">
            目标字段：{{ columnContextText }}
          </el-tag>
          <el-tag
            v-if="currentBoundElement"
            size="small"
            :type="currentBoundElement.status === 'DEPRECATED' ? 'warning' : 'primary'"
            effect="light"
          >
            当前已绑定：{{ currentBoundElement.cnName }} (v{{ currentDataElementVersion ?? currentBoundElement.latestVersion }})
            <template v-if="currentBoundElement.status === 'DEPRECATED'"> · 已废弃</template>
          </el-tag>
        </div>
        <div class="picker-subtitle">
          仅展示租户内已发布且有效的标准数据元，绑定后字段将自动继承英文名、中文名、物理类型与长度约束
        </div>
      </div>
    </template>

    <div class="picker-body">
      <div class="picker-sidebar">
        <DomainTreeSidebar
          v-model="selectedDomain"
          :items="subjectAreas"
          title="主题域筛选"
          all-label="全部已发布数据元"
          :all-count="searchFilteredElements.length"
          :unassigned-count="unassignedCount"
          :count-for="countForDomain"
          search-placeholder="搜索主题域..."
          :footer-text="`共 ${activePublishedElements.length} 个可选数据元`"
        />
      </div>

      <div class="picker-main">
        <div class="picker-toolbar">
          <el-input
            v-model="keyword"
            placeholder="搜索中文名 / 英文名 / 编码..."
            :prefix-icon="Search"
            clearable
            size="small"
            style="width: 260px"
          />
          <el-select v-model="selectedType" clearable placeholder="全部逻辑类型" size="small" style="width: 140px">
            <el-option v-for="t in logicalTypes" :key="t" :label="t" :value="t" />
          </el-select>
          <el-button
            v-if="preferredSubjectAreaId && preferredDomainName"
            size="small"
            :type="selectedDomain === preferredSubjectAreaId ? 'primary' : 'default'"
            :plain="selectedDomain === preferredSubjectAreaId"
            @click="togglePreferredDomain"
          >
            当前表域：{{ preferredDomainName }}
          </el-button>
          <el-button
            v-if="quickSearchText && keyword.trim() !== quickSearchText"
            size="small"
            link
            type="primary"
            @click="keyword = quickSearchText"
          >
            按「{{ quickSearchText }}」搜索
          </el-button>
        </div>

        <el-table
          :data="pagedElements"
          height="390"
          row-key="id"
          highlight-current-row
          :current-row-key="selectedId ?? undefined"
          class="picker-table"
          @row-click="handleRowClick"
          @row-dblclick="(row: DataElementSummary) => confirmPick(row)"
        >
          <el-table-column width="42" align="center">
            <template #default="{ row }">
              <span class="radio-dot" :class="{ checked: selectedId === row.id }">
                <span v-if="selectedId === row.id" class="radio-dot-inner" />
              </span>
            </template>
          </el-table-column>

          <el-table-column label="中文名 / 编码" min-width="180">
            <template #default="{ row }">
              <div class="de-name-cell">
                <div class="de-name-row">
                  <span class="de-cn-name">{{ row.cnName }}</span>
                  <el-tag
                    v-if="row.id === currentDataElementId"
                    size="small"
                    type="success"
                    effect="light"
                  >
                    当前绑定
                  </el-tag>
                </div>
                <code class="de-code-sub">{{ row.code }}</code>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="英文名" min-width="150">
            <template #default="{ row }">
              <code class="en-code">{{ row.enName }}</code>
            </template>
          </el-table-column>

          <el-table-column label="逻辑类型" width="142">
            <template #default="{ row }">
              <div class="type-cell">
                <span class="type-pill">{{ formatType(row) }}</span>
                <span v-if="row.nullableDefault === false" class="notnull-hint">非空</span>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="所属主题域" min-width="125" show-overflow-tooltip>
            <template #default="{ row }">
              <span class="domain-text">{{ subjectAreaLabel(row.subjectAreaId) }}</span>
            </template>
          </el-table-column>

          <el-table-column label="安全分类" width="98">
            <template #default="{ row }">
              <template v-if="row.currentClassificationId && classificationMap.get(row.currentClassificationId)">
                <el-tooltip
                  :content="classificationMap.get(row.currentClassificationId)!.name"
                  placement="top"
                >
                  <el-tag
                    size="small"
                    effect="light"
                    :type="securityLevelTagType(classificationMap.get(row.currentClassificationId)!.securityLevel)"
                  >
                    L{{ classificationMap.get(row.currentClassificationId)!.securityLevel }}
                    {{ classificationMap.get(row.currentClassificationId)!.name }}
                  </el-tag>
                </el-tooltip>
              </template>
              <span v-else class="muted-dash">-</span>
            </template>
          </el-table-column>

          <el-table-column label="版本" width="66" align="center">
            <template #default="{ row }">
              <el-tag size="small" effect="plain">v{{ row.latestVersion }}</el-tag>
            </template>
          </el-table-column>

          <el-table-column label="操作" width="68" fixed="right" align="center">
            <template #default="{ row }">
              <el-button link type="primary" size="small" @click.stop="confirmPick(row)">
                选择
              </el-button>
            </template>
          </el-table-column>

          <template #empty>
            <el-empty
              :image-size="64"
              :description="
                activePublishedElements.length === 0
                  ? '暂无已发布的数据元，请先前往「数据标准 → 数据元」发布'
                  : '未找到匹配的数据元，请尝试切换主题域或调整搜索词'
              "
            />
          </template>
        </el-table>

        <div class="picker-pagination">
          <span class="picker-tip">提示：点击行选中，双击或点右侧「选择」可立即绑定</span>
          <el-pagination
            v-model:current-page="page"
            v-model:page-size="pageSize"
            background
            small
            layout="total, sizes, prev, pager, next"
            :page-sizes="[10, 20, 50]"
            :total="filteredElements.length"
          />
        </div>
      </div>
    </div>

    <template #footer>
      <div class="picker-footer">
        <div class="picker-selected-preview">
          <template v-if="selectedElement">
            <el-icon class="preview-ico"><Link /></el-icon>
            <span class="preview-label">已选：</span>
            <strong class="preview-name">{{ selectedElement.cnName }}</strong>
            <code class="preview-code">{{ selectedElement.enName }}</code>
            <span class="type-pill">{{ formatType(selectedElement) }}</span>
            <el-tag size="small" effect="plain">v{{ selectedElement.latestVersion }}</el-tag>
          </template>
          <span v-else class="preview-empty">请从上方列表中选择一个已发布的数据元</span>
        </div>
        <div class="picker-footer-actions">
          <el-button v-if="currentDataElementId" type="danger" plain :icon="Close" @click="handleUnbind">
            解除绑定
          </el-button>
          <el-button @click="close">取消</el-button>
          <el-button type="primary" :icon="Check" :disabled="!selectedElement" @click="handleConfirm">
            确认绑定
          </el-button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.picker-header {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.picker-header-main {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.picker-title {
  font-size: 16px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.picker-subtitle {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.picker-body {
  display: flex;
  gap: 14px;
  height: 472px;
}

.picker-sidebar {
  flex: none;
  height: 100%;
}

.picker-sidebar :deep(.domain-panel) {
  width: 224px;
  height: 100%;
}

.picker-sidebar :deep(.domain-panel-sticky) {
  position: static;
  height: 100%;
}

.picker-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.picker-toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.picker-table {
  flex: 1;
  border: 1px solid #edf0f5;
  border-radius: 6px;
  overflow: hidden;
}

.picker-table :deep(.el-table__row) {
  cursor: pointer;
}

.radio-dot {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 15px;
  height: 15px;
  border-radius: 50%;
  border: 1.5px solid #cbd5e1;
  background: #ffffff;
  transition: all 0.15s;
}

.radio-dot.checked {
  border-color: #1677ff;
}

.radio-dot-inner {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #1677ff;
}

.de-name-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.de-name-row {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.de-cn-name {
  font-weight: 500;
  color: var(--el-text-color-primary);
}

.de-code-sub {
  font-size: 11px;
  color: var(--el-text-color-secondary);
}

.en-code {
  font-size: 12px;
  color: #334155;
}

.type-cell {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  flex-wrap: wrap;
}

.type-pill {
  display: inline-block;
  padding: 1px 6px;
  border-radius: 4px;
  background: #f1f5f9;
  color: #334155;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 11px;
}

.notnull-hint {
  font-size: 11px;
  color: #d97706;
}

.domain-text {
  font-size: 12px;
  color: var(--el-text-color-regular);
}

.muted-dash {
  color: var(--el-text-color-placeholder);
}

.picker-pagination {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.picker-tip {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.picker-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.picker-selected-preview {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  flex-wrap: wrap;
  font-size: 13px;
}

.preview-ico {
  color: #1677ff;
}

.preview-label {
  color: var(--el-text-color-secondary);
}

.preview-name {
  color: var(--el-text-color-primary);
}

.preview-code {
  font-size: 12px;
  color: #475569;
}

.preview-empty {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.picker-footer-actions {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}
</style>
