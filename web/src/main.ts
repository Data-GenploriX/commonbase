import { createApp } from 'vue'
import ElementPlus, { ElMessage } from 'element-plus'
import 'element-plus/dist/index.css'

import App from './App.vue'
import router from './router'
import { setForbiddenHandler, setUnauthorizedHandler } from './api/http'
import {
  clearAuthSession,
  setSessionEndedHandler,
  useAuth,
  type SessionEndReason,
} from './stores/auth'
import { installSessionSync, wasSessionExpiredAtStartup } from './utils/session'
import './styles/main.css'

const app = createApp(App)
const auth = useAuth()

app.use(ElementPlus)
app.use(router)

// 会话唯一权威在 utils/session：启动时监听其他标签页的 token 变化 / 退出。
installSessionSync()

function handleSessionEnded(reason?: SessionEndReason): void {
  clearAuthSession()
  if (reason === 'expired') {
    ElMessage.warning('登录已过期，请重新登录')
  }
  const current = router.currentRoute.value
  if (current.name && current.name !== 'login') {
    void router.replace({ name: 'login', query: { redirect: current.fullPath } })
  }
}

// 受保护接口返回 401：清理本地会话并跳回登录页，保留来源地址。
setUnauthorizedHandler(handleSessionEnded)
// 其他标签页退出/清空会话，或 `/me` 403 无法建立身份：本标签同步登出并回到登录页。
setSessionEndedHandler(handleSessionEnded)

/** 权限快照：用于判断 403 后刷新 /me 是否带来角色/权限/菜单变化。 */
function authSnapshot(): string {
  const me = auth.state.me
  return me ? JSON.stringify([me.roles, me.permissions, me.menus]) : ''
}

let forbiddenRefreshRunning = false

/**
 * 业务接口返回 403：权限可能已被管理员调整，刷新 /me 权限缓存；
 * 仅当角色/权限/菜单确实发生变化时提示一次，避免与页面自身的 403 错误提示重复。
 * 401 与 `/me` 403 的清理/跳转由既有处理链负责。
 */
async function refreshAuthAfterForbidden(): Promise<void> {
  if (forbiddenRefreshRunning) {
    return
  }
  forbiddenRefreshRunning = true
  const before = authSnapshot()
  try {
    await auth.loadMe()
  } catch {
    return
  } finally {
    forbiddenRefreshRunning = false
  }
  if (!auth.isAuthenticated() || authSnapshot() === before) {
    return
  }
  ElMessage.warning('账号权限或菜单已更新，请确认后再操作')
}

setForbiddenHandler(() => {
  void refreshAuthAfterForbidden()
})

// 启动时清理了已过期的持久化会话：明确告知用户为何回到登录页。
if (wasSessionExpiredAtStartup()) {
  ElMessage.warning('登录已过期，请重新登录')
}

app.mount('#app')
