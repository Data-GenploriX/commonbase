import { describe, expect, it } from 'vitest'

import {
  USER_MENU_ITEM_DEFINITIONS,
  buildUserMenuItems,
  isUserMenuNavigationKey,
  resolveUserMenuNavigation,
} from '@/utils/userMenu'

const bothEnabled = [{ disabled: false }, { disabled: false }]
const refreshDisabled = [{ disabled: true }, { disabled: false }]

describe('utils/userMenu 用户菜单键盘导航', () => {
  it('菜单项固定为刷新认证信息、退出登录，加载 /me 时仅禁用刷新', () => {
    expect(USER_MENU_ITEM_DEFINITIONS.map((item) => item.action)).toEqual(['refresh', 'logout'])

    expect(buildUserMenuItems({ loadingMe: false })).toEqual([
      { action: 'refresh', label: '刷新认证信息', disabled: false },
      { action: 'logout', label: '退出登录', disabled: false },
    ])
    expect(buildUserMenuItems({ loadingMe: true })).toEqual([
      { action: 'refresh', label: '刷新认证信息', disabled: true },
      { action: 'logout', label: '退出登录', disabled: false },
    ])
  })

  it('ArrowDown/ArrowUp 在可用项间循环移动', () => {
    expect(resolveUserMenuNavigation(bothEnabled, 0, 'ArrowDown')).toBe(1)
    expect(resolveUserMenuNavigation(bothEnabled, 1, 'ArrowDown')).toBe(0)
    expect(resolveUserMenuNavigation(bothEnabled, 0, 'ArrowUp')).toBe(1)
    expect(resolveUserMenuNavigation(bothEnabled, 1, 'ArrowUp')).toBe(0)
  })

  it('Home/End 定位第一/最后一个可用项', () => {
    const items = [{ disabled: true }, { disabled: false }, { disabled: false }, { disabled: true }]
    expect(resolveUserMenuNavigation(items, 2, 'Home')).toBe(1)
    expect(resolveUserMenuNavigation(items, 1, 'End')).toBe(2)
  })

  it('从触发器打开（currentIndex=-1）：ArrowDown 取首个可用项，ArrowUp 取最后一个', () => {
    expect(resolveUserMenuNavigation(bothEnabled, -1, 'ArrowDown')).toBe(0)
    expect(resolveUserMenuNavigation(bothEnabled, -1, 'ArrowUp')).toBe(1)
    expect(resolveUserMenuNavigation(refreshDisabled, -1, 'ArrowDown')).toBe(1)
    expect(resolveUserMenuNavigation(refreshDisabled, -1, 'ArrowUp')).toBe(1)
  })

  it('跳过 disabled 项并首尾循环；当前项被禁用时也能落到可用项', () => {
    expect(resolveUserMenuNavigation(refreshDisabled, 1, 'ArrowDown')).toBe(1)
    expect(resolveUserMenuNavigation(refreshDisabled, 1, 'ArrowUp')).toBe(1)
    expect(resolveUserMenuNavigation(refreshDisabled, 0, 'ArrowDown')).toBe(1)
    expect(resolveUserMenuNavigation(refreshDisabled, 0, 'ArrowUp')).toBe(1)
  })

  it('全部禁用/空菜单返回 -1；未识别按键保持当前索引', () => {
    expect(resolveUserMenuNavigation([{ disabled: true }, { disabled: true }], 0, 'ArrowDown')).toBe(-1)
    expect(resolveUserMenuNavigation([], -1, 'ArrowDown')).toBe(-1)
    expect(resolveUserMenuNavigation(bothEnabled, 1, 'Enter')).toBe(1)
    expect(resolveUserMenuNavigation(bothEnabled, 0, ' ')).toBe(0)
  })

  it('仅 ArrowDown/ArrowUp/Home/End 被识别为焦点导航键', () => {
    expect(isUserMenuNavigationKey('ArrowDown')).toBe(true)
    expect(isUserMenuNavigationKey('ArrowUp')).toBe(true)
    expect(isUserMenuNavigationKey('Home')).toBe(true)
    expect(isUserMenuNavigationKey('End')).toBe(true)
    expect(isUserMenuNavigationKey('Enter')).toBe(false)
    expect(isUserMenuNavigationKey(' ')).toBe(false)
    expect(isUserMenuNavigationKey('Escape')).toBe(false)
    expect(isUserMenuNavigationKey('Tab')).toBe(false)
  })
})
