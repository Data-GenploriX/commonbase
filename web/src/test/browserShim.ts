/**
 * Vitest（node 环境）下的浏览器存储 / storage 事件替身。
 *
 * 为什么不用 jsdom / happy-dom：在 commonbase-dev-node 容器的 Windows 挂载盘上，
 * 两者模块加载分别约 104s / 48s，超过 Vitest worker 的启动上限（60s），会导致
 * 测试根本无法启动。H8（会话来源统一）逻辑只依赖 localStorage/sessionStorage 与
 * window 的 storage 事件，不依赖 DOM 渲染，因此这里以真实语义的最小替身覆盖：
 * - 每个 storage 实例按 key 存取；
 * - 可模拟浏览器禁用存储（访问属性即抛 SecurityError）；
 * - 可模拟配额/只读（setItem/removeItem 抛错，读仍可用）；
 * - localStorage 的 storage 事件按浏览器语义仅由「其他标签页」触发（测试显式派发）。
 */
import { vi } from 'vitest'

import type { StoredSession } from '@/utils/storage'
import { AUTH_STORAGE_KEY } from '@/utils/storage'

type StorageBehavior = 'normal' | 'blocked' | 'readOnly'
type StorageListener = (event: StorageEvent) => void

export interface BrowserShimOptions {
  /** normal：可读写；blocked：访问 window.localStorage 即抛 SecurityError；readOnly：可读但写/删抛配额错误。 */
  localStorage?: StorageBehavior
  /** 同上，作用于 sessionStorage。 */
  sessionStorage?: StorageBehavior
}

export interface StorageEventInit {
  key: string | null
  newValue: string | null
  /** 默认是本替身的 localStorage；传 null 模拟未携带 storageArea 的环境。 */
  storageArea?: Storage | null
}

/** 可检查、可注入失败行为的 Storage 替身。 */
export class StorageDouble {
  private readonly entries = new Map<string, string>()
  private getItemError: Error | null = null
  private setItemError: Error | null = null
  private removeItemError: Error | null = null

  get length(): number {
    return this.entries.size
  }

  clear(): void {
    if (this.removeItemError) {
      throw this.removeItemError
    }
    this.entries.clear()
  }

  getItem(key: string): string | null {
    if (this.getItemError) {
      throw this.getItemError
    }
    return this.entries.has(key) ? (this.entries.get(key) as string) : null
  }

  key(index: number): string | null {
    return [...this.entries.keys()][index] ?? null
  }

  removeItem(key: string): void {
    if (this.removeItemError) {
      throw this.removeItemError
    }
    this.entries.delete(key)
  }

  setItem(key: string, value: string): void {
    if (this.setItemError) {
      throw this.setItemError
    }
    this.entries.set(key, String(value))
  }

  /** 绕过失败注入直接读底层值（断言用）。 */
  peek(key: string): string | null {
    return this.entries.has(key) ? (this.entries.get(key) as string) : null
  }

  /** 绕过失败注入直接写入（准备测试数据用）。 */
  seed(key: string, value: string): void {
    this.entries.set(key, value)
  }

  /** 绕过失败注入直接删除（模拟其他标签页改动底层数据用）。 */
  removeRaw(key: string): void {
    this.entries.delete(key)
  }

  /** 模拟之后 setItem 抛错（配额已满、存储被禁用等）。 */
  failSetItem(error: Error): void {
    this.setItemError = error
  }

  /** 模拟之后 removeItem 抛错。 */
  failRemoveItem(error: Error): void {
    this.removeItemError = error
  }

  /** 模拟之后 getItem 抛错。 */
  failGetItem(error: Error): void {
    this.getItemError = error
  }

  clearFailures(): void {
    this.getItemError = null
    this.setItemError = null
    this.removeItemError = null
  }
}

export interface BrowserShim {
  /** 安装到 globalThis.window 的替身（由 vi.stubGlobal 提供，afterEach 自动清理）。 */
  window: Window
  local: StorageDouble
  session: StorageDouble
  /** 模拟其他标签页写入/移除当前会话并派发 storage 事件。 */
  emitRemoteSession(session: Pick<StoredSession, 'token'> & Partial<StoredSession> | null): void
  /** 派发任意 storage 事件。 */
  emitStorageEvent(init: StorageEventInit): void
}

function securityError(label: string): Error {
  return new DOMException(`${label} is disabled`, 'SecurityError') as unknown as Error
}

function quotaError(): Error {
  return new DOMException('The quota has been exceeded.', 'QuotaExceededError') as unknown as Error
}

function applyBehavior(storage: StorageDouble, behavior: StorageBehavior): void {
  if (behavior === 'readOnly') {
    storage.failSetItem(quotaError())
    storage.failRemoveItem(quotaError())
  }
}

export function installBrowserShim(options: BrowserShimOptions = {}): BrowserShim {
  const localBehavior = options.localStorage ?? 'normal'
  const sessionBehavior = options.sessionStorage ?? 'normal'
  const local = new StorageDouble()
  const session = new StorageDouble()
  applyBehavior(local, localBehavior)
  applyBehavior(session, sessionBehavior)

  const listeners = new Set<StorageListener>()

  const windowDouble = {
    addEventListener(type: string, listener: StorageListener): void {
      if (type === 'storage' && typeof listener === 'function') {
        listeners.add(listener)
      }
    },
    removeEventListener(type: string, listener: StorageListener): void {
      if (type === 'storage') {
        listeners.delete(listener)
      }
    },
  }

  Object.defineProperty(windowDouble, 'localStorage', {
    enumerable: true,
    configurable: true,
    get(): Storage {
      if (localBehavior === 'blocked') {
        throw securityError('localStorage')
      }
      return local as unknown as Storage
    },
  })
  Object.defineProperty(windowDouble, 'sessionStorage', {
    enumerable: true,
    configurable: true,
    get(): Storage {
      if (sessionBehavior === 'blocked') {
        throw securityError('sessionStorage')
      }
      return session as unknown as Storage
    },
  })

  function emitStorageEvent(init: StorageEventInit): void {
    const event = {
      type: 'storage',
      key: init.key,
      newValue: init.newValue,
      oldValue: null,
      storageArea:
        init.storageArea === undefined ? (local as unknown as Storage) : init.storageArea,
      url: 'http://localhost/',
    } as unknown as StorageEvent
    for (const listener of [...listeners]) {
      listener(event)
    }
  }

  function emitRemoteSession(
    next: (Pick<StoredSession, 'token'> & Partial<StoredSession>) | null,
  ): void {
    if (next === null) {
      local.removeRaw(AUTH_STORAGE_KEY)
      emitStorageEvent({
        key: AUTH_STORAGE_KEY,
        newValue: null,
        storageArea: local as unknown as Storage,
      })
      return
    }
    const normalized: StoredSession = {
      token: next.token,
      tokenType: next.tokenType ?? 'Bearer',
      username: next.username ?? '',
    }
    if (typeof next.expiresAt === 'number') {
      normalized.expiresAt = next.expiresAt
    }
    const raw = JSON.stringify(normalized)
    local.seed(AUTH_STORAGE_KEY, raw)
    emitStorageEvent({
      key: AUTH_STORAGE_KEY,
      newValue: raw,
      storageArea: local as unknown as Storage,
    })
  }

  const windowRef = windowDouble as unknown as Window
  vi.stubGlobal('window', windowRef)

  return {
    window: windowRef,
    local,
    session,
    emitRemoteSession,
    emitStorageEvent,
  }
}

/** 测试用：生成一个已 JSON 序列化的会话字符串。 */
export function serializeSession(
  session: Pick<StoredSession, 'token'> & Partial<StoredSession>,
): string {
  return JSON.stringify({
    token: session.token,
    tokenType: session.tokenType ?? 'Bearer',
    username: session.username ?? '',
    ...(typeof session.expiresAt === 'number' ? { expiresAt: session.expiresAt } : {}),
  })
}
