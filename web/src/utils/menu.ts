import type { Component } from 'vue'
import {
  AlarmClock,
  CircleCheck,
  Coin,
  Collection,
  CollectionTag,
  Connection,
  DataAnalysis,
  Document,
  Download,
  Goods,
  Grid,
  House,
  Key,
  Lock,
  Menu as MenuIcon,
  OfficeBuilding,
  PieChart,
  Search,
  Setting,
  Share,
  Shop,
  Tickets,
  Timer,
  User,
  UserFilled,
} from '@element-plus/icons-vue'

import type { MenuNode } from '@/types/api'

/**
 * 内置叶子页面路由规则：路由名、站内路径与菜单权限编码。
 * 与 router/index.ts 中的 route meta.permission 保持一致；用于：
 * - 路由守卫以 /me.menus 的可点击叶子路径对齐（管理员改码/新增菜单不会“有菜单进不去”）；
 * - 无权限时回退到第一个可访问页面；
 * - 工作台快捷入口只保留可访问的内置叶子页面。
 */
export interface MenuRouteRule {
  name: string
  path: string
  permission: string
}

export const MENU_ROUTE_RULES: MenuRouteRule[] = [
  { name: 'system-users', path: '/system/users', permission: 'menu:system:users' },
  { name: 'system-roles', path: '/system/roles', permission: 'menu:system:roles' },
  { name: 'system-resources', path: '/system/resources', permission: 'menu:system:resources' },
  { name: 'system-audit', path: '/system/audit', permission: 'menu:system:audit' },
  { name: 'system-org-trees', path: '/system/org-trees', permission: 'menu:system:org-trees' },
  {
    name: 'system-data-policies',
    path: '/system/data-policies',
    permission: 'menu:system:data-policies',
  },
  { name: 'scheduler-tasks', path: '/scheduler/tasks', permission: 'menu:scheduler:tasks' },
  { name: 'governance-sources', path: '/governance/sources', permission: 'menu:governance:sources' },
  { name: 'governance-catalog', path: '/governance/catalog', permission: 'menu:governance:catalog' },
  { name: 'governance-models', path: '/governance/models', permission: 'menu:governance:models' },
  {
    name: 'governance-collections',
    path: '/governance/collections',
    permission: 'menu:governance:collections',
  },
  { name: 'governance-lineage', path: '/governance/lineage', permission: 'menu:governance:lineage' },
  { name: 'governance-quality', path: '/governance/quality', permission: 'menu:governance:quality' },
  { name: 'analytics-datasets', path: '/analytics/datasets', permission: 'menu:analytics:datasets' },
  { name: 'analytics-explore', path: '/analytics/explore', permission: 'menu:analytics:explore' },
  { name: 'analytics-cubes', path: '/analytics/cubes', permission: 'menu:analytics:cubes' },
  {
    name: 'analytics-dashboards',
    path: '/analytics/dashboards',
    permission: 'menu:analytics:dashboards',
  },
  { name: 'market-catalog', path: '/market/catalog', permission: 'menu:market:catalog' },
  { name: 'market-products', path: '/market/products', permission: 'menu:market:products' },
  {
    name: 'market-applications',
    path: '/market/applications',
    permission: 'menu:market:applications',
  },
  { name: 'market-grants', path: '/market/grants', permission: 'menu:market:grants' },
]

/**
 * 分组菜单路径：这些节点在侧边栏是分组（或重定向路由），不是可停留的页面。
 * 若 /me.menus 中只授予了分组而没有可访问子节点，不应把它渲染成可点击菜单项误导用户。
 */
const GROUP_MENU_PATHS = new Set(['/system', '/scheduler', '/governance', '/analytics', '/market'])

const ICON_BY_CODE: Record<string, Component> = {
  'menu:dashboard': House,
  'menu:system': Setting,
  'menu:system:users': User,
  'menu:system:roles': UserFilled,
  'menu:system:resources': MenuIcon,
  'menu:system:audit': Document,
  'menu:system:org-trees': OfficeBuilding,
  'menu:system:data-policies': Lock,
  'menu:scheduler': Timer,
  'menu:scheduler:tasks': AlarmClock,
  'menu:governance': Connection,
  'menu:governance:sources': Coin,
  'menu:governance:catalog': Collection,
  'menu:governance:models': Grid,
  'menu:governance:collections': Download,
  'menu:governance:lineage': Share,
  'menu:governance:quality': CircleCheck,
  'menu:analytics': DataAnalysis,
  'menu:analytics:datasets': Collection,
  'menu:analytics:explore': Search,
  'menu:analytics:cubes': Grid,
  'menu:analytics:dashboards': PieChart,
  'menu:market': Shop,
  'menu:market:catalog': Goods,
  'menu:market:products': CollectionTag,
  'menu:market:applications': Tickets,
  'menu:market:grants': Key,
}

/** 侧边栏菜单图标：已知预置菜单按权限编码映射，未知菜单返回按层级推断的通用图标。 */
export function resolveMenuIcon(menu: MenuNode): Component {
  const known = ICON_BY_CODE[menu.code]
  if (known) {
    return known
  }
  return menu.children.length > 0 ? MenuIcon : Document
}

/** 归一化菜单/路由路径用于比较：去查询串与 hash、折叠重复斜杠、去尾部斜杠、补前导斜杠。 */
export function normalizeMenuPath(path: string | null | undefined): string {
  if (typeof path !== 'string') {
    return ''
  }
  let value = path.trim()
  if (!value) {
    return ''
  }
  const queryOrHash = value.search(/[?#]/)
  if (queryOrHash >= 0) {
    value = value.slice(0, queryOrHash)
  }
  if (!value.startsWith('/')) {
    value = `/${value}`
  }
  value = value.replace(/\/{2,}/g, '/')
  if (value.length > 1) {
    value = value.replace(/\/+$/, '')
  }
  return value
}

/** 是否为侧边栏分组路径（不是可停留页面）。 */
export function isGroupMenuPath(path: string | null | undefined): boolean {
  return GROUP_MENU_PATHS.has(normalizeMenuPath(path))
}

/**
 * 过滤出可以展示的菜单：
 * - 有可展示子节点的菜单保留为分组；
 * - 没有子节点但有可跳转 path 的叶子菜单保留；
 * - 已知分组路径（/system、/governance 等）若没有任何可见子节点则隐藏，避免把分组渲染成可点击项；
 * - 其余（无 path 且无可用子节点）不展示，避免出现点不动的空菜单。
 */
export function filterVisibleMenus(menus: MenuNode[]): MenuNode[] {
  const result: MenuNode[] = []
  for (const menu of menus) {
    const children = filterVisibleMenus(menu.children ?? [])
    if (children.length > 0) {
      result.push({ ...menu, children })
    } else if (menu.path && !isGroupMenuPath(menu.path)) {
      result.push({ ...menu, children: [] })
    }
  }
  return result
}

/** 侧边栏中真正可点击的叶子菜单（分组节点不计入）。 */
export function visibleLeafMenus(menus: MenuNode[]): MenuNode[] {
  const leaves: MenuNode[] = []
  const walk = (nodes: MenuNode[]): void => {
    for (const node of nodes) {
      if ((node.children?.length ?? 0) > 0) {
        walk(node.children)
      } else if (node.path) {
        leaves.push(node)
      }
    }
  }
  walk(filterVisibleMenus(menus))
  return leaves
}

/** /me.menus 中当前账号可点击进入的叶子路径集合（归一化后）。 */
export function collectLeafMenuPaths(menus: MenuNode[]): Set<string> {
  const paths = new Set<string>()
  for (const menu of visibleLeafMenus(menus)) {
    const path = normalizeMenuPath(menu.path)
    if (path) {
      paths.add(path)
    }
  }
  return paths
}

/** 目标路径是否在 /me.menus 中作为可点击叶子菜单出现。 */
export function isMenuPathGranted(menus: MenuNode[], path: string | null | undefined): boolean {
  const normalized = normalizeMenuPath(path)
  return normalized.length > 0 && collectLeafMenuPaths(menus).has(normalized)
}

export interface MenuAccessContext {
  menus: MenuNode[]
  hasPermission: (code: string) => boolean
}

/**
 * 内置叶子路由是否可访问：
 * 1. 原权限码规则（/me.permissions 包含 menu 编码）；
 * 2. /me.menus 中该路由路径是当前账号可见的叶子菜单（管理员改码/新增菜单后仍可进入）。
 */
export function canAccessMenuRoute(route: MenuRouteRule, context: MenuAccessContext): boolean {
  if (context.hasPermission(route.permission)) {
    return true
  }
  return isMenuPathGranted(context.menus, route.path)
}

/** 无权限时回退：返回第一个当前账号可访问的内置叶子菜单路由。 */
export function firstAccessibleMenuRoute(
  routes: MenuRouteRule[],
  context: MenuAccessContext,
): MenuRouteRule | null {
  for (const route of routes) {
    if (canAccessMenuRoute(route, context)) {
      return route
    }
  }
  return null
}

/**
 * 工作台快捷入口：只保留 /me.menus 中可点击的叶子菜单，且路径对应内置页面、当前账号可访问；
 * 分组菜单、无路由的路径与工作台自身都不会进入快捷入口，避免“点了进不去”。
 */
export function accessibleShortcutMenus(
  menus: MenuNode[],
  routes: MenuRouteRule[],
  hasPermission: (code: string) => boolean,
): MenuNode[] {
  const ruleByPath = new Map(routes.map((route) => [normalizeMenuPath(route.path), route]))
  const context: MenuAccessContext = { menus, hasPermission }
  const result: MenuNode[] = []
  const seen = new Set<string>()
  for (const menu of visibleLeafMenus(menus)) {
    const path = normalizeMenuPath(menu.path)
    if (!path || path === '/dashboard' || seen.has(path)) {
      continue
    }
    const rule = ruleByPath.get(path)
    if (!rule || !canAccessMenuRoute(rule, context)) {
      continue
    }
    seen.add(path)
    result.push(menu)
  }
  return result
}

/** 深度优先展平菜单树（保留原有顺序）。 */
export function flattenMenus(menus: MenuNode[]): MenuNode[] {
  const result: MenuNode[] = []
  const walk = (nodes: MenuNode[]): void => {
    for (const node of nodes) {
      result.push(node)
      walk(node.children ?? [])
    }
  }
  walk(menus)
  return result
}

/** 统计菜单树节点数量（含分组）。 */
export function countMenus(menus: MenuNode[]): number {
  return flattenMenus(menus).length
}
