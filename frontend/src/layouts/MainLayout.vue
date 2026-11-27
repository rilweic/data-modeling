<script setup lang="ts">
import {
  ArrowDown,
  Coin,
  Collection,
  DArrowLeft,
  DArrowRight,
  DataAnalysis,
  DataBoard,
  DocumentChecked,
  Files,
  Folder,
  Grid,
  Key,
  List,
  Promotion,
  Stamp,
  Tickets,
  User,
} from '@element-plus/icons-vue'
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '../stores/auth'
import { roleLabelOf, usePermissions } from '../utils/rbac'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const perms = usePermissions()
const title = computed(() => (route.meta.title as string | undefined) ?? '')
const activeMenu = computed(() => (route.meta.menu as string | undefined) ?? route.path)

const roleLabel = computed(() => roleLabelOf(auth.user?.roleCode))

async function handleLogout() {
  await auth.logout()
  router.replace('/login')
}

async function handleWorkspaceChange(wsId: number) {
  await auth.switchWorkspace(wsId)
}

function readCollapsed(): boolean {
  try {
    return localStorage.getItem('dm-sider-collapsed') === '1'
  } catch {
    return false
  }
}

const collapsed = ref(readCollapsed())

function toggle() {
  collapsed.value = !collapsed.value
  try {
    localStorage.setItem('dm-sider-collapsed', collapsed.value ? '1' : '0')
  } catch {
    // ignore storage errors
  }
}

const menuGroups = computed(() => [
  {
    title: '',
    items: [{ path: '/overview', title: '概览', icon: DataBoard }],
  },
  {
    title: '数据标准',
    items: [
      { path: '/standards/word-roots', title: '词根库', icon: Collection },
      { path: '/standards/data-elements', title: '数据元', icon: List },
      { path: '/standards/code-sets', title: '码表管理', icon: Grid },
      { path: '/standards/classifications', title: '分类分级', icon: Key },
    ],
  },
  {
    title: '数仓建模',
    items: [
      { path: '/modeling/subject-areas', title: '主题域管理', icon: Folder },
      { path: '/modeling/layers', title: '数仓分层', icon: Files },
      { path: '/modeling', title: '模型设计', icon: DataAnalysis },
      { path: '/publish', title: '物化记录', icon: Promotion },
      { path: '/audit', title: '落标稽核', icon: DocumentChecked },
    ],
  },
  {
    title: '治理与配置',
    items: [
      { path: '/settings/environments', title: '数据源与环境', icon: Coin },
      { path: '/governance/approvals', title: '审批中心', icon: Stamp },
      { path: '/governance/audit-logs', title: '审计日志', icon: Tickets },
      ...(perms.canManageUsers.value ? [{ path: '/governance/users', title: '用户管理', icon: User }] : []),
    ],
  },
])
</script>

<template>
  <div class="layout">
    <header class="header">
      <div class="brand">
        <span class="logo">
          <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2"
            stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <ellipse cx="12" cy="5" rx="9" ry="3" />
            <path d="M3 5v14c0 1.66 4.03 3 9 3s9-1.34 9-3V5" />
            <path d="M3 12c0 1.66 4.03 3 9 3s9-1.34 9-3" />
          </svg>
        </span>
        <span class="brand-name">数仓建模平台</span>
        <span v-if="title" class="divider" />
        <span v-if="title" class="page-title">{{ title }}</span>
      </div>
      <div class="tools">
        <el-select
          v-if="auth.workspaces.length > 0"
          :model-value="auth.activeWorkspaceId"
          size="small"
          style="width: 196px"
          @change="handleWorkspaceChange"
        >
          <el-option
            v-for="ws in auth.workspaces"
            :key="ws.id"
            :label="`${ws.name} (${ws.code})`"
            :value="ws.id"
          />
        </el-select>
        <span class="env-pill">MySQL 8.0</span>
        <el-dropdown trigger="click">
          <span class="user">
            <span class="avatar">{{ (auth.user?.displayName || auth.user?.username || 'A').slice(0, 1).toUpperCase() }}</span>
            <span>{{ auth.user?.displayName || auth.user?.username || 'Admin' }}</span>
            <span class="role">{{ roleLabel }}</span>
            <el-icon><ArrowDown /></el-icon>
          </span>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item @click="handleLogout">退出登录</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </div>
    </header>

    <div class="body">
      <aside class="sider" :class="{ collapsed }">
        <div class="collapse" :title="collapsed ? '展开菜单' : '收起菜单'" @click="toggle">
          <el-icon><component :is="collapsed ? DArrowRight : DArrowLeft" /></el-icon>
        </div>
        <el-menu :default-active="activeMenu" :collapse="collapsed" :collapse-transition="false" router class="menu">
          <template v-for="group in menuGroups" :key="group.title">
            <li v-if="group.title" class="menu-group" :title="collapsed ? group.title : undefined">
              <span v-if="!collapsed">{{ group.title }}</span>
            </li>
            <el-menu-item v-for="item in group.items" :key="item.path" :index="item.path">
              <el-icon><component :is="item.icon" /></el-icon>
              <template #title>{{ item.title }}</template>
            </el-menu-item>
          </template>
        </el-menu>
      </aside>
      <main class="content">
        <router-view :key="auth.activeWorkspaceId" />
      </main>
    </div>
  </div>
</template>

<style scoped>
.layout {
  display: flex;
  flex-direction: column;
  height: 100%;
}

.header {
  position: relative;
  z-index: 10;
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  height: var(--app-header-height);
  padding: 0 24px 0 20px;
  background: #fff;
  box-shadow: 0 1px 4px rgba(0, 21, 41, 0.08);
}

.brand {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
}

.logo {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border-radius: 8px;
  color: #fff;
  background: linear-gradient(135deg, #4096ff, #1677ff);
  flex: none;
}

.brand-name {
  font-size: 18px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  white-space: nowrap;
}

.divider {
  width: 1px;
  height: 16px;
  background: var(--el-border-color);
}

.page-title {
  color: var(--el-text-color-regular);
  white-space: nowrap;
}

.tools {
  display: flex;
  align-items: center;
  gap: 12px;
  flex: none;
}

.env-pill {
  padding: 4px 10px;
  font-size: 12px;
  color: #1677ff;
  background: #e6f4ff;
  border: 1px solid #91caff;
  border-radius: 4px;
}

.user {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  height: 36px;
  padding: 0 12px;
  border: 1px solid var(--el-border-color-light);
  border-radius: 6px;
  color: var(--el-text-color-primary);
  font-size: 13px;
}

.avatar {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  border-radius: 50%;
  font-size: 12px;
  color: #fff;
  background: var(--el-color-primary);
}

.role {
  padding: 0 6px;
  font-size: 12px;
  line-height: 20px;
  color: #fa541c;
  background: #fff2e8;
  border: 1px solid #ffbb96;
  border-radius: 4px;
}

.body {
  flex: 1;
  display: flex;
  min-height: 0;
}

.sider {
  flex: none;
  width: 220px;
  background: var(--app-sider-bg);
  transition: width 0.2s;
  overflow-x: hidden;
  overflow-y: auto;
}

.sider.collapsed {
  width: 64px;
}

.collapse {
  display: flex;
  justify-content: flex-end;
  padding: 16px 20px 8px;
  color: rgba(255, 255, 255, 0.78);
  cursor: pointer;
}

.sider.collapsed .collapse {
  justify-content: center;
  padding: 16px 0 8px;
}

.collapse:hover {
  color: #fff;
}

.menu {
  --el-menu-bg-color: transparent;
  --el-menu-text-color: rgba(255, 255, 255, 0.9);
  --el-menu-hover-text-color: #fff;
  --el-menu-active-color: #fff;
  --el-menu-hover-bg-color: var(--app-sider-hover-bg);
  --el-menu-item-height: 44px;
  --el-menu-item-font-size: 14px;
  border-right: none;
  padding-bottom: 16px;
}

.menu :deep(.el-menu-item) {
  padding-left: 24px !important;
}

.menu-group {
  margin-top: 14px;
  padding: 6px 24px 6px;
  color: rgba(255, 255, 255, 0.6);
  font-size: 12px;
  letter-spacing: 1px;
  list-style: none;
}

.menu.el-menu--collapse .menu-group {
  margin: 10px 16px;
  padding: 0;
  height: 1px;
  background: rgba(255, 255, 255, 0.22);
}

.menu.el-menu--collapse :deep(.el-menu-item) {
  padding-left: 22px !important;
}

.menu :deep(.el-menu-item.is-active) {
  background: var(--app-sider-active-bg);
  font-weight: 600;
}

.menu :deep(.el-menu-item .el-icon) {
  font-size: 17px;
}

.content {
  flex: 1;
  min-width: 0;
  padding: 16px;
  overflow: auto;
}
</style>
