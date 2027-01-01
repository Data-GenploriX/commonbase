import { describe, expect, it, vi } from 'vitest'

import type { MenuNode } from '@/types/api'
import {
  MENU_ROUTE_RULES,
  accessibleShortcutMenus,
  canAccessMenuRoute,
  collectLeafMenuPaths,
  filterVisibleMenus,
  firstAccessibleMenuRoute,
  isGroupMenuPath,
  isMenuPathGranted,
  normalizeMenuPath,
  resolveMenuIcon,
  visibleLeafMenus,
} from '@/utils/menu'

function node(
  input: Partial<MenuNode> & Pick<MenuNode, 'id' | 'code' | 'name' | 'path'>,
): MenuNode {
  return {
    parentId: null,
    type: 'MENU',
    sortOrder: 0,
    children: [],
    ...input,
  }
}

const menus: MenuNode[] = [
  node({ id: 1, code: 'menu:dashboard', name: '工作台', path: '/dashboard', sortOrder: 1 }),
  node({
    id: 2,
    code: 'menu:system',
    name: '系统管理',
    path: '/system',
    sortOrder: 2,
    children: [
      node({ id: 3, code: 'menu:system:users', name: '用户管理', path: '/system/users', parentId: 2 }),
      node({ id: 4, code: 'menu:system:roles', name: '角色管理', path: '/system/roles', parentId: 2 }),
    ],
  }),
  // 只授予分组、无任何可见子节点：侧边栏不应渲染成可点击的 /governance。
  node({ id: 5, code: 'menu:governance', name: '数据治理', path: '/governance', sortOrder: 3 }),
  // 管理员新增的叶子菜单，但路径没有内置页面：不进快捷入口。
  node({ id: 6, code: 'menu:custom:report', name: '自定义报表', path: '/custom/report', sortOrder: 4 }),
  node({
    id: 7,
    code: 'menu:market',
    name: '数据产品',
    path: '/market',
    sortOrder: 5,
    children: [
      node({
        id: 8,
        code: 'menu:market:catalog',
        name: '产品目录',
        path: '/market/catalog',
        parentId: 7,
      }),
    ],
  }),
]

const denied = () => false

describe('菜单路径归一化与可见菜单', () => {
  it('normalizeMenuPath 统一前导/尾部斜杠、重复斜杠并忽略查询串与 hash', () => {
    expect(normalizeMenuPath('/system/users/')).toBe('/system/users')
    expect(normalizeMenuPath('system/users')).toBe('/system/users')
    expect(normalizeMenuPath('//system//users')).toBe('/system/users')
    expect(normalizeMenuPath('/system/users/?page=2#top')).toBe('/system/users')
    expect(normalizeMenuPath('  /dashboard  ')).toBe('/dashboard')
    expect(normalizeMenuPath('')).toBe('')
    expect(normalizeMenuPath(null)).toBe('')
    expect(normalizeMenuPath('/')).toBe('/')
  })

  it('已知分组路径不会被当作可停留页面', () => {
    expect(isGroupMenuPath('/governance')).toBe(true)
    expect(isGroupMenuPath('/governance/')).toBe(true)
    expect(isGroupMenuPath('/governance/sources')).toBe(false)
    expect(isGroupMenuPath('/dashboard')).toBe(false)
  })

  it('filterVisibleMenus 保留有子节点的分组与叶子，隐藏无可见子节点的分组与空节点', () => {
    const visible = filterVisibleMenus(menus)

    expect(visible.map((menu) => menu.code)).toEqual([
      'menu:dashboard',
      'menu:system',
      'menu:custom:report',
      'menu:market',
    ])
    expect(visible[1]?.children.map((menu) => menu.code)).toEqual([
      'menu:system:users',
      'menu:system:roles',
    ])
    // 空的分组菜单不展示，避免点了进不去。
    expect(visible.some((menu) => menu.code === 'menu:governance')).toBe(false)
  })

  it('visibleLeafMenus / collectLeafMenuPaths 只包含真正可点击的叶子', () => {
    expect(visibleLeafMenus(menus).map((menu) => menu.path)).toEqual([
      '/dashboard',
      '/system/users',
      '/system/roles',
      '/custom/report',
      '/market/catalog',
    ])
    expect([...collectLeafMenuPaths(menus)].sort()).toEqual([
      '/custom/report',
      '/dashboard',
      '/market/catalog',
      '/system/roles',
      '/system/users',
    ])
    expect(isMenuPathGranted(menus, '/system/users')).toBe(true)
    expect(isMenuPathGranted(menus, '/system/users/')).toBe(true)
    expect(isMenuPathGranted(menus, '/governance')).toBe(false)
    expect(isMenuPathGranted(menus, '/system')).toBe(false)
    expect(isMenuPathGranted(menus, '/system/resources')).toBe(false)
  })
})

describe('动态菜单与路由权限对齐', () => {
  it('原有权限码规则保留：/me.permissions 含 menu 编码即可访问', () => {
    const hasPermission = (code: string) => code === 'menu:governance:sources'
    expect(
      canAccessMenuRoute(
        { name: 'governance-sources', path: '/governance/sources', permission: 'menu:governance:sources' },
        { menus: [], hasPermission },
      ),
    ).toBe(true)
    expect(
      canAccessMenuRoute(
        { name: 'governance-models', path: '/governance/models', permission: 'menu:governance:models' },
        { menus: [], hasPermission },
      ),
    ).toBe(false)
  })

  it('管理员给菜单改码后：/me.menus 路径仍匹配，不会“有菜单进不去”', () => {
    const renamed: MenuNode[] = [
      node({ id: 31, code: 'menu:custom:user-admin', name: '用户管理', path: '/system/users' }),
    ]
    const hasPermission = vi.fn(() => false)
    const usersRule = MENU_ROUTE_RULES.find((rule) => rule.name === 'system-users')
    expect(usersRule).toBeDefined()

    expect(canAccessMenuRoute(usersRule!, { menus: renamed, hasPermission })).toBe(true)
    expect(firstAccessibleMenuRoute(MENU_ROUTE_RULES, { menus: renamed, hasPermission })).toEqual(
      usersRule,
    )
    // 未出现在菜单中的页面仍拒绝。
    const modelsRule = MENU_ROUTE_RULES.find((rule) => rule.name === 'governance-models')
    expect(canAccessMenuRoute(modelsRule!, { menus: renamed, hasPermission })).toBe(false)
  })

  it('新增同路径菜单（不同编码）也可进入对应内置页面', () => {
    const extra: MenuNode[] = [
      node({ id: 41, code: 'menu:extra:audit-view', name: '审计查看', path: '/system/audit/' }),
    ]
    const auditRule = MENU_ROUTE_RULES.find((rule) => rule.name === 'system-audit')
    expect(
      canAccessMenuRoute(auditRule!, { menus: extra, hasPermission: () => false }),
    ).toBe(true)
  })

  it('分组菜单本身不授予子页面权限', () => {
    const groupOnly: MenuNode[] = [
      node({ id: 51, code: 'menu:governance', name: '数据治理', path: '/governance', children: [] }),
    ]
    const sourcesRule = MENU_ROUTE_RULES.find((rule) => rule.name === 'governance-sources')
    expect(canAccessMenuRoute(sourcesRule!, { menus: groupOnly, hasPermission: () => false })).toBe(
      false,
    )
  })

  it('firstAccessibleMenuRoute 按内置顺序返回第一个可访问页面，无权限返回 null', () => {
    const hasPermission = (code: string) => code === 'menu:governance:models'
    expect(firstAccessibleMenuRoute(MENU_ROUTE_RULES, { menus: [], hasPermission })).toEqual({
      name: 'governance-models',
      path: '/governance/models',
      permission: 'menu:governance:models',
    })
    expect(firstAccessibleMenuRoute(MENU_ROUTE_RULES, { menus: [], hasPermission: () => false })).toBeNull()
  })

  it('快捷入口只保留可点击、可访问且路径对应内置页面的叶子，排除工作台/分组/无路由路径', () => {
    const shortcuts = accessibleShortcutMenus(menus, MENU_ROUTE_RULES, denied)

    expect(shortcuts.map((menu) => menu.path)).toEqual([
      '/system/users',
      '/system/roles',
      '/market/catalog',
    ])
    expect(shortcuts.some((menu) => menu.path === '/governance')).toBe(false)
    expect(shortcuts.some((menu) => menu.path === '/dashboard')).toBe(false)
    expect(shortcuts.some((menu) => menu.path === '/custom/report')).toBe(false)
  })

  it('快捷入口在菜单改码后仍包含对应叶子，并去除重复路径', () => {
    const renamed: MenuNode[] = [
      node({ id: 61, code: 'menu:renamed:users', name: '用户管理', path: '/system/users' }),
      node({ id: 62, code: 'menu:dup:users', name: '用户管理副本', path: '/system/users/' }),
    ]

    const shortcuts = accessibleShortcutMenus(renamed, MENU_ROUTE_RULES, denied)

    expect(shortcuts).toHaveLength(1)
    expect(shortcuts[0]?.code).toBe('menu:renamed:users')
  })

  it('数据策略菜单规则已登记：可由 /me.menus 路径或权限码进入，并进入快捷入口', () => {
    const rule = MENU_ROUTE_RULES.find((item) => item.name === 'system-data-policies')
    expect(rule).toEqual({
      name: 'system-data-policies',
      path: '/system/data-policies',
      permission: 'menu:system:data-policies',
    })

    const dataPolicyMenu: MenuNode[] = [
      node({
        id: 71,
        code: 'menu:custom:data-policy-admin',
        name: '数据策略',
        path: '/system/data-policies/',
      }),
    ]
    const hasPermission = vi.fn(() => false)
    expect(canAccessMenuRoute(rule!, { menus: dataPolicyMenu, hasPermission })).toBe(true)
    expect(
      accessibleShortcutMenus(dataPolicyMenu, MENU_ROUTE_RULES, hasPermission).map(
        (menu) => menu.path,
      ),
    ).toEqual(['/system/data-policies/'])
    expect(
      firstAccessibleMenuRoute(MENU_ROUTE_RULES, { menus: dataPolicyMenu, hasPermission }),
    ).toEqual(rule)
  })

  it('数据策略菜单按编码映射专用图标（非通用回退）', () => {
    const policyMenu = node({
      id: 72,
      code: 'menu:system:data-policies',
      name: '数据策略',
      path: '/system/data-policies',
    })
    expect(resolveMenuIcon(policyMenu)).not.toBe(resolveMenuIcon(node({ id: 73, code: 'x', name: 'x', path: '/x' })))
  })
})
