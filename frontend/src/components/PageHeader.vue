<script setup lang="ts">
export interface HeaderCrumb {
  label: string
  clickable?: boolean
}

defineProps<{
  title: string
  description?: string
  crumbs?: HeaderCrumb[]
}>()

const emit = defineEmits<{
  (e: 'crumb-click', index: number): void
}>()
</script>

<template>
  <div class="page-header" :class="{ 'no-desc': !description && !(crumbs && crumbs.length) }">
    <div class="text">
      <div v-if="crumbs && crumbs.length" class="crumbs" aria-label="当前位置">
        <template v-for="(crumb, idx) in crumbs" :key="`${crumb.label}-${idx}`">
          <span v-if="idx > 0" class="crumb-sep">/</span>
          <button
            v-if="crumb.clickable"
            type="button"
            class="crumb-link"
            @click="emit('crumb-click', idx)"
          >
            {{ crumb.label }}
          </button>
          <span v-else class="crumb-current">{{ crumb.label }}</span>
        </template>
      </div>
      <div class="title">{{ title }}</div>
      <div v-if="description" class="description">{{ description }}</div>
    </div>
    <div class="actions"><slot /></div>
  </div>
</template>

<style scoped>
.page-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px;
  margin-bottom: 20px;
}

.page-header.no-desc {
  align-items: center;
}

.crumbs {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 4px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.crumb-sep {
  color: #cbd5e1;
}

.crumb-link {
  border: none;
  background: none;
  padding: 0;
  font: inherit;
  color: var(--el-color-primary);
  cursor: pointer;
}

.crumb-link:hover {
  text-decoration: underline;
}

.crumb-current {
  color: var(--el-text-color-regular);
  font-weight: 500;
}

.title {
  font-size: 18px;
  font-weight: 600;
  line-height: 28px;
  color: var(--el-text-color-primary);
}

.description {
  margin-top: 4px;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.actions {
  display: flex;
  gap: 8px;
  flex: none;
  padding-top: 4px;
}

.page-header.no-desc .actions {
  padding-top: 0;
}
</style>
