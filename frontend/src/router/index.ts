import { createRouter, createWebHistory } from 'vue-router'
import MainLayout from '../layouts/MainLayout.vue'
import { useAuthStore } from '../stores/auth'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    {
      path: '/login',
      name: 'Login',
      component: () => import('../views/LoginView.vue'),
      meta: { public: true, title: '登录' },
    },
    {
      path: '/',
      component: MainLayout,
      redirect: '/overview',
      children: [
        {
          path: 'overview',
          name: 'Overview',
          component: () => import('../views/OverviewView.vue'),
          meta: { title: '概览' },
        },
        {
          path: 'standards',
          redirect: '/standards/word-roots',
        },
        {
          path: 'standards/word-roots',
          name: 'WordRoots',
          component: () => import('../views/standards/WordRootsView.vue'),
          meta: { title: '词根库' },
        },
        {
          path: 'standards/data-elements',
          name: 'DataElements',
          component: () => import('../views/standards/DataElementsView.vue'),
          meta: { title: '数据元' },
        },
        {
          path: 'standards/data-elements/:id',
          name: 'DataElementDetail',
          component: () => import('../views/standards/DataElementDetailView.vue'),
          meta: { title: '数据元详情', menu: '/standards/data-elements' },
        },
        {
          path: 'standards/code-sets',
          name: 'CodeSets',
          component: () => import('../views/standards/CodeSetsView.vue'),
          meta: { title: '码表管理' },
        },
        {
          path: 'standards/code-sets/:id',
          name: 'CodeSetDetail',
          component: () => import('../views/standards/CodeSetDetailView.vue'),
          meta: { title: '码表详情', menu: '/standards/code-sets' },
        },
        {
          path: 'standards/classifications',
          name: 'Classifications',
          component: () => import('../views/standards/ClassificationsView.vue'),
          meta: { title: '数据分类分级' },
        },
        {
          path: 'modeling/domains',
          redirect: '/modeling/subject-areas',
        },
        {
          path: 'modeling/subject-areas',
          name: 'SubjectAreas',
          component: () => import('../views/modeling/SubjectAreasView.vue'),
          meta: { title: '主题域管理' },
        },
        {
          path: 'modeling/layers',
          name: 'Layers',
          component: () => import('../views/modeling/LayersView.vue'),
          meta: { title: '数仓分层' },
        },
        {
          path: 'modeling',
          name: 'Modeling',
          component: () => import('../views/modeling/ModelingView.vue'),
          meta: { title: '模型设计' },
        },
        {
          path: 'modeling/tables/:id',
          name: 'ModelDetail',
          component: () => import('../views/modeling/ModelDetailView.vue'),
          meta: { title: '模型详情', menu: '/modeling' },
        },
        {
          path: 'modeling/canvas',
          redirect: '/modeling',
        },
        {
          path: 'publish',
          name: 'Publish',
          component: () => import('../views/publish/PublishView.vue'),
          meta: { title: '模型物化' },
        },
        {
          path: 'audit',
          name: 'Audit',
          component: () => import('../views/audit/AuditView.vue'),
          meta: { title: '落标稽核' },
        },
        {
          path: 'settings/environments',
          name: 'Environments',
          component: () => import('../views/settings/EnvironmentsView.vue'),
          meta: { title: '数据源与环境' },
        },
        {
          path: 'governance/approvals',
          name: 'Approvals',
          component: () => import('../views/governance/ApprovalsView.vue'),
          meta: { title: '审批中心' },
        },
        {
          path: 'governance/audit-logs',
          name: 'AuditLogs',
          component: () => import('../views/governance/AuditLogsView.vue'),
          meta: { title: '安全审计日志' },
        },
        {
          path: 'governance/users',
          name: 'Users',
          component: () => import('../views/governance/UsersView.vue'),
          meta: { title: '用户管理' },
        },
      ],
    },
  ],
})

router.beforeEach(async (to) => {
  const auth = useAuthStore()
  if (!auth.initialized) {
    await auth.ensureLoaded()
  }
  if (!to.meta.public && !auth.isAuthenticated) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }
  if (to.path === '/login' && auth.isAuthenticated) {
    return { path: '/overview' }
  }
  return true
})

export default router
