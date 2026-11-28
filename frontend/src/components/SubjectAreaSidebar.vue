<script lang="ts">
export type { DomainSelection } from '../utils/categoryTree'
</script>

<script setup lang="ts">
import { Setting } from '@element-plus/icons-vue'
import { useRouter } from 'vue-router'
import type { SubjectAreaView } from '../api/modeling'
import type { DomainSelection } from '../utils/categoryTree'
import DomainTreeSidebar from './DomainTreeSidebar.vue'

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
</script>

<template>
  <DomainTreeSidebar
    :model-value="props.modelValue"
    :items="props.subjectAreas"
    title="主题域目录"
    :all-label="props.allLabel"
    :all-count="props.totalCount"
    :unassigned-count="props.unassignedCount"
    :count-for="props.countForDomain"
    search-placeholder="搜索主题域..."
    :footer-text="`共 ${props.subjectAreas.length} 个主题域`"
    @update:model-value="(val) => emit('update:modelValue', val)"
  >
    <template #head-actions>
      <el-button link type="primary" size="small" :icon="Setting" @click="router.push('/modeling/subject-areas')">
        管理
      </el-button>
    </template>
  </DomainTreeSidebar>
</template>
