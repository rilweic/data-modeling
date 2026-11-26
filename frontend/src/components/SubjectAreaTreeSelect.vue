<script setup lang="ts">
import { computed } from 'vue'
import type { SubjectAreaView } from '../api/modeling'

interface TreeOption {
  id: number
  label: string
  children: TreeOption[]
}

const props = withDefaults(
  defineProps<{
    modelValue: number | null
    subjectAreas: SubjectAreaView[]
    placeholder?: string
    excludeId?: number | null
  }>(),
  {
    placeholder: '请选择主题域',
    excludeId: null,
  }
)

const emit = defineEmits<{
  (e: 'update:modelValue', val: number | null): void
}>()

const treeData = computed<TreeOption[]>(() => {
  const excluded = new Set<number>()
  if (props.excludeId != null) {
    const queue = [props.excludeId]
    while (queue.length) {
      const cur = queue.shift()!
      if (excluded.has(cur)) continue
      excluded.add(cur)
      props.subjectAreas.filter((x) => x.parentId === cur).forEach((x) => queue.push(x.id))
    }
  }

  const map = new Map<number, TreeOption>()
  for (const sa of props.subjectAreas) {
    if (!excluded.has(sa.id)) {
      map.set(sa.id, { id: sa.id, label: `${sa.name} (${sa.code})`, children: [] })
    }
  }

  const roots: TreeOption[] = []
  for (const sa of props.subjectAreas) {
    const node = map.get(sa.id)
    if (!node) continue
    if (sa.parentId && map.has(sa.parentId)) {
      map.get(sa.parentId)!.children.push(node)
    } else {
      roots.push(node)
    }
  }
  return roots
})
</script>

<template>
  <el-tree-select
    :model-value="modelValue"
    :data="treeData"
    :props="{ value: 'id', label: 'label', children: 'children' }"
    check-strictly
    filterable
    clearable
    default-expand-all
    :render-after-expand="false"
    :placeholder="placeholder"
    @update:model-value="emit('update:modelValue', $event ?? null)"
  />
</template>
