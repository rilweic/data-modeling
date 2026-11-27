<script setup lang="ts">
import { Delete, Edit, Plus } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { computed, reactive, ref, watch } from 'vue'
import {
  modelingApi,
  type ModelTableSummary,
  type TableRelationView,
} from '../api/modeling'

const props = defineProps<{
  scopedTables: ModelTableSummary[]
  allTables: ModelTableSummary[]
  relations: TableRelationView[]
}>()

const emit = defineEmits<{
  (e: 'refresh'): void
  (e: 'edit-table', table: ModelTableSummary): void
}>()

const drawerVisible = ref(false)
const positions = reactive<Record<number, { x: number; y: number }>>({})
const dragging = ref<{ id: number; dx: number; dy: number } | null>(null)

const form = reactive({
  saving: false,
  sourceTableId: null as number | null,
  sourceColName: '',
  targetTableId: null as number | null,
  targetColName: '',
  relationType: 'N_TO_1',
})

const scopedIdSet = computed(() => new Set(props.scopedTables.map((t) => t.id)))

const relevantRelations = computed(() =>
  props.relations.filter((r) => scopedIdSet.value.has(r.sourceTableId) || scopedIdSet.value.has(r.targetTableId))
)

const displayTables = computed(() => {
  const byId = new Map<number, ModelTableSummary & { isExternal?: boolean }>()
  for (const t of props.scopedTables) {
    byId.set(t.id, { ...t, isExternal: false })
  }
  const allById = new Map(props.allTables.map((t) => [t.id, t]))
  for (const r of relevantRelations.value) {
    if (!byId.has(r.sourceTableId) && allById.has(r.sourceTableId)) {
      byId.set(r.sourceTableId, { ...allById.get(r.sourceTableId)!, isExternal: true })
    }
    if (!byId.has(r.targetTableId) && allById.has(r.targetTableId)) {
      byId.set(r.targetTableId, { ...allById.get(r.targetTableId)!, isExternal: true })
    }
  }
  return Array.from(byId.values())
})

function layoutNodes() {
  const facts = displayTables.value.filter((t) => t.tableType !== 'DIM')
  const dims = displayTables.value.filter((t) => t.tableType === 'DIM')

  facts.forEach((t, idx) => {
    positions[t.id] = { x: 40 + (idx % 2) * 290, y: 32 + Math.floor(idx / 2) * 150 }
  })
  const dimStartX = facts.length > 1 ? 640 : 380
  dims.forEach((t, idx) => {
    positions[t.id] = { x: dimStartX, y: 32 + idx * 150 }
  })
}

watch(
  () => displayTables.value.map((t) => t.id).join(','),
  () => layoutNodes(),
  { immediate: true }
)

function startDrag(id: number, e: MouseEvent) {
  const target = e.target as HTMLElement | null
  if (target && target.closest('button')) return
  const pos = positions[id] || { x: 40, y: 32 }
  dragging.value = { id, dx: e.clientX - pos.x, dy: e.clientY - pos.y }
}

function onMove(e: MouseEvent) {
  if (!dragging.value) return
  positions[dragging.value.id] = {
    x: Math.max(12, e.clientX - dragging.value.dx),
    y: Math.max(12, e.clientY - dragging.value.dy),
  }
}

function stopDrag() {
  dragging.value = null
}

const edges = computed(() =>
  relevantRelations.value
    .map((r) => {
      const s = positions[r.sourceTableId]
      const t = positions[r.targetTableId]
      if (!s || !t) return null
      const rightToLeft = s.x > t.x + 220
      const x1 = rightToLeft ? s.x : s.x + 232
      const y1 = s.y + 46
      const x2 = rightToLeft ? t.x + 232 : t.x
      const y2 = t.y + 46
      const cx = (x1 + x2) / 2
      return {
        ...r,
        path: `M ${x1} ${y1} C ${cx} ${y1}, ${cx} ${y2}, ${x2} ${y2}`,
        labelX: cx,
        labelY: (y1 + y2) / 2 - 8,
      }
    })
    .filter(Boolean) as Array<TableRelationView & { path: string; labelX: number; labelY: number }>
)

function openCreateRelation() {
  form.sourceTableId = props.scopedTables[0]?.id ?? props.allTables[0]?.id ?? null
  form.targetTableId = props.allTables.find((t) => t.tableType === 'DIM')?.id ?? props.allTables[0]?.id ?? null
  form.sourceColName = ''
  form.targetColName = ''
  form.relationType = 'N_TO_1'
  drawerVisible.value = true
}

async function submitRelation() {
  if (!form.sourceTableId || !form.targetTableId || !form.sourceColName.trim() || !form.targetColName.trim()) {
    ElMessage.warning('请完整填写源表、目标表与关联字段')
    return
  }
  form.saving = true
  try {
    await modelingApi.createRelation({
      sourceTableId: form.sourceTableId,
      sourceColName: form.sourceColName,
      targetTableId: form.targetTableId,
      targetColName: form.targetColName,
      relationType: form.relationType,
    })
    ElMessage.success('逻辑关联关系已创建')
    drawerVisible.value = false
    emit('refresh')
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    form.saving = false
  }
}

async function removeRelation(id: number) {
  try {
    await modelingApi.deleteRelation(id)
    ElMessage.success('已删除逻辑关联')
    emit('refresh')
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

function tableTypeLabel(t: string) {
  const map: Record<string, string> = { NORMAL: '普通表', DIM: '维度表', FACT: '事实表', WIDE: '汇总宽表' }
  return map[t] ?? t
}

function relationTypeLabel(t: string) {
  const map: Record<string, string> = { N_TO_1: '多对一 (N:1)', '1_TO_1': '一对一 (1:1)', N_TO_N: '多对多 (N:N)' }
  return map[t] ?? t
}
</script>

<template>
  <div>
    <div class="graph-bar">
      <span class="graph-hint">
        展示当前主题域内的事实表与关联维度表（逻辑关系不生成物理外键）；拖拽卡片可调整布局，点击「编辑」可直接修改模型草稿
      </span>
      <el-button size="small" type="primary" plain :icon="Plus" @click="openCreateRelation">新建逻辑关联</el-button>
    </div>

    <div class="canvas" @mousemove="onMove" @mouseup="stopDrag" @mouseleave="stopDrag">
      <svg class="edge-layer">
        <defs>
          <marker
            id="dm-rel-arrow"
            viewBox="0 0 10 10"
            refX="9"
            refY="5"
            markerWidth="6"
            markerHeight="6"
            orient="auto-start-reverse"
          >
            <path d="M 0 0 L 10 5 L 0 10 z" fill="#1677ff" />
          </marker>
        </defs>
        <g v-for="e in edges" :key="e.id">
          <path :d="e.path" stroke="#1677ff" stroke-width="1.8" fill="none" marker-end="url(#dm-rel-arrow)" />
          <text :x="e.labelX" :y="e.labelY" text-anchor="middle" font-size="11" fill="#475569">
            {{ e.sourceColName }} → {{ e.targetColName }} ({{ e.relationType }})
          </text>
        </g>
      </svg>

      <div
        v-for="t in displayTables"
        :key="t.id"
        class="table-node"
        :class="{ 'is-dim': t.tableType === 'DIM', 'is-external': t.isExternal }"
        :style="{ left: `${positions[t.id]?.x ?? 40}px`, top: `${positions[t.id]?.y ?? 32}px` }"
        @mousedown="startDrag(t.id, $event)"
      >
        <div class="node-head">
          <div class="node-head-left">
            <el-tag size="small" :type="t.tableType === 'DIM' ? 'success' : 'primary'" effect="light">
              {{ t.layerCode }}
            </el-tag>
            <span class="node-title" :title="t.tableName">{{ t.tableName }}</span>
          </div>
          <el-button link type="primary" size="small" :icon="Edit" @click="emit('edit-table', t)">编辑</el-button>
        </div>
        <div class="node-body">
          <div class="node-cn">{{ t.cnName }}</div>
          <div class="node-meta">
            <span>{{ tableTypeLabel(t.tableType) }} · {{ t.latestPublishedVersion ? `v${t.latestPublishedVersion}` : '草稿' }}</span>
            <el-tag v-if="t.isExternal" size="small" type="info" effect="plain">跨域引用</el-tag>
          </div>
        </div>
      </div>

      <el-empty v-if="!displayTables.length" description="当前主题域下暂无模型表" style="padding-top: 110px" />
    </div>

    <div v-if="relevantRelations.length" class="rel-table-wrap">
      <div class="rel-table-title">当前域逻辑关联清单（{{ relevantRelations.length }} 条）</div>
      <el-table :data="relevantRelations" size="small">
        <el-table-column label="源模型字段" min-width="200">
          <template #default="{ row }"><code>{{ row.sourceTableName }}.{{ row.sourceColName }}</code></template>
        </el-table-column>
        <el-table-column label="关系类型" width="130">
          <template #default="{ row }"><el-tag size="small" effect="light">{{ relationTypeLabel(row.relationType) }}</el-tag></template>
        </el-table-column>
        <el-table-column label="目标模型字段（关联维度）" min-width="200">
          <template #default="{ row }"><code>{{ row.targetTableName }}.{{ row.targetColName }}</code></template>
        </el-table-column>
        <el-table-column label="操作" width="84">
          <template #default="{ row }">
            <el-button link type="danger" :icon="Delete" @click="removeRelation(row.id)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-dialog v-model="drawerVisible" title="新建表间逻辑关联" width="480px" :close-on-click-modal="false" destroy-on-close>
      <el-form label-width="88px">
        <el-form-item label="源表" required>
          <el-select v-model="form.sourceTableId" filterable style="width: 100%">
            <el-option
              v-for="t in allTables"
              :key="t.id"
              :label="`${t.tableName} (${t.cnName})`"
              :value="t.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="源字段" required>
          <el-input v-model="form.sourceColName" placeholder="如：cust_id" />
        </el-form-item>
        <el-form-item label="目标表" required>
          <el-select v-model="form.targetTableId" filterable style="width: 100%">
            <el-option
              v-for="t in allTables"
              :key="t.id"
              :label="`${t.tableName} (${t.cnName})`"
              :value="t.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="目标字段" required>
          <el-input v-model="form.targetColName" placeholder="如：cust_id" />
        </el-form-item>
        <el-form-item label="关系类型">
          <el-select v-model="form.relationType" style="width: 100%">
            <el-option value="N_TO_1" label="多对一 (N:1) — 事实表关联维度表" />
            <el-option value="1_TO_1" label="一对一 (1:1)" />
            <el-option value="N_TO_N" label="多对多 (N:N)" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="drawerVisible = false">取消</el-button>
        <el-button type="primary" :loading="form.saving" @click="submitRelation">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.graph-bar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  margin-bottom: 10px;
  flex-wrap: wrap;
}

.graph-hint {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.canvas {
  position: relative;
  height: 440px;
  border: 1px solid #e6eaf2;
  border-radius: 8px;
  background: radial-gradient(#d8dee9 1px, transparent 1px), #fafbfd;
  background-size: 20px 20px;
  overflow: auto;
  user-select: none;
}

.edge-layer {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  min-width: 960px;
  min-height: 440px;
  pointer-events: none;
}

.table-node {
  position: absolute;
  width: 232px;
  background: #ffffff;
  border: 1px solid #d9dee8;
  border-radius: 8px;
  box-shadow: 0 2px 8px rgba(15, 23, 42, 0.05);
  cursor: move;
}

.table-node.is-dim {
  border-top: 3px solid #52c41a;
}

.table-node.is-external {
  border-style: dashed;
  background: #fcfdff;
}

.table-node:hover {
  border-color: #1677ff;
}

.node-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  padding: 8px 10px;
  border-bottom: 1px solid #edf0f5;
  background: #f8fafc;
  border-radius: 8px 8px 0 0;
}

.node-head-left {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.node-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.node-body {
  padding: 10px 12px;
  font-size: 12px;
}

.node-cn {
  color: var(--el-text-color-primary);
  font-weight: 500;
}

.node-meta {
  margin-top: 6px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  color: var(--el-text-color-secondary);
}

.rel-table-wrap {
  margin-top: 16px;
}

.rel-table-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  margin-bottom: 8px;
}
</style>
