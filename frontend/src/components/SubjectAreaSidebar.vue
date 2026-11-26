<script setup lang="ts">
import { Folder, FolderOpened, Search, Setting } from '@element-plus/icons-vue'
import type { ElTree } from 'element-plus'
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import type { SubjectAreaView } from '../api/modeling'

export type DomainSelection = 'ALL' | 'UNASSIGNED' | number

interface SubjectAreaNode extends SubjectAreaView {
  children: SubjectAreaNode[]
}

const props = defineProps<{
  modelValue: DomainSelection
  subjectAreas: SubjectAreaView[]
  allLabel: string
  totalCount: number
  unassignedCount: number
  countForDomain: (domainId: number) => number
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', val: DomainSelection): void
}>()

const router = useRouter()
const treeRef = ref<InstanceType<typeof ElTree>>()
const domainKeyword = ref('')

watch(
  () => props.modelValue,
  (val) => {
    treeRef.value?.setCurrentKey(typeof val === 'number' ? val : undefined)
  }
)

const subjectAreaTree = computed<SubjectAreaNode[]>(() => {
  const map = new Map<number, SubjectAreaNode>()
  props.subjectAreas.forEach((s) => map.set(s.id, { ...s, children: [] }))
  const roots: SubjectAreaNode[] = []
  map.forEach((node) => {
    if (node.parentId && map.has(node.parentId)) {
      map.get(node.parentId)!.children.push(node)
    } else {
      roots.push(node)
    }
  })

  const kw = domainKeyword.value.trim().toLowerCase()
  if (!kw) return roots

  const filterNodes = (nodes: SubjectAreaNode[]): SubjectAreaNode[] => {
    const out: SubjectAreaNode[] = []
    for (const n of nodes) {
      const matchedChildren = filterNodes(n.children)
      const selfMatch = n.name.toLowerCase().includes(kw) || n.code.toLowerCase().includes(kw)
      if (selfMatch || matchedChildren.length > 0) {
        out.push({ ...n, children: matchedChildren })
      }
    }
    return out
  }
  return filterNodes(roots)
})

function onSelectDomainNode(node: SubjectAreaNode) {
  emit('update:modelValue', node.id)
}
</script>

<template>
  <aside class="domain-panel">
    <div class="domain-panel-sticky">
      <div class="domain-panel-head">
        <span class="domain-panel-title">主题域目录</span>
        <el-button link type="primary" size="small" :icon="Setting" @click="router.push('/modeling/subject-areas')">
          管理
        </el-button>
      </div>

      <el-input
        v-model="domainKeyword"
        size="small"
        placeholder="搜索主题域..."
        :prefix-icon="Search"
        clearable
        class="domain-search"
      />

      <div class="domain-quick-list">
        <div
          class="domain-quick-item"
          :class="{ active: modelValue === 'ALL' }"
          @click="emit('update:modelValue', 'ALL')"
        >
          <span class="node-label">{{ allLabel }}</span>
          <span class="node-count">{{ totalCount }}</span>
        </div>
        <div
          class="domain-quick-item"
          :class="{ active: modelValue === 'UNASSIGNED' }"
          @click="emit('update:modelValue', 'UNASSIGNED')"
        >
          <span class="node-label">未归属域</span>
          <span class="node-count">{{ unassignedCount }}</span>
        </div>
      </div>

      <div class="domain-tree-wrap">
        <el-tree
          ref="treeRef"
          :data="subjectAreaTree"
          node-key="id"
          default-expand-all
          :expand-on-click-node="false"
          :current-node-key="typeof modelValue === 'number' ? modelValue : undefined"
          highlight-current
          @node-click="onSelectDomainNode"
        >
          <template #default="{ data, node }">
            <div class="tree-node-row" :class="{ 'is-selected': modelValue === data.id }">
              <span class="tree-node-left">
                <el-icon class="folder-ico">
                  <component :is="node.expanded && data.children.length ? FolderOpened : Folder" />
                </el-icon>
                <span class="tree-node-name" :title="`${data.name} (${data.code})`">{{ data.name }}</span>
              </span>
              <span class="node-count">{{ countForDomain(data.id) }}</span>
            </div>
          </template>
        </el-tree>
      </div>

      <div class="domain-panel-foot">
        共 {{ subjectAreas.length }} 个主题域
      </div>
    </div>
  </aside>
</template>

<style scoped>
.domain-panel {
  flex: none;
  width: 248px;
  background: #ffffff;
  border: 1px solid #edf0f5;
  border-radius: 8px;
  display: flex;
  flex-direction: column;
}

.domain-panel-sticky {
  position: sticky;
  top: 0;
  display: flex;
  flex-direction: column;
  height: calc(100vh - var(--app-header-height) - 34px);
  max-height: 100%;
  padding: 14px 12px 10px;
  box-sizing: border-box;
}

.domain-panel-head {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 4px 10px;
}

.domain-panel-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.domain-search {
  flex: none;
  margin-bottom: 10px;
}

.domain-quick-list {
  flex: none;
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding-bottom: 8px;
  margin-bottom: 8px;
  border-bottom: 1px solid #edf0f5;
}

.domain-quick-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 7px 10px;
  border-radius: 6px;
  font-size: 13px;
  color: var(--el-text-color-primary);
  cursor: pointer;
  transition: background 0.15s, color 0.15s;
}

.domain-quick-item:hover {
  background: #f5f7fa;
}

.domain-quick-item.active {
  background: #e6f4ff;
  color: #1677ff;
  font-weight: 600;
}

.domain-tree-wrap {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding-right: 2px;
}

.domain-tree-wrap :deep(.el-tree-node__content) {
  height: 34px;
  border-radius: 6px;
  padding-right: 8px;
}

.domain-tree-wrap :deep(.el-tree--highlight-current .el-tree-node.is-current > .el-tree-node__content) {
  background: #e6f4ff;
  color: #1677ff;
  font-weight: 600;
}

.tree-node-row {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  font-size: 13px;
}

.tree-node-left {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.folder-ico {
  flex: none;
  color: #64748b;
}

.tree-node-row.is-selected .folder-ico {
  color: #1677ff;
}

.tree-node-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.node-count {
  flex: none;
  font-size: 11px;
  padding: 0 6px;
  line-height: 18px;
  border-radius: 9px;
  background: #f1f5f9;
  color: #64748b;
}

.domain-quick-item.active .node-count,
.tree-node-row.is-selected .node-count {
  background: #bae0ff;
  color: #0958d9;
}

.domain-panel-foot {
  flex: none;
  margin-top: 8px;
  padding: 8px 6px 0;
  border-top: 1px solid #f1f5f9;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
</style>
