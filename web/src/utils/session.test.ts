import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { installBrowserShim, serializeSession, type BrowserShim } from '@/test/browserShim'
import { AUTH_STORAGE_KEY } from '@/utils/storage'

const alice = { token: 'token-alice', tokenType: 'Bearer', username: 'alice' }
const bob = { token: 'token-bob', tokenType: 'Bearer', username: 'bob' }

let shim: BrowserShim

beforeEach(() => {
  vi.resetModules()
  shim = installBrowserShim()
})

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('utils/session 会话权威', () => {
  it('启动时从 localStorage 恢复内存会话（刷新场景）', async () => {
    shim.local.seed(AUTH_STORAGE_KEY, serializeSession(alice))

    const session = await import('@/utils/session')

    expect(session.getSession()).toEqual(alice)
    expect(session.getSessionPersistence()).toBe('localStorage')
    expect(session.sessionPersistenceWarning('localStorage')).toBeNull()
  })

  it('setSession 写入内存权威与 localStorage，并通知订阅者', async () => {
    const session = await import('@/utils/session')
    const listener = vi.fn()
    session.subscribeSession(listener)

    const result = session.setSession(alice)

    expect(result).toMatchObject({ backend: 'localStorage', persisted: true, degraded: false })
    expect(session.getSession()).toEqual(alice)
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBe(serializeSession(alice))
    expect(listener).toHaveBeenCalledTimes(1)
    expect(listener).toHaveBeenLastCalledWith({ session: alice, previous: null, source: 'local' })

    const second = session.setSession(bob)

    expect(second).toMatchObject({ backend: 'localStorage', persisted: true, degraded: false })
    expect(session.getSession()).toEqual(bob)
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBe(serializeSession(bob))
    expect(listener).toHaveBeenCalledTimes(2)
    expect(listener).toHaveBeenLastCalledWith({ session: bob, previous: alice, source: 'local' })
  })

  it('setSession 拒绝空 token，不污染当前会话', async () => {
    const session = await import('@/utils/session')

    expect(() =>
      session.setSession({ token: '', tokenType: 'Bearer', username: 'nobody' }),
    ).toThrow('非空 token')
    expect(session.getSession()).toBeNull()
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBeNull()
  })

  it('损坏的持久化数据不会导致启动失败', async () => {
    shim.local.seed(AUTH_STORAGE_KEY, '{not-json')

    const session = await import('@/utils/session')

    expect(session.getSession()).toBeNull()
    expect(session.getSessionPersistence()).toBe('localStorage')
  })

  it('localStorage 被禁用时降级 sessionStorage，刷新后仍可恢复，并给出降级提示', async () => {
    shim = installBrowserShim({ localStorage: 'blocked' })
    const session = await import('@/utils/session')

    const result = session.setSession(alice)

    expect(result).toMatchObject({ backend: 'sessionStorage', persisted: true, degraded: true })
    expect(session.getSession()).toEqual(alice)
    expect(session.getSessionPersistence()).toBe('sessionStorage')
    expect(shim.session.peek(AUTH_STORAGE_KEY)).toBe(serializeSession(alice))
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBeNull()
    expect(session.sessionPersistenceWarning('sessionStorage')).toContain('仅当前标签页')

    // 模拟刷新：重新加载模块，内存会话应能从 sessionStorage 降级副本恢复。
    vi.resetModules()
    const reloaded = await import('@/utils/session')

    expect(reloaded.getSession()).toEqual(alice)
    expect(reloaded.getSessionPersistence()).toBe('sessionStorage')
    expect(reloaded.sessionPersistenceWarning(reloaded.getSessionPersistence())).toContain(
      '仅当前标签页',
    )
  })

  it('localStorage 写入失败（配额）时移除旧 token 并降级 sessionStorage，不残留旧会话', async () => {
    shim.local.seed(AUTH_STORAGE_KEY, serializeSession(alice))
    shim.local.failSetItem(
      new DOMException('quota exceeded', 'QuotaExceededError') as unknown as Error,
    )
    const session = await import('@/utils/session')
    // 启动时仍可读取旧的 localStorage 会话。
    expect(session.getSession()).toEqual(alice)

    const result = session.setSession(bob)

    expect(result).toMatchObject({ backend: 'sessionStorage', persisted: true, degraded: true })
    // 旧 localStorage 值已移除，避免刷新后读到旧 token；新会话落在 sessionStorage。
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBeNull()
    expect(shim.session.peek(AUTH_STORAGE_KEY)).toBe(serializeSession(bob))

    vi.resetModules()
    const reloaded = await import('@/utils/session')
    expect(reloaded.getSession()).toEqual(bob)
    expect(reloaded.getSessionPersistence()).toBe('sessionStorage')
  })

  it('localStorage 与 sessionStorage 都不可用时会话仅保留在内存，并明确报告未持久化', async () => {
    shim = installBrowserShim({ localStorage: 'blocked', sessionStorage: 'blocked' })
    const session = await import('@/utils/session')

    const result = session.setSession(alice)

    expect(result).toMatchObject({ backend: 'memory', persisted: false, degraded: true })
    expect(session.getSession()).toEqual(alice)
    expect(session.getSessionPersistence()).toBe('memory')
    expect(session.sessionPersistenceWarning('memory')).toContain('刷新或关闭页面后需重新登录')
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBeNull()
    expect(shim.session.peek(AUTH_STORAGE_KEY)).toBeNull()
  })

  it('clearSession 清理内存与两个存储，并通知订阅者', async () => {
    const session = await import('@/utils/session')
    session.setSession(alice)
    shim.session.seed(AUTH_STORAGE_KEY, serializeSession(alice))
    const listener = vi.fn()
    session.subscribeSession(listener)

    session.clearSession()

    expect(session.getSession()).toBeNull()
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBeNull()
    expect(shim.session.peek(AUTH_STORAGE_KEY)).toBeNull()
    expect(listener).toHaveBeenCalledTimes(1)
    expect(listener).toHaveBeenLastCalledWith({ session: null, previous: alice, source: 'local' })
  })

  it('其他标签页替换 token：采纳共享会话、清理降级副本并通知 source=storage', async () => {
    const session = await import('@/utils/session')
    const stop = session.installSessionSync()
    try {
      session.setSession(alice)
      shim.session.seed(AUTH_STORAGE_KEY, serializeSession(alice))
      const listener = vi.fn()
      session.subscribeSession(listener)

      shim.emitRemoteSession(bob)

      expect(session.getSession()).toEqual(bob)
      expect(session.getSessionPersistence()).toBe('localStorage')
      expect(shim.session.peek(AUTH_STORAGE_KEY)).toBeNull()
      expect(listener).toHaveBeenCalledTimes(1)
      expect(listener).toHaveBeenLastCalledWith({ session: bob, previous: alice, source: 'storage' })
    } finally {
      stop()
    }
  })

  it('其他标签页退出（移除会话）：清空内存会话并清理降级副本', async () => {
    const session = await import('@/utils/session')
    const stop = session.installSessionSync()
    try {
      session.setSession(alice)
      shim.session.seed(AUTH_STORAGE_KEY, serializeSession(alice))
      const listener = vi.fn()
      session.subscribeSession(listener)

      shim.emitRemoteSession(null)

      expect(session.getSession()).toBeNull()
      expect(shim.local.peek(AUTH_STORAGE_KEY)).toBeNull()
      expect(shim.session.peek(AUTH_STORAGE_KEY)).toBeNull()
      expect(listener).toHaveBeenCalledTimes(1)
      expect(listener).toHaveBeenLastCalledWith({ session: null, previous: alice, source: 'storage' })
    } finally {
      stop()
    }
  })

  it('storage 事件过滤：忽略其他 key、sessionStorage 事件与相同 token', async () => {
    const session = await import('@/utils/session')
    const stop = session.installSessionSync()
    try {
      session.setSession(alice)
      const listener = vi.fn()
      session.subscribeSession(listener)

      shim.emitStorageEvent({ key: 'other.key', newValue: 'x' })
      shim.emitStorageEvent({
        key: AUTH_STORAGE_KEY,
        newValue: serializeSession(bob),
        storageArea: shim.session as unknown as Storage,
      })
      shim.emitStorageEvent({ key: AUTH_STORAGE_KEY, newValue: serializeSession(alice) })

      expect(session.getSession()).toEqual(alice)
      expect(listener).not.toHaveBeenCalled()

      shim.emitRemoteSession(bob)
      expect(session.getSession()).toEqual(bob)
      expect(listener).toHaveBeenCalledTimes(1)
    } finally {
      stop()
    }
  })

  it('isRequestSessionStale：内存会话或持久化副本存在不同 token 时判定为旧会话', async () => {
    const session = await import('@/utils/session')

    expect(session.isRequestSessionStale(null)).toBe(false)

    session.setSession(alice)
    expect(session.isRequestSessionStale(alice)).toBe(false)
    expect(session.isRequestSessionStale(null)).toBe(true)
    expect(session.isRequestSessionStale(bob)).toBe(true)

    // 另一标签页刚写入新 token、内存尚未同步时，旧请求也应判定为 stale。
    shim.local.seed(AUTH_STORAGE_KEY, serializeSession(bob))
    expect(session.isRequestSessionStale(alice)).toBe(true)

    // 存储被清空但内存仍是 alice：请求 alice 不算 stale，当前会话的 401 应正常清理。
    shim.local.removeRaw(AUTH_STORAGE_KEY)
    expect(session.isRequestSessionStale(alice)).toBe(false)
  })

  it('installSessionSync 解绑后不再处理 storage 事件', async () => {
    const session = await import('@/utils/session')
    session.setSession(alice)
    const stop = session.installSessionSync()

    shim.emitRemoteSession(bob)
    expect(session.getSession()).toEqual(bob)

    stop()
    shim.emitRemoteSession({ token: 'token-carol', username: 'carol' })
    expect(session.getSession()).toEqual(bob)
  })
})

describe('utils/session 会话过期（expiresIn → expiresAt）', () => {
  const NOW = Date.parse('2026-12-31T12:00:00Z')

  function expiring(token: string, expiresAt: number, username = token) {
    return { token, tokenType: 'Bearer', username, expiresAt }
  }

  it('expiresAtFromExpiresIn：正数秒转毫秒时间戳；缺失/非法/非正数不启用前端过期', async () => {
    const session = await import('@/utils/session')

    expect(session.expiresAtFromExpiresIn(3600, NOW)).toBe(NOW + 3_600_000)
    expect(session.expiresAtFromExpiresIn(0.5, NOW)).toBe(NOW + 500)
    expect(session.expiresAtFromExpiresIn(undefined, NOW)).toBeUndefined()
    expect(session.expiresAtFromExpiresIn(0, NOW)).toBeUndefined()
    expect(session.expiresAtFromExpiresIn(-5, NOW)).toBeUndefined()
    expect(session.expiresAtFromExpiresIn('3600', NOW)).toBeUndefined()
    expect(session.expiresAtFromExpiresIn(Number.NaN, NOW)).toBeUndefined()
    expect(session.expiresAtFromExpiresIn(Number.POSITIVE_INFINITY, NOW)).toBeUndefined()
  })

  it('启动时丢弃并清理已过期的持久化会话，同时标记 startup expired', async () => {
    vi.useFakeTimers()
    vi.setSystemTime(NOW)
    shim.local.seed(AUTH_STORAGE_KEY, serializeSession(expiring('token-alice', NOW - 1)))
    shim.session.seed(AUTH_STORAGE_KEY, serializeSession(expiring('token-alice', NOW - 1)))

    const session = await import('@/utils/session')

    expect(session.getSession()).toBeNull()
    expect(session.wasSessionExpiredAtStartup()).toBe(true)
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBeNull()
    expect(shim.session.peek(AUTH_STORAGE_KEY)).toBeNull()
  })

  it('启动时未过期的持久化会话会恢复，wasSessionExpiredAtStartup=false', async () => {
    vi.useFakeTimers()
    vi.setSystemTime(NOW)
    const stored = expiring('token-alice', NOW + 60_000)
    shim.local.seed(AUTH_STORAGE_KEY, serializeSession(stored))

    const session = await import('@/utils/session')

    expect(session.getSession()).toEqual(stored)
    expect(session.wasSessionExpiredAtStartup()).toBe(false)
  })

  it('无 expiresAt 的旧会话不启用定时过期（由后端 401 兜底）', async () => {
    vi.useFakeTimers()
    vi.setSystemTime(NOW)
    const session = await import('@/utils/session')
    session.setSession(alice)

    await vi.advanceTimersByTimeAsync(24 * 60 * 60 * 1000)

    expect(session.getSession()).toEqual(alice)
  })

  it('到期时清理内存与两个存储介质，并以 source=expiry 通知订阅者', async () => {
    vi.useFakeTimers()
    vi.setSystemTime(NOW)
    const session = await import('@/utils/session')
    const listener = vi.fn()
    session.subscribeSession(listener)
    const stored = expiring('token-alice', NOW + 1_000)

    session.setSession(stored)
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBe(serializeSession(stored))
    await vi.advanceTimersByTimeAsync(999)
    expect(session.getSession()).toEqual(stored)
    expect(listener).toHaveBeenLastCalledWith({
      session: stored,
      previous: null,
      source: 'local',
    })

    await vi.advanceTimersByTimeAsync(1)

    expect(session.getSession()).toBeNull()
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBeNull()
    expect(shim.session.peek(AUTH_STORAGE_KEY)).toBeNull()
    expect(listener).toHaveBeenLastCalledWith({
      session: null,
      previous: stored,
      source: 'expiry',
    })
  })

  it('到期时不误清其他标签页刚写入且未过期的会话（storage 事件尚未派发）：采纳共享会话', async () => {
    vi.useFakeTimers()
    vi.setSystemTime(NOW)
    const session = await import('@/utils/session')
    const listener = vi.fn()
    session.subscribeSession(listener)
    const aliceStored = expiring('token-alice', NOW + 1_000)
    const bobStored = expiring('token-bob', NOW + 60_000, 'bob')
    session.setSession(aliceStored)
    // 模拟另一标签页刚写入更新的会话，但本标签页尚未收到 storage 事件。
    shim.local.seed(AUTH_STORAGE_KEY, serializeSession(bobStored))

    await vi.advanceTimersByTimeAsync(1_000)

    expect(session.getSession()).toEqual(bobStored)
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBe(serializeSession(bobStored))
    expect(listener).toHaveBeenLastCalledWith({
      session: bobStored,
      previous: aliceStored,
      source: 'storage',
    })

    // 采纳后按新的到期时间清理，而不是沿用旧到期时间。
    await vi.advanceTimersByTimeAsync(58_999)
    expect(session.getSession()).toEqual(bobStored)
    await vi.advanceTimersByTimeAsync(1)
    expect(session.getSession()).toBeNull()
  })

  it('旧会话定时器不清理重新登录后的新会话：先到期的旧定时器已被取消/重排', async () => {
    vi.useFakeTimers()
    vi.setSystemTime(NOW)
    const session = await import('@/utils/session')
    const listener = vi.fn()
    session.subscribeSession(listener)
    const aliceStored = expiring('token-alice', NOW + 1_000)
    const bobStored = expiring('token-bob', NOW + 5_000, 'bob')
    session.setSession(aliceStored)
    await vi.advanceTimersByTimeAsync(500)
    session.setSession(bobStored)

    // 越过 alice 原定到期时间：bob 仍然有效。
    await vi.advanceTimersByTimeAsync(600)
    expect(session.getSession()).toEqual(bobStored)
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBe(serializeSession(bobStored))

    // bob 到期后正常清理。
    await vi.advanceTimersByTimeAsync(3_900)
    expect(session.getSession()).toBeNull()
    expect(listener).toHaveBeenLastCalledWith({
      session: null,
      previous: bobStored,
      source: 'expiry',
    })
  })

  it('clearSession 取消尚未触发的到期定时器，之后不再产生 expiry 通知', async () => {
    vi.useFakeTimers()
    vi.setSystemTime(NOW)
    const session = await import('@/utils/session')
    session.setSession(expiring('token-alice', NOW + 1_000))
    const listener = vi.fn()
    session.subscribeSession(listener)

    session.clearSession()
    await vi.advanceTimersByTimeAsync(10_000)

    expect(session.getSession()).toBeNull()
    expect(listener).toHaveBeenCalledTimes(1)
    expect(listener).toHaveBeenLastCalledWith({ session: null, previous: expect.any(Object), source: 'local' })
  })

  it('storage 事件带入已过期会话：不采纳，清理并按 source=expiry 通知', async () => {
    vi.useFakeTimers()
    vi.setSystemTime(NOW)
    const session = await import('@/utils/session')
    const stop = session.installSessionSync()
    try {
      session.setSession(alice)
      const listener = vi.fn()
      session.subscribeSession(listener)

      shim.emitRemoteSession({
        token: 'token-bob',
        username: 'bob',
        expiresAt: NOW - 1,
      })

      expect(session.getSession()).toBeNull()
      expect(shim.local.peek(AUTH_STORAGE_KEY)).toBeNull()
      expect(listener).toHaveBeenLastCalledWith({
        session: null,
        previous: alice,
        source: 'expiry',
      })
    } finally {
      stop()
    }
  })
})
