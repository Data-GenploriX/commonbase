import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { installBrowserShim, serializeSession, type BrowserShim } from '@/test/browserShim'
import { AUTH_STORAGE_KEY } from '@/utils/storage'

interface MePayload {
  id: number
  username: string
  displayName: string
  enabled: boolean
  roles: string[]
  permissions: string[]
  menus: unknown[]
}

const aliceMe: MePayload = {
  id: 1,
  username: 'alice',
  displayName: 'Alice',
  enabled: true,
  roles: ['USER'],
  permissions: ['system:user:read'],
  menus: [
    {
      id: 11,
      parentId: null,
      code: 'menu:system:users',
      name: '用户管理',
      type: 'MENU',
      path: '/system/users',
      sortOrder: 1,
      children: [],
    },
  ],
}

const bobMe: MePayload = {
  id: 2,
  username: 'bob',
  displayName: 'Bob',
  enabled: true,
  roles: ['ADMIN'],
  // 与后端 RbacService 一致：ADMIN 的“全部权限”= 当前启用资源编码，由 /me.permissions 下发。
  permissions: [
    'menu:system:users',
    'system:user:read',
    'system:user:create',
    'system:user:update',
    'system:user:assign-role',
  ],
  menus: [],
}

type MeHandler = (authorization: string | null) => Response | Promise<Response>

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'content-type': 'application/json' },
  })
}

function deferred<T>(): { promise: Promise<T>; resolve: (value: T) => void } {
  let resolve!: (value: T) => void
  const promise = new Promise<T>((res) => {
    resolve = res
  })
  return { promise, resolve }
}

function createFetchMock() {
  return vi.fn<typeof fetch>()
}

let shim: BrowserShim
let fetchMock: ReturnType<typeof createFetchMock>
let meOverride: MeHandler | null = null

function defaultMeHandler(authorization: string | null): Response {
  if (authorization === 'Bearer token-alice') {
    return jsonResponse(aliceMe)
  }
  if (authorization === 'Bearer token-bob') {
    return jsonResponse(bobMe)
  }
  return jsonResponse({ error: 'UNAUTHORIZED', message: '登录已过期' }, 401)
}

beforeEach(() => {
  vi.resetModules()
  shim = installBrowserShim()
  meOverride = null
  fetchMock = createFetchMock()
  fetchMock.mockImplementation(async (input, init) => {
    const url = String(input)
    if (url.endsWith('/auth/login')) {
      const body = JSON.parse(String(init?.body ?? '{}')) as { username?: string }
      const username = body.username ?? 'alice'
      const token = username === 'bob' ? 'token-bob' : 'token-alice'
      return jsonResponse({ token, tokenType: 'Bearer', expiresIn: 3600, username })
    }
    if (url.endsWith('/auth/me')) {
      const authorization = new Headers(init?.headers).get('Authorization')
      if (meOverride) {
        return meOverride(authorization)
      }
      return defaultMeHandler(authorization)
    }
    return jsonResponse({ message: 'not found' }, 404)
  })
  vi.stubGlobal('fetch', fetchMock)
})

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

async function loadAuth() {
  const authModule = await import('@/stores/auth')
  return { ...authModule.useAuth(), setSessionEndedHandler: authModule.setSessionEndedHandler }
}

function authorizationOf(callIndex: number): string | null {
  const init = fetchMock.mock.calls[callIndex]?.[1]
  return new Headers(init?.headers).get('Authorization')
}

function requestUrl(callIndex: number): string {
  return String(fetchMock.mock.calls[callIndex]?.[0] ?? '')
}

describe('stores/auth 会话管理与 /me', () => {
  it('正常登录：会话写入内存并持久化到 localStorage，/me 携带新 token 加载身份权限', async () => {
    const auth = await loadAuth()
    const session = await import('@/utils/session')

    const result = await auth.login('alice', 'secret')

    expect(result).toMatchObject({ backend: 'localStorage', persisted: true, degraded: false })
    expect(auth.isAuthenticated()).toBe(true)
    expect(auth.state.token).toBe('token-alice')
    expect(auth.state.username).toBe('alice')
    expect(auth.state.sessionPersistence).toBe('localStorage')
    expect(auth.state.storageWarning).toBeNull()
    const storedSession = session.getSession()
    expect(storedSession).toMatchObject({
      token: 'token-alice',
      tokenType: 'Bearer',
      username: 'alice',
    })
    // 登录响应 expiresIn=3600 被转换为过期时间戳并持久化（L4）。
    const expiresAt = storedSession?.expiresAt
    expect(typeof expiresAt).toBe('number')
    expect(expiresAt as number).toBeGreaterThan(Date.now())
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBe(
      serializeSession({ token: 'token-alice', username: 'alice', expiresAt }),
    )

    // 登录请求不附带 Authorization；/me 使用刚登录的 token。
    expect(requestUrl(0)).toBe('/api/v1/auth/login')
    expect(authorizationOf(0)).toBeNull()

    const me = await auth.loadMe()

    expect(me?.username).toBe('alice')
    expect(requestUrl(1)).toBe('/api/v1/auth/me')
    expect(authorizationOf(1)).toBe('Bearer token-alice')
    expect(auth.state.me?.displayName).toBe('Alice')
    expect(auth.state.displayName).toBe('Alice')
    expect(auth.hasPermission('system:user:read')).toBe(true)
    expect(auth.hasPermission('system:user:create')).toBe(false)
    expect(auth.state.loadingMe).toBe(false)
    expect(auth.getMenus()).toHaveLength(1)
  })

  it('刷新场景：从 localStorage 恢复会话，loadMe 使用持久化 token 恢复身份权限', async () => {
    shim.local.seed(
      AUTH_STORAGE_KEY,
      serializeSession({ token: 'token-alice', username: 'alice' }),
    )
    const auth = await loadAuth()

    expect(auth.isAuthenticated()).toBe(true)
    expect(auth.state.token).toBe('token-alice')
    expect(auth.state.username).toBe('alice')
    expect(auth.state.me).toBeNull()
    expect(auth.state.storageWarning).toBeNull()

    await auth.loadMe()

    expect(requestUrl(0)).toBe('/api/v1/auth/me')
    expect(authorizationOf(0)).toBe('Bearer token-alice')
    expect(auth.state.me?.username).toBe('alice')
    expect(auth.state.displayName).toBe('Alice')
  })

  it('权限只认 /me.permissions：ADMIN 缺失的权限（如已禁用资源）不放行，hasRole 供角色门控使用', async () => {
    const auth = await loadAuth()
    await auth.login('bob', 'secret')
    await auth.loadMe()

    expect(auth.hasRole('ADMIN')).toBe(true)
    expect(auth.hasRole('USER')).toBe(false)
    // 后端已下发的启用资源权限可用。
    expect(auth.hasPermission('system:user:create')).toBe(true)
    // 后端未下发（资源被禁用/未启用）时，前端不得因 ADMIN 角色特判而放行。
    expect(auth.hasPermission('system:resource:delete')).toBe(false)
    expect(auth.hasAnyPermission(['system:resource:delete', 'system:user:create'])).toBe(true)
    expect(auth.hasAnyPermission(['system:resource:delete'])).toBe(false)

    auth.logout()
    expect(auth.hasRole('ADMIN')).toBe(false)
    expect(auth.hasPermission('system:user:create')).toBe(false)
  })

  it('localStorage 被禁用：降级 sessionStorage，/me 仍携带内存会话 token 并成功', async () => {
    shim = installBrowserShim({ localStorage: 'blocked' })
    const auth = await loadAuth()
    const session = await import('@/utils/session')

    const result = await auth.login('alice', 'secret')

    expect(result).toMatchObject({ backend: 'sessionStorage', persisted: true, degraded: true })
    expect(auth.state.sessionPersistence).toBe('sessionStorage')
    expect(auth.state.storageWarning).toContain('仅当前标签页')
    expect(shim.session.peek(AUTH_STORAGE_KEY)).not.toBeNull()
    expect(session.getSession()?.token).toBe('token-alice')

    const me = await auth.loadMe()

    // 关键回归（H8）：存储不可用时 /me 仍使用内存会话 token，不会 401 被误报为密码错误。
    expect(me?.username).toBe('alice')
    expect(authorizationOf(1)).toBe('Bearer token-alice')
    expect(auth.state.me?.username).toBe('alice')
    expect(auth.state.loadingMe).toBe(false)
    expect(auth.isAuthenticated()).toBe(true)
  })

  it('两种存储都不可用：仅内存会话仍可完成登录与 /me，并给出明确降级提示', async () => {
    shim = installBrowserShim({ localStorage: 'blocked', sessionStorage: 'blocked' })
    const auth = await loadAuth()

    const result = await auth.login('alice', 'secret')

    expect(result).toMatchObject({ backend: 'memory', persisted: false, degraded: true })
    expect(auth.state.sessionPersistence).toBe('memory')
    expect(auth.state.storageWarning).toContain('刷新或关闭页面后需重新登录')

    const me = await auth.loadMe()

    expect(me?.username).toBe('alice')
    expect(authorizationOf(1)).toBe('Bearer token-alice')
    expect(auth.state.me?.username).toBe('alice')
    expect(auth.state.loadingMe).toBe(false)
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBeNull()
    expect(shim.session.peek(AUTH_STORAGE_KEY)).toBeNull()
  })

  it('多标签页替换 token：采纳新 token、刷新 /me，UI 身份与权限和新会话一致', async () => {
    const session = await import('@/utils/session')
    const auth = await loadAuth()
    const stop = session.installSessionSync()
    try {
      await auth.login('alice', 'secret')
      await auth.loadMe()
      expect(auth.state.me?.username).toBe('alice')
      expect(auth.hasPermission('system:user:create')).toBe(false)

      // 另一个标签页登录了 bob：localStorage 被改写并派发 storage 事件。
      shim.emitRemoteSession({ token: 'token-bob', username: 'bob' })

      expect(session.getSession()?.token).toBe('token-bob')
      expect(auth.state.token).toBe('token-bob')

      await vi.waitFor(() => {
        expect(auth.state.me?.username).toBe('bob')
      })

      expect(auth.state.me?.displayName).toBe('Bob')
      expect(auth.state.displayName).toBe('Bob')
      expect(auth.state.username).toBe('bob')
      expect(auth.hasPermission('system:user:create')).toBe(true) // 来自新会话 /me.permissions
      expect(auth.state.loadingMe).toBe(false)
      // 刷新 /me 必须使用新 token，而不是旧 token。
      expect(authorizationOf(fetchMock.mock.calls.length - 1)).toBe('Bearer token-bob')
      expect(shim.local.peek(AUTH_STORAGE_KEY)).toBe(
        serializeSession({ token: 'token-bob', username: 'bob' }),
      )
    } finally {
      stop()
    }
  })

  it('多标签页替换 token 时，旧会话在途 /me 响应被丢弃，不覆盖新身份', async () => {
    const session = await import('@/utils/session')
    const auth = await loadAuth()
    const stop = session.installSessionSync()
    try {
      await auth.login('alice', 'secret')
      const aliceResponse = deferred<Response>()
      let aliceMeCalls = 0
      meOverride = (authorization) => {
        if (authorization === 'Bearer token-alice') {
          aliceMeCalls += 1
          return aliceResponse.promise
        }
        return defaultMeHandler(authorization)
      }

      const oldMe = auth.loadMe()
      expect(aliceMeCalls).toBe(1)

      shim.emitRemoteSession({ token: 'token-bob', username: 'bob' })
      expect(auth.state.token).toBe('token-bob')
      await vi.waitFor(() => {
        expect(auth.state.me?.username).toBe('bob')
      })

      // 旧会话迟到的 /me 响应必须被代际校验丢弃。
      aliceResponse.resolve(jsonResponse(aliceMe))
      await expect(oldMe).resolves.toBeNull()
      expect(auth.state.me?.username).toBe('bob')
      expect(auth.state.token).toBe('token-bob')
      expect(auth.state.displayName).toBe('Bob')
      expect(auth.state.loadingMe).toBe(false)
    } finally {
      stop()
    }
  })

  it('多标签页替换 token 后，旧 token 迟到的 401 不清除新会话', async () => {
    const session = await import('@/utils/session')
    const auth = await loadAuth()
    const { setUnauthorizedHandler } = await import('@/api/http')
    const unauthorizedHandler = vi.fn()
    setUnauthorizedHandler(unauthorizedHandler)
    const stop = session.installSessionSync()
    try {
      await auth.login('alice', 'secret')
      const oldMeResponse = deferred<Response>()
      meOverride = (authorization) => {
        if (authorization === 'Bearer token-alice') {
          return oldMeResponse.promise
        }
        return defaultMeHandler(authorization)
      }

      const oldMe = auth.loadMe()
      shim.emitRemoteSession({ token: 'token-bob', username: 'bob' })
      await vi.waitFor(() => {
        expect(auth.state.me?.username).toBe('bob')
      })

      oldMeResponse.resolve(jsonResponse({ message: '旧会话已过期' }, 401))

      await expect(oldMe).rejects.toMatchObject({ status: 401 })
      expect(session.getSession()?.token).toBe('token-bob')
      expect(auth.state.token).toBe('token-bob')
      expect(auth.state.me?.username).toBe('bob')
      expect(auth.isAuthenticated()).toBe(true)
      expect(unauthorizedHandler).not.toHaveBeenCalled()
    } finally {
      stop()
    }
  })

  it('其他标签页退出登录：本标签清空会话状态并通知跳转登录页', async () => {
    const session = await import('@/utils/session')
    const auth = await loadAuth()
    const ended = vi.fn()
    auth.setSessionEndedHandler(ended)
    const stop = session.installSessionSync()
    try {
      await auth.login('alice', 'secret')
      await auth.loadMe()
      expect(auth.isAuthenticated()).toBe(true)

      shim.emitRemoteSession(null)

      expect(session.getSession()).toBeNull()
      expect(shim.local.peek(AUTH_STORAGE_KEY)).toBeNull()
      expect(auth.isAuthenticated()).toBe(false)
      expect(auth.state.token).toBe('')
      expect(auth.state.me).toBeNull()
      expect(auth.state.username).toBe('')
      expect(auth.state.loadingMe).toBe(false)
      expect(ended).toHaveBeenCalledTimes(1)
    } finally {
      stop()
    }
  })

  it('会话过期：/me 返回 401 时清理内存与持久化会话、UI 状态并调用 unauthorizedHandler', async () => {
    const auth = await loadAuth()
    const { setUnauthorizedHandler } = await import('@/api/http')
    const unauthorizedHandler = vi.fn()
    setUnauthorizedHandler(unauthorizedHandler)
    await auth.login('alice', 'secret')
    meOverride = () => jsonResponse({ error: 'UNAUTHORIZED', message: '登录已过期' }, 401)

    await expect(auth.loadMe()).rejects.toMatchObject({ status: 401, message: '登录已过期' })

    const session = await import('@/utils/session')
    expect(session.getSession()).toBeNull()
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBeNull()
    expect(auth.isAuthenticated()).toBe(false)
    expect(auth.state.token).toBe('')
    expect(auth.state.me).toBeNull()
    expect(auth.state.username).toBe('')
    expect(auth.state.loadingMe).toBe(false)
    expect(unauthorizedHandler).toHaveBeenCalledTimes(1)
  })

  it('本标签 logout 清理会话与持久化，不触发跨标签登出回调', async () => {
    const session = await import('@/utils/session')
    const auth = await loadAuth()
    const ended = vi.fn()
    auth.setSessionEndedHandler(ended)
    await auth.login('alice', 'secret')

    auth.logout()

    expect(session.getSession()).toBeNull()
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBeNull()
    expect(auth.isAuthenticated()).toBe(false)
    expect(auth.state.token).toBe('')
    expect(ended).not.toHaveBeenCalled()
  })

  it('/me 返回 403：清理会话、状态并通知重新登录（不当作 401 处理）', async () => {
    const session = await import('@/utils/session')
    const auth = await loadAuth()
    const ended = vi.fn()
    auth.setSessionEndedHandler(ended)
    const { setUnauthorizedHandler } = await import('@/api/http')
    const unauthorizedHandler = vi.fn()
    setUnauthorizedHandler(unauthorizedHandler)
    await auth.login('alice', 'secret')
    meOverride = () => jsonResponse({ error: 'FORBIDDEN', message: '无权访问' }, 403)

    await expect(auth.loadMe()).rejects.toMatchObject({ status: 403, message: '无权访问' })

    expect(session.getSession()).toBeNull()
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBeNull()
    expect(auth.isAuthenticated()).toBe(false)
    expect(auth.state.token).toBe('')
    expect(auth.state.me).toBeNull()
    expect(auth.state.username).toBe('')
    expect(auth.state.loadingMe).toBe(false)
    expect(ended).toHaveBeenCalledTimes(1)
    expect(unauthorizedHandler).not.toHaveBeenCalled()
  })

  it('登录使用 expiresIn 计算并持久化 expiresAt；到期自动清空状态并以 expired 原因通知', async () => {
    const NOW = Date.parse('2026-12-31T12:00:00Z')
    vi.useFakeTimers()
    vi.setSystemTime(NOW)
    const auth = await loadAuth()
    const session = await import('@/utils/session')
    const ended = vi.fn()
    auth.setSessionEndedHandler(ended)

    await auth.login('alice', 'secret')

    expect(session.getSession()).toEqual({
      token: 'token-alice',
      tokenType: 'Bearer',
      username: 'alice',
      expiresAt: NOW + 3_600_000,
    })
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBe(
      serializeSession({
        token: 'token-alice',
        username: 'alice',
        expiresAt: NOW + 3_600_000,
      }),
    )

    await vi.advanceTimersByTimeAsync(3_599_999)
    expect(auth.isAuthenticated()).toBe(true)
    expect(ended).not.toHaveBeenCalled()

    await vi.advanceTimersByTimeAsync(1)

    expect(session.getSession()).toBeNull()
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBeNull()
    expect(auth.isAuthenticated()).toBe(false)
    expect(auth.state.token).toBe('')
    expect(auth.state.me).toBeNull()
    expect(auth.state.username).toBe('')
    expect(auth.state.loadingMe).toBe(false)
    expect(ended).toHaveBeenCalledTimes(1)
    expect(ended).toHaveBeenCalledWith('expired')
  })

  it('/me 回填 username 后重新持久化不会丢失 expiresAt', async () => {
    const NOW = Date.parse('2026-12-31T12:00:00Z')
    vi.useFakeTimers()
    vi.setSystemTime(NOW)
    const auth = await loadAuth()
    const session = await import('@/utils/session')

    await auth.login('alice', 'secret')
    await auth.loadMe()

    expect(auth.state.me?.username).toBe('alice')
    expect(session.getSession()?.expiresAt).toBe(NOW + 3_600_000)
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBe(
      serializeSession({
        token: 'token-alice',
        username: 'alice',
        expiresAt: NOW + 3_600_000,
      }),
    )
  })

  it('到期时共享存储已有另一标签页写入的更新会话（事件未派发）：采纳并刷新 /me，不误登出', async () => {
    const NOW = Date.parse('2026-12-31T12:00:00Z')
    vi.useFakeTimers()
    vi.setSystemTime(NOW)
    const auth = await loadAuth()
    const session = await import('@/utils/session')
    const ended = vi.fn()
    auth.setSessionEndedHandler(ended)

    await auth.login('alice', 'secret')
    const bobExpiresAt = NOW + 3_600_000 + 60_000
    shim.local.seed(
      AUTH_STORAGE_KEY,
      serializeSession({ token: 'token-bob', username: 'bob', expiresAt: bobExpiresAt }),
    )

    // 到达 alice 的到期时间：应采纳 bob，而不是清理共享会话。
    await vi.advanceTimersByTimeAsync(3_600_000)
    await vi.advanceTimersByTimeAsync(0)

    expect(session.getSession()).toEqual({
      token: 'token-bob',
      tokenType: 'Bearer',
      username: 'bob',
      expiresAt: bobExpiresAt,
    })
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBe(
      serializeSession({ token: 'token-bob', username: 'bob', expiresAt: bobExpiresAt }),
    )
    expect(auth.state.token).toBe('token-bob')
    expect(auth.state.me?.username).toBe('bob')
    expect(auth.isAuthenticated()).toBe(true)
    expect(ended).not.toHaveBeenCalled()

    // bob 到期后才真正登出，并携带 expired 原因。
    await vi.advanceTimersByTimeAsync(60_000)
    await vi.advanceTimersByTimeAsync(0)
    expect(session.getSession()).toBeNull()
    expect(auth.isAuthenticated()).toBe(false)
    expect(ended).toHaveBeenCalledTimes(1)
    expect(ended).toHaveBeenCalledWith('expired')
  })
})
