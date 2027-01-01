/**
 * 顶栏用户菜单的键盘可访问性（L4）纯逻辑。
 *
 * 菜单项使用原生 button + role="menuitem"；触发器为可聚焦 button。
 * 这里只负责菜单项定义与「方向键/Home/End 在可用项间循环移动并跳过 disabled」的计算，
 * 焦点移动、Escape 关闭与外部点击关闭由 BasicLayout.vue 处理。
 */
export type UserMenuAction = 'refresh' | 'logout'

export interface UserMenuItemDefinition {
  action: UserMenuAction
  label: string
}

export interface UserMenuItem extends UserMenuItemDefinition {
  disabled: boolean
}

/** 菜单顺序固定：刷新认证信息在前，退出登录在后。 */
export const USER_MENU_ITEM_DEFINITIONS: readonly UserMenuItemDefinition[] = [
  { action: 'refresh', label: '刷新认证信息' },
  { action: 'logout', label: '退出登录' },
]

/**
 * 生成菜单项状态：/me 加载中时禁用「刷新认证信息」，避免重复请求；
 * 「退出登录」始终可用（加载中也可退出）。
 */
export function buildUserMenuItems(options: { loadingMe: boolean }): UserMenuItem[] {
  return USER_MENU_ITEM_DEFINITIONS.map((item) => ({
    ...item,
    disabled: item.action === 'refresh' && options.loadingMe,
  }))
}

/** 菜单容器需要处理的焦点导航键。 */
export function isUserMenuNavigationKey(key: string): boolean {
  return key === 'ArrowDown' || key === 'ArrowUp' || key === 'Home' || key === 'End'
}

/**
 * 计算键盘导航后的焦点索引。
 * - ArrowDown / ArrowUp：在可用项间循环移动，跳过 disabled；
 * - Home / End：第一/最后一个可用项；
 * - currentIndex 为 -1 表示「从触发器打开」：ArrowDown 取首个可用项，ArrowUp 取最后一个；
 * - 无可用项返回 -1；未识别按键返回 currentIndex（调用方据此不 preventDefault）。
 */
export function resolveUserMenuNavigation(
  items: ReadonlyArray<{ disabled: boolean }>,
  currentIndex: number,
  key: string,
): number {
  const enabled = items.flatMap((item, index) => (item.disabled ? [] : [index]))
  if (enabled.length === 0) {
    return -1
  }
  if (key === 'Home') {
    return enabled[0] as number
  }
  if (key === 'End') {
    return enabled[enabled.length - 1] as number
  }
  if (key === 'ArrowDown') {
    const position = enabled.indexOf(currentIndex)
    return enabled[position < 0 ? 0 : (position + 1) % enabled.length] as number
  }
  if (key === 'ArrowUp') {
    const position = enabled.indexOf(currentIndex)
    return enabled[
      position < 0 ? enabled.length - 1 : (position - 1 + enabled.length) % enabled.length
    ] as number
  }
  return currentIndex
}
