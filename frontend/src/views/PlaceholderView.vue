<script setup lang="ts">
import { useRoute } from 'vue-router'
import PageHeader from '../components/PageHeader.vue'

const route = useRoute()
</script>

<template>
  <el-card shadow="never">
    <PageHeader
      :title="(route.meta.title as string) || '功能建设中'"
      :description="(route.meta.description as string) || 'Phase 1 下一开发切片，即将上线。'"
    />
    <el-empty description="该模块将在 Phase 1 切片 2 中接入后端建模与 MySQL 8.0 发布核验能力" />
  </el-card>
</template>
