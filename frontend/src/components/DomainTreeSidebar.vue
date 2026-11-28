<script setup lang="ts">
import { Folder, FolderOpened, Search } from '@element-plus/icons-vue'
import type { ElTree } from 'element-plus'
import { computed, ref, watch } from 'vue'
import { buildTree, filterTree, type DomainSelection, type TreeSource, type TreeNode } from '../utils/categoryTree'

const props = withDefaults(
  defineProps<{
    modelValue: DomainSelection
    items: TreeSource[]
    title: string
    allLabel: string
    allCount: number
    showUnassigned?: boolean
    unassignedLabel?: string
    unassignedCount?: number
    countFor: (id: number) => number
    searchPlaceholder?: string
    footerText?: string
  }>(),
  {
    showUnassigned: true,
    unassignedLabel: '未归属域',
    unassignedCount: 0,
    searchPlaceholder: '搜索...',
    footerText: '',
  }
)

const emit = defineEmits<{
  (e: 'update:modelValue', val: DomainSelection): void
}>()

const treeRef = ref<InstanceType<typeof ElTree>>()
const keyword = ref('')

const tree = computed(() =>
  filterTree(buildTree(props.items), keyword.value, typeof props.modelValue === 'number' ? props.modelValue : undefined)
)

watch(
  () => props.modelValue,
  (val) => {
    treeRef.value?.setCurrentKey(typeof val === 'number' ? val : undefined)
  }
)

function select(id: number) {
  emit('update:modelValue', id)
}
</script>

<template>
  <aside class="domain-panel">
    <div class="domain-panel-sticky">
      <div class="domain-panel-head">
        <span class="domain-panel-title">{{ title }}</span>
        <slot name="head-actions" />
      </div>

      <el-input
        v-model="keyword"
        size="small"
        :placeholder="searchPlaceholder"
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
          <span class="node-count">{{ allCount }}</span>
        </div>
        <div
          v-if="showUnassigned"
          class="domain-quick-item"
          :class="{ active: modelValue === 'UNASSIGNED' }"
          @click="emit('update:modelValue', 'UNASSIGNED')"
        >
          <span class="node-label">{{ unassignedLabel }}</span>
          <span class="node-count">{{ unassignedCount }}</span>
        </div>
      </div>

      <div class="domain-tree-wrap">
        <el-tree
          ref="treeRef"
          :data="tree"
          node-key="id"
          default-expand-all
          :expand-on-click-node="false"
          :current-node-key="typeof modelValue === 'number' ? modelValue : undefined"
          highlight-current
          @node-click="(node: TreeNode<TreeSource>) => select(node.id)"
        >
          <template #default="{ data, node }">
            <div class="tree-node-row" :class="{ 'is-selected': modelValue === data.id }">
              <span class="tree-node-left">
                <el-icon class="folder-ico">
                  <component :is="node.expanded && data.children.length ? FolderOpened : Folder" />
                </el-icon>
                <span class="tree-node-name" :title="`${data.name} (${data.code})`">{{ data.name }}</span>
              </span>
              <span class="tree-node-right">
                <span v-if="$slots['node-actions']" class="tree-node-actions">
                  <slot name="node-actions" :data="data" />
                </span>
                <span class="node-count">{{ countFor(data.id) }}</span>
              </span>
            </div>
          </template>
        </el-tree>
      </div>

      <div v-if="footerText" class="domain-panel-foot">{{ footerText }}</div>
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

.tree-node-right {
  flex: none;
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.tree-node-actions {
  display: inline-flex;
  align-items: center;
  opacity: 0;
  transition: opacity 0.15s;
}

.tree-node-row:hover .tree-node-actions {
  opacity: 1;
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
