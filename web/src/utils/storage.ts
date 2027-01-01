/**
 * 登录会话的底层持久化工具。
 *
 * 本模块只负责「浏览器存储介质」的读写与降级，不持有内存会话。
 * 请求层（api/http.ts）与 UI 状态（stores/auth.ts）都不得直接调用这里，
 * 必须通过 `@/utils/session` 使用唯一权威的内存会话。
 */
export interface StoredSession {
  token: string
  tokenType: string
  username: string
  /**
   * 会话过期时间（Unix epoch 毫秒），由登录响应 expiresIn 计算。
   * 缺省表示旧版会话/后端未提供 expiresIn：不启用前端定时过期，由后端 401 兜底。
   */
  expiresAt?: number
}

/** 会话持久化介质：localStorage（正常）→ sessionStorage（降级）→ memory（仅当前页面内存）。 */
export type SessionPersistence = 'localStorage' | 'sessionStorage' | 'memory'

export const AUTH_STORAGE_KEY = 'commonbase.auth.session'

const DEFAULT_TOKEN_TYPE = 'Bearer'

export type StorageKind = 'localStorage' | 'sessionStorage'

export interface SessionReadResult {
  session: StoredSession | null
  backend: 'localStorage' | 'sessionStorage'
}

export interface SessionWriteResult {
  session: StoredSession
  /** 实际承载会话的介质；'memory' 表示两个 storage 均不可写，仅内存会话有效。 */
  backend: SessionPersistence
  /** 是否写入可跨刷新保留的浏览器存储。 */
  persisted: boolean
  /** localStorage 不可用，已发生降级（sessionStorage 或 memory）。 */
  degraded: boolean
}

/**
 * 取得指定存储介质。浏览器禁用存储时，访问 window.localStorage / window.sessionStorage
 * 本身也可能抛出 SecurityError，因此这里必须包一层 try/catch。
 */
export function getStorageArea(kind: StorageKind): Storage | null {
  if (typeof window === 'undefined') {
    return null
  }
  try {
    return window[kind] ?? null
  } catch {
    return null
  }
}

function normalizeSession(
  token: string,
  tokenType: unknown,
  username: unknown,
  expiresAt: unknown,
): StoredSession {
  const session: StoredSession = {
    token,
    tokenType:
      typeof tokenType === 'string' && tokenType.length > 0 ? tokenType : DEFAULT_TOKEN_TYPE,
    username: typeof username === 'string' ? username : '',
  }
  if (typeof expiresAt === 'number' && Number.isFinite(expiresAt)) {
    session.expiresAt = expiresAt
  }
  return session
}

/**
 * 会话是否已过期。仅当持久化会话带有合法 expiresAt 且已到期时返回 true；
 * 无 expiresAt 的旧会话不在此处判定过期（由后端 401 处理）。
 */
export function isSessionExpired(
  session: Pick<StoredSession, 'expiresAt'> | null | undefined,
  now: number = Date.now(),
): boolean {
  const expiresAt = session?.expiresAt
  return typeof expiresAt === 'number' && Number.isFinite(expiresAt) && expiresAt <= now
}

/** 解析持久化 JSON；损坏、缺 token 或非对象一律视为无会话。 */
export function parseStoredSession(raw: string | null | undefined): StoredSession | null {
  if (typeof raw !== 'string' || raw.length === 0) {
    return null
  }
  try {
    const parsed: unknown = JSON.parse(raw)
    if (typeof parsed !== 'object' || parsed === null || Array.isArray(parsed)) {
      return null
    }
    const record = parsed as Record<string, unknown>
    if (typeof record.token !== 'string' || record.token.length === 0) {
      return null
    }
    return normalizeSession(record.token, record.tokenType, record.username, record.expiresAt)
  } catch {
    return null
  }
}

function readFromStorage(kind: StorageKind): StoredSession | null {
  const area = getStorageArea(kind)
  if (!area) {
    return null
  }
  try {
    return parseStoredSession(area.getItem(AUTH_STORAGE_KEY))
  } catch {
    return null
  }
}

function removeFromStorage(kind: StorageKind): void {
  const area = getStorageArea(kind)
  if (!area) {
    return
  }
  try {
    area.removeItem(AUTH_STORAGE_KEY)
  } catch {
    // 存储不可写/不可读时忽略：内存会话仍由 session.ts 负责清理。
  }
}

/**
 * 读取持久化会话：localStorage 优先，其次 sessionStorage（降级副本）。
 * 仅用于启动时恢复内存会话与 storage 事件同步，不能作为请求/UI 的实时来源。
 */
export function readPersistedSession(): SessionReadResult {
  const local = readFromStorage('localStorage')
  if (local) {
    return { session: local, backend: 'localStorage' }
  }
  const fallback = readFromStorage('sessionStorage')
  if (fallback) {
    return { session: fallback, backend: 'sessionStorage' }
  }
  return { session: null, backend: 'localStorage' }
}

/**
 * 持久化会话。
 *
 * 1. 优先写 localStorage；
 * 2. 写入失败（禁用 / 配额）时先移除旧值，避免刷新后读到旧 token，再降级写 sessionStorage；
 * 3. 两者都不可写时返回 `backend: 'memory'`、`persisted: false`，由调用方明确提示，
 *    不把「仅内存有效」伪装成持久化成功。
 */
export function writePersistedSession(session: StoredSession): SessionWriteResult {
  const payload = JSON.stringify(session)

  const local = getStorageArea('localStorage')
  if (local) {
    try {
      local.setItem(AUTH_STORAGE_KEY, payload)
      // localStorage 写入成功：清掉降级期间可能残留在 sessionStorage 的旧副本。
      removeFromStorage('sessionStorage')
      return { session, backend: 'localStorage', persisted: true, degraded: false }
    } catch {
      try {
        local.removeItem(AUTH_STORAGE_KEY)
      } catch {
        // 无法移除旧的本地副本时仍继续降级；当前标签页以内存会话为准。
      }
    }
  }

  const fallbackArea = getStorageArea('sessionStorage')
  if (fallbackArea) {
    try {
      fallbackArea.setItem(AUTH_STORAGE_KEY, payload)
      return { session, backend: 'sessionStorage', persisted: true, degraded: true }
    } catch {
      // 继续降级为仅内存。
    }
  }

  return { session, backend: 'memory', persisted: false, degraded: true }
}

/** 清理两个存储介质中的会话副本（退出登录、401 清理、其他标签页清空会话时使用）。 */
export function removePersistedSession(): void {
  removeFromStorage('localStorage')
  removeFromStorage('sessionStorage')
}

/** 只清理 sessionStorage 降级副本（localStorage 会话成为权威或已清除时使用）。 */
export function removeSessionStorageCopy(): void {
  removeFromStorage('sessionStorage')
}
