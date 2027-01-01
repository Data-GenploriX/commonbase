<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  ArrowDown,
  Expand,
  Fold,
  Refresh,
  SwitchButton,
} from '@element-plus/icons-vue'

import SidebarMenuItem from '@/components/SidebarMenuItem.vue'
import { HttpError } from '@/api/http'
import { useAuth } from '@/stores/auth'
import { errorText } from '@/utils/feedback'
import { filterVisibleMenus } from '@/utils/menu'
import {
  buildUserMenuItems,
  isUserMenuNavigationKey,
  resolveUserMenuNavigation,
  type UserMenuAction,
} from '@/utils/userMenu'

const route = useRoute()
const router = useRouter()
const auth = useAuth()
const collapsed = ref(false)

const pageTitle = computed(() =>
  typeof route.meta.title === 'string' ? route.meta.title : 'commonbase',
)
const displayName = computed(
  () => auth.state.displayName || auth.state.username || '未命名用户',
)
const avatarText = computed(() => displayName.value.slice(0, 1).toUpperCase())
const roles = computed(() => auth.state.me?.roles ?? [])
const menus = computed(() => filterVisibleMenus(auth.state.me?.menus ?? []))
const defaultOpeneds = computed(() =>
  menus.value
    .filter((menu) => (menu.children?.length ?? 0) > 0 && menu.path)
    .map((menu) => menu.path as string),
)

/* ---------------- 用户菜单（L4 键盘可访问性） ---------------- */

const userMenuOpen = ref(false)
const activeMenuIndex = ref(0)
const userMenuWrapperRef = ref<HTMLElement | null>(null)
const userTriggerRef = ref<HTMLButtonElement | null>(null)
const userMenuRef = ref<HTMLElement | null>(null)

const userMenuItems = computed(() => buildUserMenuItems({ loadingMe: auth.state.loadingMe }))

function userMenuIcon(action: UserMenuAction) {
  return action === 'logout' ? SwitchButton : Refresh
}

function focusMenuItem(index: number): void {
  const buttons = userMenuRef.value?.querySelectorAll<HTMLButtonElement>('[role="menuitem"]')
  const target = buttons?.[index]
  if (target && !target.disabled) {
    target.focus()
  }
}

/** 关闭菜单；returnFocus=true 时把焦点还给触发器（Escape/刷新后符合菜单键盘交互预期）。 */
function closeUserMenu(returnFocus = false): void {
  if (!userMenuOpen.value) {
    return
  }
  userMenuOpen.value = false
  if (returnFocus) {
    void nextTick(() => userTriggerRef.value?.focus())
  }
}

/**
 * 打开菜单并可选移动焦点：
 * - 'first' / 'last'：Enter/Space/ArrowDown/ArrowUp 打开后聚焦首个/最后一个可用项；
 * - 'none'：鼠标点击打开，焦点留在触发器（菜单项可通过 Tab/方向键进入）。
 */
function openUserMenu(focus: 'first' | 'last' | 'none' = 'none'): void {
  const target =
    focus === 'none'
      ? resolveUserMenuNavigation(userMenuItems.value, -1, 'ArrowDown')
      : resolveUserMenuNavigation(userMenuItems.value, -1, focus === 'first' ? 'ArrowDown' : 'ArrowUp')
  if (target < 0) {
    return
  }
  userMenuOpen.value = true
  activeMenuIndex.value = target
  if (focus !== 'none') {
    void nextTick(() => focusMenuItem(target))
  }
}

function toggleUserMenu(): void {
  if (userMenuOpen.value) {
    closeUserMenu()
  } else {
    openUserMenu('none')
  }
}

function handleUserTriggerKeydown(event: KeyboardEvent): void {
  if (event.key === 'Enter' || event.key === ' ') {
    // 原生 button 的 Enter/Space 会触发 click；这里显式接管，保证打开后焦点进入首个可用菜单项。
    event.preventDefault()
    if (userMenuOpen.value) {
      closeUserMenu()
    } else {
      openUserMenu('first')
    }
    return
  }
  if (event.key === 'ArrowDown') {
    event.preventDefault()
    openUserMenu('first')
    return
  }
  if (event.key === 'ArrowUp') {
    event.preventDefault()
    openUserMenu('last')
    return
  }
  if (event.key === 'Escape') {
    event.preventDefault()
    closeUserMenu()
  }
}

function handleUserMenuKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape') {
    event.preventDefault()
    event.stopPropagation()
    closeUserMenu(true)
    return
  }
  // Tab 不拦截：焦点自然移出菜单，由 wrapper 的 focusout 关闭。
  if (!isUserMenuNavigationKey(event.key)) {
    return
  }
  const target = resolveUserMenuNavigation(userMenuItems.value, activeMenuIndex.value, event.key)
  if (target < 0 || target === activeMenuIndex.value) {
    return
  }
  event.preventDefault()
  activeMenuIndex.value = target
  focusMenuItem(target)
}

function handleUserMenuFocusOut(event: FocusEvent): void {
  if (!userMenuOpen.value) {
    return
  }
  const next = event.relatedTarget as Node | null
  // 焦点在触发器与菜单项之间移动不关闭；relatedTarget 为空（窗口失焦/点击非聚焦区域）交给外部点击逻辑。
  if (next === null || userMenuWrapperRef.value?.contains(next)) {
    return
  }
  closeUserMenu()
}

function handleDocumentPointerDown(event: PointerEvent): void {
  if (!userMenuOpen.value) {
    return
  }
  const target = event.target as Node | null
  if (target && userMenuWrapperRef.value?.contains(target)) {
    return
  }
  closeUserMenu()
}

async function selectUserMenuItem(action: UserMenuAction): Promise<void> {
  const item = userMenuItems.value.find((entry) => entry.action === action)
  if (!item || item.disabled) {
    return
  }
  // 刷新后焦点回到触发器；退出会跳转登录页，不强行回焦。
  closeUserMenu(action === 'refresh')
  await handleUserCommand(action)
}

async function handleUserCommand(action: UserMenuAction): Promise<void> {
  if (action === 'logout') {
    auth.logout()
    ElMessage.success('已退出登录')
    await router.replace({ name: 'login' })
    return
  }
  if (action === 'refresh') {
    if (auth.state.loadingMe) {
      return
    }
    try {
      await auth.loadMe()
      ElMessage.success('已刷新认证信息')
    } catch (error) {
      if (!(error instanceof HttpError && error.status === 401)) {
        if (error instanceof HttpError && error.status === 403) {
          ElMessage.error('当前账号权限已被收回，请重新登录')
          return
        }
        ElMessage.error(errorText(error, '刷新认证信息失败'))
      }
    }
  }
}

onMounted(() => {
  document.addEventListener('pointerdown', handleDocumentPointerDown)
  // 已持有 token 时补齐 /auth/me；401 由全局处理清理会话并跳转登录页。
  if (auth.isAuthenticated() && !auth.state.me && !auth.state.loadingMe) {
    void auth.loadMe().catch(() => undefined)
  }
})

onBeforeUnmount(() => {
  document.removeEventListener('pointerdown', handleDocumentPointerDown)
})
</script>

<template>
  <el-container class="app-shell">
    <el-aside :width="collapsed ? '64px' : '220px'" class="app-aside">
      <div class="brand">
        <div class="brand-mark" aria-hidden="true">cb</div>
        <div v-show="!collapsed" class="brand-text">
          <span class="brand-name">commonbase</span>
          <span class="brand-sub">通用数据中台</span>
        </div>
      </div>

      <el-menu
        :default-active="route.path"
        :default-openeds="defaultOpeneds"
        :collapse="collapsed"
        :collapse-transition="false"
        router
        class="app-menu"
      >
        <SidebarMenuItem v-for="menu in menus" :key="menu.id" :menu="menu" />
      </el-menu>
      <div v-if="!collapsed && menus.length === 0" class="menu-empty">
        {{ auth.state.me ? '当前账号暂无可访问的菜单' : '正在加载菜单…' }}
      </div>

      <div v-if="!collapsed" class="aside-foot">v1 · 数据中台</div>
    </el-aside>

    <el-container class="app-body">
      <el-header class="app-header" height="56px">
        <div class="header-left">
          <el-button
            text
            :icon="collapsed ? Expand : Fold"
            :aria-label="collapsed ? '展开侧边栏' : '收起侧边栏'"
            @click="collapsed = !collapsed"
          />
          <span class="page-title">{{ pageTitle }}</span>
        </div>

        <div class="header-right">
          <el-tag
            v-for="role in roles.slice(0, 2)"
            :key="role"
            type="info"
            effect="plain"
            round
            size="small"
          >
            {{ role }}
          </el-tag>
          <div ref="userMenuWrapperRef" class="user-menu-wrap" @focusout="handleUserMenuFocusOut">
            <button
              id="user-menu-trigger"
              ref="userTriggerRef"
              type="button"
              class="user-trigger"
              aria-haspopup="menu"
              :aria-expanded="userMenuOpen"
              aria-controls="user-menu"
              :aria-label="`用户菜单（${displayName}）`"
              @click="toggleUserMenu"
              @keydown="handleUserTriggerKeydown"
            >
              <el-avatar :size="28" class="user-avatar">{{ avatarText }}</el-avatar>
              <span class="user-name">{{ displayName }}</span>
              <el-icon aria-hidden="true"><ArrowDown /></el-icon>
            </button>
            <div
              v-if="userMenuOpen"
              id="user-menu"
              ref="userMenuRef"
              class="user-menu"
              role="menu"
              aria-labelledby="user-menu-trigger"
              @keydown="handleUserMenuKeydown"
            >
              <button
                v-for="(item, index) in userMenuItems"
                :key="item.action"
                type="button"
                role="menuitem"
                class="user-menu-item"
                :class="{ 'is-danger': item.action === 'logout' }"
                :disabled="item.disabled"
                :aria-disabled="item.disabled || undefined"
                :tabindex="index === activeMenuIndex ? 0 : -1"
                @mouseenter="activeMenuIndex = index"
                @click="selectUserMenuItem(item.action)"
              >
                <el-icon aria-hidden="true"><component :is="userMenuIcon(item.action)" /></el-icon>
                <span>{{ item.label }}</span>
              </button>
            </div>
          </div>
        </div>
      </el-header>

      <el-main class="app-main">
        <el-alert
          v-if="auth.state.storageWarning"
          :title="auth.state.storageWarning"
          type="warning"
          :closable="false"
          show-icon
          class="storage-warning"
        />
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<style scoped>
.app-shell {
  height: 100vh;
}

.app-aside {
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background-color: var(--el-bg-color);
  border-right: 1px solid var(--el-border-color-light);
  transition: width 0.2s ease;
}

.brand {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  gap: 10px;
  height: 56px;
  padding: 0 16px;
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.brand-mark {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border-radius: 8px;
  background-color: var(--el-color-primary);
  color: var(--el-color-white);
  font-size: 15px;
  font-weight: 700;
  letter-spacing: 0.5px;
}

.brand-text {
  display: flex;
  flex-direction: column;
  min-width: 0;
  line-height: 1.2;
}

.brand-name {
  font-size: 15px;
  font-weight: 600;
  white-space: nowrap;
}

.brand-sub {
  margin-top: 2px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  white-space: nowrap;
}

.app-menu {
  flex: 1;
  padding-top: 8px;
  overflow-x: hidden;
  overflow-y: auto;
  border-right: none;
}

.menu-empty {
  padding: 8px 16px;
  color: var(--el-text-color-placeholder);
  font-size: 12px;
  line-height: 1.6;
}

.aside-foot {
  flex-shrink: 0;
  padding: 12px 16px;
  border-top: 1px solid var(--el-border-color-lighter);
  color: var(--el-text-color-placeholder);
  font-size: 12px;
  white-space: nowrap;
}

.app-body {
  min-width: 0;
}

.app-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 16px;
  background-color: var(--el-bg-color);
  border-bottom: 1px solid var(--el-border-color-light);
}

.header-left {
  display: flex;
  align-items: center;
  gap: 8px;
}

.page-title {
  font-size: 16px;
  font-weight: 600;
}

.header-right {
  display: flex;
  align-items: center;
  gap: 8px;
}

.user-menu-wrap {
  position: relative;
}

.user-trigger {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 6px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: var(--el-text-color-primary);
  font: inherit;
  cursor: pointer;
  outline: none;
}

.user-trigger:hover {
  background-color: var(--el-fill-color-light);
}

.user-trigger:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 2px;
}

.user-menu {
  position: absolute;
  top: calc(100% + 6px);
  right: 0;
  z-index: 2000;
  min-width: 190px;
  padding: 4px;
  border: 1px solid var(--el-border-color-light);
  border-radius: 8px;
  background-color: var(--el-bg-color-overlay);
  box-shadow: var(--el-box-shadow-light);
}

.user-menu-item {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 9px 12px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: var(--el-text-color-primary);
  font: inherit;
  font-size: 14px;
  text-align: left;
  white-space: nowrap;
  cursor: pointer;
  outline: none;
}

.user-menu-item:hover:not(:disabled),
.user-menu-item:focus-visible {
  background-color: var(--el-fill-color-light);
}

.user-menu-item:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: -2px;
}

.user-menu-item.is-danger {
  color: var(--el-color-danger);
}

.user-menu-item:disabled {
  color: var(--el-text-color-disabled);
  cursor: not-allowed;
}

.user-avatar {
  background-color: var(--el-color-primary-light-3);
  color: var(--el-color-white);
  font-weight: 600;
}

.user-name {
  max-width: 160px;
  overflow: hidden;
  font-size: 14px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.app-main {
  overflow-y: auto;
  padding: 20px;
  background-color: var(--el-bg-color-page);
}

.storage-warning {
  margin-bottom: 16px;
}

@media (max-width: 768px) {
  .user-name {
    display: none;
  }

  .app-main {
    padding: 12px;
  }
}
</style>
