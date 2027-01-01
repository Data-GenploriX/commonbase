import { reactive } from 'vue'

import {
  fetchCurrentUser,
  login as loginRequest,
  type LoginResponse,
} from '@/api/auth'
import { HttpError } from '@/api/http'
import type { MeResponse, MenuNode } from '@/types/api'
import {
  clearSession,
  expiresAtFromExpiresIn,
  getSession,
  getSessionPersistence,
  setSession,
  sessionPersistenceWarning,
  subscribeSession,
  type SessionChange,
  type SessionPersistence,
  type SessionWriteResult,
  type StoredSession,
} from '@/utils/session'

export type { MeResponse, MenuNode } from '@/types/api'

interface AuthState {
  token: string
  tokenType: string
  username: string
  displayName: string
  me: MeResponse | null
  loadingMe: boolean
  /** 当前会话实际所在的持久化介质；'memory' 表示仅当前页面内存可用。 */
  sessionPersistence: SessionPersistence
  /** 持久化降级提示；localStorage 正常时为 null。 */
  storageWarning: string | null
}

const stored = getSession()
const initialPersistence = getSessionPersistence()

/**
 * UI 状态是内存会话（utils/session）的响应式镜像：
 * token/tokenType/username 始终由会话变更订阅同步，me 等身份/权限数据随会话代际失效。
 */
const internalState = reactive<AuthState>({
  token: stored?.token ?? '',
  tokenType: stored?.tokenType ?? 'Bearer',
  username: stored?.username ?? '',
  displayName: stored?.username ?? '',
  me: null,
  loadingMe: false,
  sessionPersistence: stored ? initialPersistence : 'localStorage',
  storageWarning: stored ? sessionPersistenceWarning(initialPersistence) : null,
})

let pendingMe: Promise<MeResponse | null> | null = null
/** 会话代际：每次成功登录、切换会话或清理会话时自增，用于丢弃旧会话在途的 /me 响应。 */
let sessionEpoch = 0

/** 会话被外部结束的原因：前端按 expiresIn 到期（expired），或其他标签页退出/`/me` 403 等。 */
export type SessionEndReason = 'expired'

/** 由 main.ts 注册：其他标签页退出/清空会话、会话到期，或 `/me` 403 无法建立身份时回到登录页。 */
let sessionEndedHandler: ((reason?: SessionEndReason) => void) | null = null

export function setSessionEndedHandler(handler: ((reason?: SessionEndReason) => void) | null): void {
  sessionEndedHandler = handler
}

function applySessionPersistence(persistence: SessionPersistence): void {
  internalState.sessionPersistence = persistence
  internalState.storageWarning = sessionPersistenceWarning(persistence)
}

/** 只重置本标签页的 UI 状态与代际，不触碰权威会话（由调用方决定是否 clearSession）。 */
function resetAuthState(): void {
  sessionEpoch += 1
  pendingMe = null
  internalState.token = ''
  internalState.tokenType = 'Bearer'
  internalState.username = ''
  internalState.displayName = ''
  internalState.me = null
  internalState.loadingMe = false
  internalState.sessionPersistence = 'localStorage'
  internalState.storageWarning = null
}

function persistSession(): void {
  if (!internalState.token) {
    clearSession()
    return
  }
  // /me 回填 username 后重新持久化时，必须保留登录响应 expiresIn 计算出的过期时间。
  const current = getSession()
  const result = setSession({
    token: internalState.token,
    tokenType: internalState.tokenType,
    username: internalState.username,
    ...(current?.expiresAt !== undefined ? { expiresAt: current.expiresAt } : {}),
  })
  applySessionPersistence(result.backend)
}

/** 清理内存与持久化存储中的登录会话。 */
export function clearAuthSession(): void {
  resetAuthState()
  clearSession()
}

/**
 * 会话变更订阅：处理本标签页外部清理（如 http 401 清理）与其他标签页的 storage 同步。
 * - 其他标签页替换 token：采纳新 token，作废旧 /me，并立即重新加载 /me，确保 UI 身份/权限与请求 token 一致；
 * - 其他标签页退出/清空会话：清空本标签页状态并通知跳转登录页；
 * - 同一 token 的元信息变化：只同步 username/tokenType，不重复请求 /me。
 */
function handleSessionChange(change: SessionChange): void {
  const next = change.session

  if (!next) {
    const hadSession = internalState.token.length > 0 || internalState.me !== null
    if (hadSession) {
      resetAuthState()
    }
    if (change.source === 'expiry') {
      // 前端定时到期清理：与跨标签页登出一致，清空 UI 并通知回到登录页（附带「登录已过期」提示）。
      if (hadSession) {
        sessionEndedHandler?.('expired')
      }
      return
    }
    // 401 触发的本地清理由 http 的 unauthorizedHandler 统一跳转；这里只处理跨标签页登出。
    if (change.source === 'storage' && hadSession) {
      sessionEndedHandler?.()
    }
    return
  }

  if (next.token !== internalState.token) {
    // 其他标签页替换了 token（或外部直接设置了会话）：递增代际，使旧会话在途 /me 结果作废。
    sessionEpoch += 1
    pendingMe = null
    internalState.token = next.token
    internalState.tokenType = next.tokenType || 'Bearer'
    internalState.username = next.username
    internalState.displayName = next.username
    internalState.me = null
    internalState.loadingMe = false
    applySessionPersistence(getSessionPersistence())
    void loadMe().catch(() => undefined)
    return
  }

  // 同一 token：只同步元信息（例如 /me 回填 username 后持久化，另一个标签页收到 storage 事件）。
  internalState.tokenType = next.tokenType || internalState.tokenType
  internalState.username = next.username || internalState.username
  if (!internalState.me) {
    internalState.displayName = next.username || internalState.displayName
  }
  applySessionPersistence(getSessionPersistence())
}

async function login(username: string, password: string): Promise<SessionWriteResult> {
  const response: LoginResponse = await loginRequest({ username, password })
  if (!response || typeof response.token !== 'string' || response.token.length === 0) {
    throw new Error('登录响应缺少 token 字段，请检查后端接口实现')
  }

  const next: StoredSession = {
    token: response.token,
    tokenType:
      typeof response.tokenType === 'string' && response.tokenType.length > 0
        ? response.tokenType
        : 'Bearer',
    username:
      typeof response.username === 'string' && response.username.length > 0
        ? response.username
        : username,
  }
  // 使用登录响应的 expiresIn（秒）持久化过期时间；缺失/非法时不启用前端过期，由后端 401 兜底。
  const expiresAt = expiresAtFromExpiresIn(response.expiresIn)
  if (expiresAt !== undefined) {
    next.expiresAt = expiresAt
  }

  // 新会话开始：递增代际使旧会话在途的 /me 响应失效，并清掉旧请求留下的加载状态。
  sessionEpoch += 1
  pendingMe = null
  internalState.token = next.token
  internalState.tokenType = next.tokenType
  internalState.username = next.username
  internalState.displayName = next.username
  internalState.me = null
  internalState.loadingMe = false

  // 内存会话（权威）立即生效；持久化失败不抛错，但会通过返回值/状态明确降级，不伪装成功。
  const result = setSession(next)
  applySessionPersistence(result.backend)
  return result
}

function logout(): void {
  clearAuthSession()
}

/**
 * 加载 /auth/me（角色、权限、菜单树）。并发调用共享同一个请求。
 * 会话已被清理或切换时不再以旧 token 发起请求。
 */
function loadMe(): Promise<MeResponse | null> {
  const session = getSession()
  if (!internalState.token || !session || session.token !== internalState.token) {
    return Promise.resolve(null)
  }
  if (pendingMe) {
    return pendingMe
  }
  const epoch = sessionEpoch
  const requestToken = session.token
  internalState.loadingMe = true
  const task = (async (): Promise<MeResponse | null> => {
    try {
      const me = normalizeMe(await fetchCurrentUser())
      // 请求期间会话已变化（退出登录 / 切换账号 / 重新登录 / 另一标签页替换 token）时，丢弃过期结果。
      if (epoch !== sessionEpoch || internalState.token !== requestToken) {
        return null
      }
      internalState.me = me
      if (me.username) {
        internalState.username = me.username
      }
      internalState.displayName = me.displayName || me.username || internalState.username
      persistSession()
      return me
    } catch (error) {
      // `/me` 403：账号仍持有 token 但已被收回访问权（角色/权限变化、账号被限制）。
      // 无法建立可信身份时清理会话并通知回到登录页；401 仍由 http 的全局处理器负责。
      if (error instanceof HttpError && error.status === 403 && epoch === sessionEpoch) {
        resetAuthState()
        clearSession()
        sessionEndedHandler?.()
      }
      throw error
    } finally {
      // 旧会话的请求不得改动新会话的加载状态与共享中的 pending 请求。
      if (epoch === sessionEpoch) {
        internalState.loadingMe = false
        pendingMe = null
      }
    }
  })()
  pendingMe = task
  return task
}

function normalizeMenu(raw: unknown): MenuNode | null {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) {
    return null
  }
  const record = raw as Record<string, unknown>
  const children = Array.isArray(record.children)
    ? record.children
        .map((child) => normalizeMenu(child))
        .filter((child): child is MenuNode => child !== null)
    : []
  children.sort((a, b) => a.sortOrder - b.sortOrder)
  return {
    id: typeof record.id === 'number' ? record.id : Number(record.id) || 0,
    parentId: typeof record.parentId === 'number' ? record.parentId : null,
    code: typeof record.code === 'string' ? record.code : '',
    name: typeof record.name === 'string' ? record.name : '',
    type: typeof record.type === 'string' ? record.type : 'MENU',
    path: typeof record.path === 'string' && record.path.length > 0 ? record.path : null,
    sortOrder: typeof record.sortOrder === 'number' ? record.sortOrder : 0,
    children,
  }
}

function normalizeStringArray(raw: unknown): string[] {
  return Array.isArray(raw)
    ? raw.filter((item): item is string => typeof item === 'string')
    : []
}

/** 按 /me 契约做字段归一化，缺失字段给安全默认值。 */
function normalizeMe(raw: unknown): MeResponse {
  const record =
    raw && typeof raw === 'object' && !Array.isArray(raw)
      ? (raw as Record<string, unknown>)
      : {}
  const menus = Array.isArray(record.menus)
    ? record.menus
        .map((menu) => normalizeMenu(menu))
        .filter((menu): menu is MenuNode => menu !== null)
    : []
  menus.sort((a, b) => a.sortOrder - b.sortOrder)
  return {
    id: typeof record.id === 'number' ? record.id : Number(record.id) || 0,
    username: typeof record.username === 'string' ? record.username : '',
    displayName: typeof record.displayName === 'string' ? record.displayName : '',
    enabled: record.enabled !== false,
    roles: normalizeStringArray(record.roles),
    permissions: normalizeStringArray(record.permissions),
    menus,
  }
}

const state = internalState

function isAuthenticated(): boolean {
  return internalState.token.length > 0
}

/**
 * 权限判断：只以 /me.permissions 为准。
 * 后端对 ADMIN 的“全部权限”仅包含当前启用的资源（禁用资源不会授予），且已在 /me.permissions 中下发；
 * 前端不再对 ADMIN 做全权限特判，避免出现后端已禁用/未授予而前端仍放行的不一致。
 */
function hasPermission(code: string): boolean {
  const me = internalState.me
  if (!me) {
    return false
  }
  return me.permissions.includes(code)
}

function hasAnyPermission(codes: string[]): boolean {
  return codes.some((code) => hasPermission(code))
}

/** 角色判断（如 assign-role / assign-resource 需要同时具备 ADMIN 角色）。 */
function hasRole(code: string): boolean {
  const me = internalState.me
  if (!me) {
    return false
  }
  return me.roles.includes(code)
}

function getMenus(): MenuNode[] {
  return internalState.me?.menus ?? []
}

// 模块加载即订阅会话变更：http 401 清理与其他标签页的 storage 同步都会经过这里。
subscribeSession(handleSessionChange)

/**
 * 认证状态与动作的轻量实现（不引入 Pinia）。
 */
export function useAuth() {
  return {
    state,
    isAuthenticated,
    login,
    logout,
    clearSession: clearAuthSession,
    loadMe,
    hasPermission,
    hasAnyPermission,
    hasRole,
    getMenus,
  }
}
