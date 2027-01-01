/**
 * 登录会话的唯一权威来源（H8）。
 *
 * - 内存中的当前会话是唯一权威：请求层（api/http.ts）与 UI（stores/auth.ts）都从这里读取，
 *   不再各自解析 localStorage，因此二者不会出现 token / 身份错配。
 * - localStorage 只负责持久化；不可写时降级到 sessionStorage；两者都不可用时退化为
 *   仅当前页面内存会话，并通过写结果与 `sessionPersistenceWarning` 明确告知调用方。
 * - `installSessionSync()` 监听 storage 事件：其他标签页替换或清空 token 时更新内存会话并通知
 *   订阅者，由 auth store 决定刷新 `/me` 或强制重新登录。
 */
import {
  AUTH_STORAGE_KEY,
  getStorageArea,
  isSessionExpired,
  parseStoredSession,
  readPersistedSession,
  removePersistedSession,
  removeSessionStorageCopy,
  writePersistedSession,
} from '@/utils/storage'
import type {
  SessionPersistence,
  SessionWriteResult,
  StoredSession,
} from '@/utils/storage'

export { AUTH_STORAGE_KEY }
export type { SessionPersistence, SessionWriteResult, StoredSession }

/**
 * 变更来源：本标签页内部操作（local）、其他标签页触发的 storage 事件（storage），
 * 或前端按 expiresIn 到期的自动清理（expiry）。
 */
export type SessionChangeSource = 'local' | 'storage' | 'expiry'

export interface SessionChange {
  session: StoredSession | null
  previous: StoredSession | null
  source: SessionChangeSource
}

export type SessionListener = (change: SessionChange) => void

function readInitialSession(): {
  session: StoredSession | null
  persistence: SessionPersistence
  expired: boolean
} {
  const read = readPersistedSession()
  if (read.session && isSessionExpired(read.session)) {
    // 启动时发现已过期的持久化会话：不恢复，并清理两个介质中的副本，避免继续携带过期 token。
    removePersistedSession()
    return { session: null, persistence: 'localStorage', expired: true }
  }
  return {
    session: read.session,
    persistence: read.session ? read.backend : 'localStorage',
    expired: false,
  }
}

const initial = readInitialSession()

/** 启动时是否清理了已过期的持久化会话（用于登录页给出「登录已过期」提示）。 */
export function wasSessionExpiredAtStartup(): boolean {
  return initial.expired
}

/** 当前内存会话（权威）。 */
let currentSession: StoredSession | null = initial.session
/** 当前会话实际所在的持久化介质；无会话时为默认首选介质 localStorage。 */
let currentPersistence: SessionPersistence = initial.persistence

const listeners = new Set<SessionListener>()

function isSameSession(a: StoredSession | null, b: StoredSession | null): boolean {
  if (a === null || b === null) {
    return a === b
  }
  return (
    a.token === b.token &&
    a.tokenType === b.tokenType &&
    a.username === b.username &&
    a.expiresAt === b.expiresAt
  )
}

function notifySessionChange(change: SessionChange): void {
  for (const listener of [...listeners]) {
    listener(change)
  }
}

/** 当前内存会话（只读）。请求层与 UI 都以它为准。 */
export function getSession(): StoredSession | null {
  return currentSession
}

/** 当前内存会话实际所在的持久化介质。 */
export function getSessionPersistence(): SessionPersistence {
  return currentPersistence
}

/** 持久化降级说明；localStorage 正常时返回 null。 */
export function sessionPersistenceWarning(persistence: SessionPersistence): string | null {
  if (persistence === 'sessionStorage') {
    return '浏览器本地存储不可用，登录状态已降级为仅当前标签页有效：新开标签页需重新登录，关闭标签页后登录状态失效'
  }
  if (persistence === 'memory') {
    return '浏览器本地存储与会话存储均不可用，登录状态仅保留在当前页面内存中：刷新或关闭页面后需重新登录'
  }
  return null
}

/**
 * 根据登录响应 expiresIn（秒）计算前端过期时间戳。
 * 缺失/非法/非正数时返回 undefined：不启用前端过期，由后端 401 兜底。
 */
export function expiresAtFromExpiresIn(
  expiresIn: unknown,
  now: number = Date.now(),
): number | undefined {
  if (typeof expiresIn !== 'number' || !Number.isFinite(expiresIn) || expiresIn <= 0) {
    return undefined
  }
  const expiresAt = now + Math.floor(expiresIn * 1000)
  return Number.isSafeInteger(expiresAt) && expiresAt > now ? expiresAt : undefined
}

/** setTimeout 的最大安全延迟（约 24.8 天）；更长的过期时间分段等待。 */
const MAX_TIMER_DELAY_MS = 2_147_483_647

let expiryTimer: ReturnType<typeof setTimeout> | null = null

function clearExpiryTimer(): void {
  if (expiryTimer !== null) {
    clearTimeout(expiryTimer)
    expiryTimer = null
  }
}

/**
 * 按当前会话的 expiresAt 重新安排到期定时器。
 * 每次会话建立、替换、采纳或清理后都会调用，旧定时器随之取消，避免用旧到期时间清理新会话。
 */
function scheduleExpiryTimer(): void {
  clearExpiryTimer()
  const session = currentSession
  const expiresAt = session?.expiresAt
  if (!session || typeof expiresAt !== 'number' || !Number.isFinite(expiresAt)) {
    return
  }
  const delay = expiresAt - Date.now()
  const timer = setTimeout(onExpiryTimer, delay <= 0 ? 0 : Math.min(delay, MAX_TIMER_DELAY_MS))
  // Node（单元测试）下 unref，避免 1 小时定时器阻止进程退出；浏览器 setTimeout 返回数字，无 unref。
  const handle = timer as unknown as { unref?: () => void }
  if (typeof handle.unref === 'function') {
    handle.unref()
  }
  expiryTimer = timer
}

/** 到期处理：仍以当前会话为准；若共享存储中已有更新且未过期的会话则采纳，绝不误清。 */
function onExpiryTimer(): void {
  expiryTimer = null
  const session = currentSession
  const expiresAt = session?.expiresAt
  if (!session || typeof expiresAt !== 'number' || !Number.isFinite(expiresAt)) {
    return
  }
  if (Date.now() < expiresAt) {
    // 分段等待尚未到期，或系统时钟回拨：继续等待剩余时间。
    scheduleExpiryTimer()
    return
  }
  expireSessionIfStillCurrent(session)
}

function expireSessionIfStillCurrent(expired: StoredSession): void {
  if (currentSession !== expired) {
    // 定时器触发前当前会话已切换（例如刚完成重新登录）：只按当前会话重新调度，不清理新会话。
    scheduleExpiryTimer()
    return
  }
  const previous = currentSession
  const previousPersistence = currentPersistence
  // 其他标签页可能刚写入更新会话而 storage 事件尚未派发：先读共享存储，有效则采纳。
  const persisted = readPersistedSession().session
  if (persisted !== null && !isSessionExpired(persisted)) {
    removeSessionStorageCopy()
    currentSession = persisted
    currentPersistence = 'localStorage'
    scheduleExpiryTimer()
    if (!isSameSession(previous, persisted) || previousPersistence !== 'localStorage') {
      notifySessionChange({ session: persisted, previous, source: 'storage' })
    }
    return
  }
  clearExpiryTimer()
  currentSession = null
  currentPersistence = 'localStorage'
  removePersistedSession()
  notifySessionChange({ session: null, previous, source: 'expiry' })
}

/**
 * 401 判定辅助：请求使用的 token 是否已被更新的会话取代（即 401 属于旧会话，应忽略）。
 *
 * 除内存权威会话外，也检查持久化副本：另一标签页可能刚写入新 token，而本标签页的
 * storage 事件尚未派发；此时旧 token 的迟到 401 不能清掉共享存储中的新会话。
 * 该函数只用于 401 清理判定，不参与请求头注入（请求头始终只读取内存会话）。
 */
export function isRequestSessionStale(requestSession: StoredSession | null): boolean {
  const current = currentSession
  if (current !== null && (requestSession === null || current.token !== requestSession.token)) {
    return true
  }
  const persisted = readPersistedSession().session
  if (
    persisted !== null &&
    (requestSession === null || persisted.token !== requestSession.token)
  ) {
    return true
  }
  return false
}

/** 订阅会话变更；返回取消订阅函数。 */
export function subscribeSession(listener: SessionListener): () => void {
  listeners.add(listener)
  return () => {
    listeners.delete(listener)
  }
}

/**
 * 设置内存会话并持久化。
 * 即使持久化失败，内存会话也会生效；结果中的 backend/persisted/degraded 明确反映真实情况。
 */
export function setSession(input: StoredSession): SessionWriteResult {
  if (typeof input.token !== 'string' || input.token.length === 0) {
    throw new Error('setSession 需要非空 token')
  }
  const next: StoredSession = {
    token: input.token,
    tokenType: input.tokenType.length > 0 ? input.tokenType : 'Bearer',
    username: input.username,
  }
  if (typeof input.expiresAt === 'number' && Number.isFinite(input.expiresAt)) {
    next.expiresAt = input.expiresAt
  }
  const previous = currentSession
  const result = writePersistedSession(next)
  currentSession = result.session
  currentPersistence = result.backend
  scheduleExpiryTimer()
  if (!isSameSession(previous, currentSession)) {
    notifySessionChange({ session: currentSession, previous, source: 'local' })
  }
  return result
}

/** 清理内存会话与两个存储介质中的副本。 */
export function clearSession(): void {
  const previous = currentSession
  clearExpiryTimer()
  currentSession = null
  currentPersistence = 'localStorage'
  removePersistedSession()
  if (previous !== null) {
    notifySessionChange({ session: null, previous, source: 'local' })
  }
}

function isLocalStorageEvent(event: StorageEvent): boolean {
  const local = getStorageArea('localStorage')
  // 部分环境/测试构造的 StorageEvent 可能不带 storageArea（null），此时按 localStorage 处理；
  // sessionStorage 的 storage 事件只属于当前标签页，不参与跨标签同步，直接忽略。
  if (event.storageArea !== null && event.storageArea !== local) {
    return false
  }
  return true
}

/**
 * 处理 storage 事件：以共享的 localStorage 为准更新内存会话。
 * - 其他标签页写入新 token：采纳新会话并通知（auth store 会据此刷新 /me）；
 * - 其他标签页移除会话或调用 storage.clear()：同步为未登录并清理降级副本。
 */
export function syncSessionFromStorageEvent(event: StorageEvent): void {
  if (event.key !== null && event.key !== AUTH_STORAGE_KEY) {
    return
  }
  if (!isLocalStorageEvent(event)) {
    return
  }

  const previous = currentSession
  const previousPersistence = currentPersistence

  // key === null 表示 localStorage.clear()，共享会话同样已不存在。
  const next = event.key === null ? null : parseStoredSession(event.newValue)
  const nextExpired = next !== null && isSessionExpired(next)

  if (next === null || nextExpired) {
    clearExpiryTimer()
    currentSession = null
    currentPersistence = 'localStorage'
    if (nextExpired) {
      // 共享存储里的会话本身已过期：清理两个介质中的副本，避免刷新后再次载入过期 token。
      removePersistedSession()
    } else {
      removeSessionStorageCopy()
    }
    if (previous !== null) {
      // 其他标签页写入的会话本身已过期时按 expiry 处理，便于提示「登录已过期」。
      notifySessionChange({ session: null, previous, source: nextExpired ? 'expiry' : 'storage' })
    }
    return
  }

  // 采纳共享存储中的会话；本标签若残留 sessionStorage 降级副本，已被共享会话取代。
  removeSessionStorageCopy()
  currentSession = next
  currentPersistence = 'localStorage'
  scheduleExpiryTimer()
  if (!isSameSession(previous, next) || previousPersistence !== 'localStorage') {
    notifySessionChange({ session: next, previous, source: 'storage' })
  }
}

/**
 * 开始监听其他标签页的 storage 事件；返回解绑函数。
 * 由 main.ts 在应用启动时调用（显式安装，避免单元测试与 SSR 的导入副作用）。
 */
export function installSessionSync(): () => void {
  if (typeof window === 'undefined') {
    return () => undefined
  }
  const handler = (event: StorageEvent): void => {
    syncSessionFromStorageEvent(event)
  }
  window.addEventListener('storage', handler)
  return () => {
    window.removeEventListener('storage', handler)
  }
}

// 模块加载时若从持久化恢复了带 expiresAt 的会话，立即安排到期清理；无 expiresAt 的旧会话不安排。
scheduleExpiryTimer()
