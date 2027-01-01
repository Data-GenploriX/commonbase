import { createRouter, createWebHistory } from 'vue-router'
import { ElMessage } from 'element-plus'

import { HttpError } from '@/api/http'
import BasicLayout from '@/layouts/BasicLayout.vue'
import { useAuth } from '@/stores/auth'
import {
  MENU_ROUTE_RULES,
  canAccessMenuRoute,
  firstAccessibleMenuRoute,
} from '@/utils/menu'

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: [
    {
      path: '/login',
      name: 'login',
      component: () => import('@/views/LoginView.vue'),
      meta: { public: true, title: '登录' },
    },
    {
      path: '/',
      component: BasicLayout,
      redirect: { name: 'dashboard' },
      meta: { requiresAuth: true },
      children: [
        {
          path: 'dashboard',
          name: 'dashboard',
          component: () => import('@/views/DashboardView.vue'),
          meta: { title: '工作台', requiresAuth: true },
        },
        {
          path: 'system',
          redirect: '/system/users',
          meta: { requiresAuth: true },
        },
        {
          path: 'system/users',
          name: 'system-users',
          component: () => import('@/views/system/SystemUsersView.vue'),
          meta: { title: '用户管理', requiresAuth: true, permission: 'menu:system:users' },
        },
        {
          path: 'system/roles',
          name: 'system-roles',
          component: () => import('@/views/system/SystemRolesView.vue'),
          meta: { title: '角色管理', requiresAuth: true, permission: 'menu:system:roles' },
        },
        {
          path: 'system/resources',
          name: 'system-resources',
          component: () => import('@/views/system/SystemResourcesView.vue'),
          meta: { title: '菜单与权限', requiresAuth: true, permission: 'menu:system:resources' },
        },
        {
          path: 'system/audit',
          name: 'system-audit',
          component: () => import('@/views/system/SystemAuditView.vue'),
          meta: { title: '审计日志', requiresAuth: true, permission: 'menu:system:audit' },
        },
        {
          path: 'system/org-trees',
          name: 'system-org-trees',
          component: () => import('@/views/system/SystemOrgTreesView.vue'),
          meta: {
            title: '组织架构（预留）',
            requiresAuth: true,
            permission: 'menu:system:org-trees',
          },
        },
        {
          path: 'system/data-policies',
          name: 'system-data-policies',
          component: () => import('@/views/system/SystemDataPoliciesView.vue'),
          meta: {
            title: '数据策略',
            requiresAuth: true,
            permission: 'menu:system:data-policies',
          },
        },
        {
          // Phase 3：/scheduler 统一重定向到调度任务列表。
          path: 'scheduler',
          redirect: '/scheduler/tasks',
          meta: { requiresAuth: true },
        },
        {
          path: 'scheduler/tasks',
          name: 'scheduler-tasks',
          component: () => import('@/views/scheduler/SchedulerTasksView.vue'),
          meta: {
            title: '调度任务',
            requiresAuth: true,
            permission: 'menu:scheduler:tasks',
          },
        },
        {
          // Phase 4：/governance 统一重定向到数据源列表。
          path: 'governance',
          redirect: '/governance/sources',
          meta: { requiresAuth: true },
        },
        {
          path: 'governance/sources',
          name: 'governance-sources',
          component: () => import('@/views/governance/GovernanceSourcesView.vue'),
          meta: {
            title: '数据源',
            requiresAuth: true,
            permission: 'menu:governance:sources',
          },
        },
        {
          path: 'governance/catalog',
          name: 'governance-catalog',
          component: () => import('@/views/governance/GovernanceCatalogView.vue'),
          meta: {
            title: '资产目录',
            requiresAuth: true,
            permission: 'menu:governance:catalog',
          },
        },
        {
          path: 'governance/models',
          name: 'governance-models',
          component: () => import('@/views/governance/GovernanceModelsView.vue'),
          meta: {
            title: '模型与宽表',
            requiresAuth: true,
            permission: 'menu:governance:models',
          },
        },
        {
          // Phase 7：数据采集（物理表/视图 → 目标表，FULL_OVERWRITE / APPEND）。
          path: 'governance/collections',
          name: 'governance-collections',
          component: () => import('@/views/governance/GovernanceCollectionsView.vue'),
          meta: {
            title: '数据采集',
            requiresAuth: true,
            permission: 'menu:governance:collections',
          },
        },
        {
          path: 'governance/lineage',
          name: 'governance-lineage',
          component: () => import('@/views/governance/GovernanceLineageView.vue'),
          meta: {
            title: '血缘',
            requiresAuth: true,
            permission: 'menu:governance:lineage',
          },
        },
        {
          path: 'governance/quality',
          name: 'governance-quality',
          component: () => import('@/views/governance/GovernanceQualityView.vue'),
          meta: {
            title: '数据质量',
            requiresAuth: true,
            permission: 'menu:governance:quality',
          },
        },
        {
          // Phase 6：/analytics 统一重定向到数据集列表。
          path: 'analytics',
          redirect: '/analytics/datasets',
          meta: { requiresAuth: true },
        },
        {
          path: 'analytics/datasets',
          name: 'analytics-datasets',
          component: () => import('@/views/analytics/AnalyticsDatasetsView.vue'),
          meta: {
            title: '数据集',
            requiresAuth: true,
            permission: 'menu:analytics:datasets',
          },
        },
        {
          path: 'analytics/explore',
          name: 'analytics-explore',
          component: () => import('@/views/analytics/AnalyticsExploreView.vue'),
          meta: {
            title: '自助探索',
            requiresAuth: true,
            permission: 'menu:analytics:explore',
          },
        },
        {
          path: 'analytics/cubes',
          name: 'analytics-cubes',
          component: () => import('@/views/analytics/AnalyticsCubesView.vue'),
          meta: {
            title: '多维模型',
            requiresAuth: true,
            permission: 'menu:analytics:cubes',
          },
        },
        {
          path: 'analytics/dashboards',
          name: 'analytics-dashboards',
          component: () => import('@/views/analytics/AnalyticsDashboardsView.vue'),
          meta: {
            title: '仪表盘',
            requiresAuth: true,
            permission: 'menu:analytics:dashboards',
          },
        },
        {
          // Phase 8：/market 统一重定向到数据产品目录。
          path: 'market',
          redirect: '/market/catalog',
          meta: { requiresAuth: true },
        },
        {
          path: 'market/catalog',
          name: 'market-catalog',
          component: () => import('@/views/market/MarketCatalogView.vue'),
          meta: {
            title: '产品目录',
            requiresAuth: true,
            permission: 'menu:market:catalog',
          },
        },
        {
          path: 'market/products',
          name: 'market-products',
          component: () => import('@/views/market/MarketProductsView.vue'),
          meta: {
            title: '产品管理',
            requiresAuth: true,
            permission: 'menu:market:products',
          },
        },
        {
          path: 'market/applications',
          name: 'market-applications',
          component: () => import('@/views/market/MarketApplicationsView.vue'),
          meta: {
            title: '申请审批',
            requiresAuth: true,
            permission: 'menu:market:applications',
          },
        },
        {
          path: 'market/grants',
          name: 'market-grants',
          component: () => import('@/views/market/MarketGrantsView.vue'),
          meta: {
            title: '授权管理',
            requiresAuth: true,
            permission: 'menu:market:grants',
          },
        },
      ],
    },
    {
      path: '/:pathMatch(.*)*',
      name: 'not-found',
      component: () => import('@/views/NotFoundView.vue'),
      meta: { public: true, title: '页面不存在' },
    },
  ],
  scrollBehavior: () => ({ top: 0 }),
})

router.beforeEach(async (to) => {
  const auth = useAuth()

  if (to.meta.requiresAuth && !auth.isAuthenticated()) {
    return { name: 'login', query: { redirect: to.fullPath } }
  }
  if (to.name === 'login' && auth.isAuthenticated()) {
    return { name: 'dashboard' }
  }
  if (!to.meta.requiresAuth || !auth.isAuthenticated()) {
    return true
  }

  // 首次进入或刷新后先补齐 /auth/me（角色、权限、动态菜单）。
  if (!auth.state.me) {
    try {
      await auth.loadMe()
    } catch (error) {
      if (error instanceof HttpError && error.status === 401) {
        return { name: 'login', query: { redirect: to.fullPath } }
      }
      if (error instanceof HttpError && error.status === 403) {
        // /me 403：会话存在但账号已无权建立身份（如角色/权限被收回）；清理会话并明确提示，
        // 避免用空的权限缓存把用户误判为“没有访问该页面的权限”。
        auth.clearSession()
        ElMessage.error('当前账号无权访问系统或权限已被收回，请重新登录')
        return { name: 'login', query: { redirect: to.fullPath } }
      }
      // 网络/5xx：保留会话但不基于空权限缓存做“无权限”判定；提示后先回工作台（可手动刷新认证信息重试）。
      ElMessage.error(error instanceof Error ? error.message : '加载当前用户信息失败')
      if (to.name === 'dashboard') {
        return true
      }
      return { name: 'dashboard' }
    }
    // `/me` 在途期间会话可能被其他标签页清除：按最新状态回到登录页。
    if (!auth.isAuthenticated()) {
      return { name: 'login', query: { redirect: to.fullPath } }
    }
  }

  const required = to.meta.permission
  if (typeof required === 'string') {
    const menus = auth.getMenus()
    // 权限码规则 + /me.menus 可点击叶子路径对齐：
    // 管理员给菜单改码或新增同路径菜单后，只要侧边栏能点到该页面就允许进入，不会“有菜单进不去”。
    const allowed = canAccessMenuRoute(
      { name: String(to.name ?? ''), path: to.path, permission: required },
      { menus, hasPermission: auth.hasPermission },
    )
    if (allowed) {
      return true
    }
    // 工作台始终允许已登录用户访问；其他页面无权限时跳到第一个可访问的菜单页。
    if (to.name === 'dashboard') {
      return true
    }
    const fallback = firstAccessibleMenuRoute(MENU_ROUTE_RULES, {
      menus,
      hasPermission: auth.hasPermission,
    })
    ElMessage.warning('当前账号没有访问该页面的权限')
    return fallback ? { name: fallback.name } : { name: 'dashboard' }
  }
  return true
})

router.afterEach((to) => {
  const pageTitle = typeof to.meta.title === 'string' ? to.meta.title : ''
  document.title = pageTitle ? `${pageTitle} · commonbase` : 'commonbase'
})

export default router
