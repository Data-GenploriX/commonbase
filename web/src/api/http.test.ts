import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { installBrowserShim, serializeSession, type BrowserShim } from '@/test/browserShim'
import { AUTH_STORAGE_KEY } from '@/utils/storage'

const alice = { token: 'token-alice', tokenType: 'Bearer', username: 'alice' }
const bob = { token: 'token-bob', tokenType: 'Bearer', username: 'bob' }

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

beforeEach(() => {
  vi.resetModules()
  shim = installBrowserShim()
  fetchMock = createFetchMock()
  vi.stubGlobal('fetch', fetchMock)
})

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

async function loadModules() {
  const session = await import('@/utils/session')
  const http = await import('@/api/http')
  return { session, http }
}

function authorizationOf(callIndex: number): string | null {
  const init = fetchMock.mock.calls[callIndex]?.[1]
  return new Headers(init?.headers).get('Authorization')
}

describe('api/http 会话注入与 401 处理', () => {
  it('受保护请求使用内存权威会话的 token，而不是 localStorage 中的 token', async () => {
    const { session, http } = await loadModules()
    session.setSession(alice)
    // 模拟 localStorage 被其他标签页/旧代码覆盖成另一个 token；请求层仍必须使用内存权威会话。
    shim.local.seed(AUTH_STORAGE_KEY, serializeSession(bob))
    fetchMock.mockResolvedValueOnce(jsonResponse({ ok: true }))

    await expect(http.request<{ ok: boolean }>('/auth/me')).resolves.toEqual({ ok: true })

    expect(fetchMock.mock.calls[0]?.[0]).toBe('/api/v1/auth/me')
    expect(authorizationOf(0)).toBe('Bearer token-alice')
  })

  it('auth:false 的登录请求不附带 Authorization', async () => {
    const { session, http } = await loadModules()
    session.setSession(alice)
    fetchMock.mockResolvedValueOnce(jsonResponse({ token: 'new-token' }))

    await http.request('/auth/login', {
      method: 'POST',
      body: { username: 'alice', password: 'secret' },
      auth: false,
    })

    expect(authorizationOf(0)).toBeNull()
  })

  it('当前会话收到 401：清理内存与持久化会话并调用 unauthorizedHandler', async () => {
    const { session, http } = await loadModules()
    const unauthorizedHandler = vi.fn()
    http.setUnauthorizedHandler(unauthorizedHandler)
    session.setSession(alice)
    // 降级副本也应一并清理。
    shim.session.seed(AUTH_STORAGE_KEY, serializeSession(alice))
    fetchMock.mockResolvedValueOnce(jsonResponse({ error: 'UNAUTHORIZED', message: '登录已过期' }, 401))

    await expect(http.request('/auth/me')).rejects.toMatchObject({
      status: 401,
      message: '登录已过期',
    })

    expect(session.getSession()).toBeNull()
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBeNull()
    expect(shim.session.peek(AUTH_STORAGE_KEY)).toBeNull()
    expect(unauthorizedHandler).toHaveBeenCalledTimes(1)
  })

  it('旧会话迟到的 401 不清除刚建立的新会话（stale-session 保护）', async () => {
    const { session, http } = await loadModules()
    const unauthorizedHandler = vi.fn()
    http.setUnauthorizedHandler(unauthorizedHandler)
    session.setSession(alice)
    const pending = deferred<Response>()
    fetchMock.mockReturnValueOnce(pending.promise)

    const first = http.request('/auth/me')
    // 请求在途时，本标签页重新登录（或采纳其他标签页的新 token）。
    session.setSession(bob)
    pending.resolve(jsonResponse({ message: '登录已过期' }, 401))

    await expect(first).rejects.toMatchObject({ status: 401 })
    expect(session.getSession()).toEqual(bob)
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBe(serializeSession(bob))
    expect(unauthorizedHandler).not.toHaveBeenCalled()
  })

  it('未带 token 的请求在登录后才返回 401，不清除新会话', async () => {
    const { session, http } = await loadModules()
    const unauthorizedHandler = vi.fn()
    http.setUnauthorizedHandler(unauthorizedHandler)
    const pending = deferred<Response>()
    fetchMock.mockReturnValueOnce(pending.promise)

    const first = http.request('/auth/me')
    // 发起请求时尚无会话，不应携带 Authorization。
    expect(authorizationOf(0)).toBeNull()
    session.setSession(alice)
    pending.resolve(jsonResponse({ message: 'Unauthorized' }, 401))

    await expect(first).rejects.toMatchObject({ status: 401 })
    expect(session.getSession()).toEqual(alice)
    expect(unauthorizedHandler).not.toHaveBeenCalled()
  })

  it('另一标签页刚写入新 token、storage 事件尚未派发时，旧 token 的 401 不清除共享存储中的新会话', async () => {
    const { session, http } = await loadModules()
    const unauthorizedHandler = vi.fn()
    http.setUnauthorizedHandler(unauthorizedHandler)
    session.setSession(alice)
    // 模拟另一标签页已改写 localStorage，但本标签页还没收到 storage 事件。
    shim.local.seed(AUTH_STORAGE_KEY, serializeSession(bob))
    fetchMock.mockResolvedValueOnce(jsonResponse({ message: '登录已过期' }, 401))

    await expect(http.request('/auth/me')).rejects.toMatchObject({ status: 401 })

    // 请求使用的是本标签内存中的旧 token alice；共享存储中的新会话 bob 不能被清掉。
    expect(authorizationOf(0)).toBe('Bearer token-alice')
    expect(shim.local.peek(AUTH_STORAGE_KEY)).toBe(serializeSession(bob))
    expect(session.getSession()).toEqual(alice)
    expect(unauthorizedHandler).not.toHaveBeenCalled()
  })

  it('无会话时收到 401 仍调用 unauthorizedHandler', async () => {
    const { http } = await loadModules()
    const unauthorizedHandler = vi.fn()
    http.setUnauthorizedHandler(unauthorizedHandler)
    fetchMock.mockResolvedValueOnce(jsonResponse({ message: 'Unauthorized' }, 401))

    await expect(http.request('/auth/me')).rejects.toMatchObject({ status: 401 })

    expect(unauthorizedHandler).toHaveBeenCalledTimes(1)
  })

  it('非 401 错误不清理会话，也不调用 unauthorizedHandler', async () => {
    const { session, http } = await loadModules()
    const unauthorizedHandler = vi.fn()
    http.setUnauthorizedHandler(unauthorizedHandler)
    session.setSession(alice)
    fetchMock.mockResolvedValueOnce(jsonResponse({ message: '服务异常' }, 500))

    await expect(http.request('/auth/me')).rejects.toMatchObject({
      status: 500,
      message: '服务异常',
    })

    expect(session.getSession()).toEqual(alice)
    expect(unauthorizedHandler).not.toHaveBeenCalled()
  })

  it('业务接口 403：调用 forbiddenHandler 刷新权限缓存，但不清理会话', async () => {
    const { session, http } = await loadModules()
    const forbiddenHandler = vi.fn()
    http.setForbiddenHandler(forbiddenHandler)
    session.setSession(alice)
    fetchMock.mockResolvedValueOnce(jsonResponse({ message: '无权访问该资源' }, 403))

    await expect(http.request('/system/users')).rejects.toMatchObject({
      status: 403,
      message: '无权访问该资源',
    })

    expect(forbiddenHandler).toHaveBeenCalledTimes(1)
    expect(forbiddenHandler).toHaveBeenCalledWith('/system/users')
    expect(session.getSession()).toEqual(alice)
  })

  it('/auth/me 的 403 不触发 forbiddenHandler，避免刷新权限缓存时递归', async () => {
    const { session, http } = await loadModules()
    const forbiddenHandler = vi.fn()
    http.setForbiddenHandler(forbiddenHandler)
    session.setSession(alice)
    fetchMock.mockResolvedValueOnce(jsonResponse({ message: '无权访问' }, 403))

    await expect(http.request('/auth/me')).rejects.toMatchObject({ status: 403 })

    expect(forbiddenHandler).not.toHaveBeenCalled()
    expect(session.getSession()).toEqual(alice)
  })

  it('auth:false 的登录请求 403 不触发 forbiddenHandler', async () => {
    const { http } = await loadModules()
    const forbiddenHandler = vi.fn()
    http.setForbiddenHandler(forbiddenHandler)
    fetchMock.mockResolvedValueOnce(jsonResponse({ message: '禁止登录' }, 403))

    await expect(
      http.request('/auth/login', { method: 'POST', body: { username: 'a', password: 'b' }, auth: false }),
    ).rejects.toMatchObject({ status: 403 })

    expect(forbiddenHandler).not.toHaveBeenCalled()
  })

  it('requestBlob 的 403 同样触发 forbiddenHandler 且不清理会话', async () => {
    const { session, http } = await loadModules()
    const forbiddenHandler = vi.fn()
    http.setForbiddenHandler(forbiddenHandler)
    session.setSession(alice)
    fetchMock.mockResolvedValueOnce(jsonResponse({ message: '无权导出' }, 403))

    await expect(http.requestBlob('/governance/sources/export')).rejects.toMatchObject({
      status: 403,
    })

    expect(forbiddenHandler).toHaveBeenCalledWith('/governance/sources/export')
    expect(session.getSession()).toEqual(alice)
  })

  it('requestBlob 同样从内存会话注入 token，当前会话 401 时清理并回调', async () => {
    const { session, http } = await loadModules()
    const unauthorizedHandler = vi.fn()
    http.setUnauthorizedHandler(unauthorizedHandler)
    session.setSession(alice)
    fetchMock.mockResolvedValueOnce(jsonResponse({ message: '登录已过期' }, 401))

    await expect(http.requestBlob('/governance/sources/export')).rejects.toMatchObject({
      status: 401,
    })

    expect(authorizationOf(0)).toBe('Bearer token-alice')
    expect(session.getSession()).toBeNull()
    expect(unauthorizedHandler).toHaveBeenCalledTimes(1)
  })
})

/** 永不返回的 fetch 替身：监听 AbortSignal，在 aborted 时按浏览器语义拒绝。 */
function mockHangingFetch(): void {
  fetchMock.mockImplementation(
    (_input, init) =>
      new Promise<Response>((_resolve, reject) => {
        const signal = init?.signal
        if (!signal) {
          return
        }
        const fail = (): void => {
          reject(signal.reason ?? new DOMException('This operation was aborted', 'AbortError'))
        }
        if (signal.aborted) {
          fail()
          return
        }
        signal.addEventListener('abort', fail, { once: true })
      }),
  )
}

describe('api/http 请求超时（L4）', () => {
  it('超时配置归一化：默认 30s、显式 0 关闭、正数覆盖、非法/负数回退默认', async () => {
    const { http } = await loadModules()
    expect(http.DEFAULT_REQUEST_TIMEOUT_MS).toBe(30_000)
    expect(http.LONG_REQUEST_TIMEOUT_MS).toBe(120_000)
    expect(http.resolveRequestTimeoutMs(undefined)).toBe(30_000)
    expect(http.resolveRequestTimeoutMs(0)).toBe(0)
    expect(http.resolveRequestTimeoutMs(5_000)).toBe(5_000)
    expect(http.resolveRequestTimeoutMs(-1)).toBe(30_000)
    expect(http.resolveRequestTimeoutMs(Number.NaN)).toBe(30_000)
    expect(http.resolveRequestTimeoutMs(Number.POSITIVE_INFINITY)).toBe(30_000)
    expect(http.requestTimeoutMessage(30_000)).toBe('请求超时（已等待 30 秒），请检查网络或稍后重试')
    expect(http.requestTimeoutMessage(120_000)).toContain('120 秒')
  })

  it('默认 30 秒超时：错误 status=0 且文案含「请求超时」；不清理会话、不触发 401 处理器', async () => {
    const { session, http } = await loadModules()
    const unauthorizedHandler = vi.fn()
    http.setUnauthorizedHandler(unauthorizedHandler)
    session.setSession(alice)
    vi.useFakeTimers()
    mockHangingFetch()

    const pending = http.request('/slow')
    const assertion = expect(pending).rejects.toMatchObject({
      status: 0,
      message: expect.stringContaining('请求超时（已等待 30 秒）'),
    })

    await vi.advanceTimersByTimeAsync(29_999)
    expect(fetchMock.mock.calls[0]?.[1]?.signal?.aborted).toBe(false)
    await vi.advanceTimersByTimeAsync(1)
    expect(fetchMock.mock.calls[0]?.[1]?.signal?.aborted).toBe(true)

    await assertion
    const error = await pending.catch((caught: unknown) => caught)
    expect(error).toBeInstanceOf(http.HttpError)
    expect(session.getSession()).toEqual(alice)
    expect(unauthorizedHandler).not.toHaveBeenCalled()
  })

  it('timeoutMs 覆盖默认值：50ms 即超时，文案给出毫秒；导出等长请求可显式传 120s', async () => {
    const { http } = await loadModules()
    vi.useFakeTimers()
    mockHangingFetch()

    const shortPending = http.request('/slow-short', { timeoutMs: 50 })
    const shortAssertion = expect(shortPending).rejects.toMatchObject({
      status: 0,
      message: expect.stringContaining('请求超时（已等待 50 毫秒）'),
    })
    await vi.advanceTimersByTimeAsync(49)
    expect(fetchMock.mock.calls[0]?.[1]?.signal?.aborted).toBe(false)
    await vi.advanceTimersByTimeAsync(1)
    await shortAssertion

    const longPending = http.request('/slow-long', { timeoutMs: http.LONG_REQUEST_TIMEOUT_MS })
    const longAssertion = expect(longPending).rejects.toMatchObject({
      status: 0,
      message: expect.stringContaining('请求超时（已等待 120 秒）'),
    })
    // 超过默认 30s 仍未超时（显式覆盖生效），但到 120s 必须超时。
    await vi.advanceTimersByTimeAsync(30_000)
    expect(fetchMock.mock.calls[1]?.[1]?.signal?.aborted).toBe(false)
    await vi.advanceTimersByTimeAsync(90_000)
    expect(fetchMock.mock.calls[1]?.[1]?.signal?.aborted).toBe(true)
    await longAssertion
  })

  it('timeoutMs: 0 不启用超时：长时间等待后仍不 abort，仅由外部 signal 取消', async () => {
    const { http } = await loadModules()
    vi.useFakeTimers()
    mockHangingFetch()
    const external = new AbortController()

    const pending = http.request('/slow-no-timeout', {
      timeoutMs: 0,
      signal: external.signal,
    })
    const assertion = expect(pending).rejects.toMatchObject({ name: 'AbortError' })
    await vi.advanceTimersByTimeAsync(24 * 60 * 60 * 1000)
    expect(fetchMock.mock.calls[0]?.[1]?.signal?.aborted).toBe(false)
    external.abort()
    await assertion
  })

  it('外部 AbortSignal 与超时组合：外部取消保留原始 AbortError 语义，不误报超时、不触发 401', async () => {
    const { session, http } = await loadModules()
    const unauthorizedHandler = vi.fn()
    http.setUnauthorizedHandler(unauthorizedHandler)
    session.setSession(alice)
    vi.useFakeTimers()
    mockHangingFetch()
    const external = new AbortController()

    const pending = http.request('/slow-abort', {
      signal: external.signal,
      timeoutMs: 10_000,
    })
    const assertion = expect(pending).rejects.toMatchObject({ name: 'AbortError' })
    await vi.advanceTimersByTimeAsync(1_000)
    external.abort()

    await assertion
    const error = await pending.catch((caught: unknown) => caught)
    expect(error).not.toBeInstanceOf(http.HttpError)
    expect((error as { name?: string }).name).toBe('AbortError')
    expect(session.getSession()).toEqual(alice)
    expect(unauthorizedHandler).not.toHaveBeenCalled()
    // 超时定时器与监听器已清理：继续推进到原定超时时间不会产生额外影响。
    await vi.advanceTimersByTimeAsync(10_000)
    expect(fetchMock.mock.calls[0]?.[1]?.signal?.aborted).toBe(true)
  })

  it('已取消的外部 signal：立即以 AbortError 结束，不发起有效等待', async () => {
    const { http } = await loadModules()
    const external = new AbortController()
    external.abort()
    mockHangingFetch()

    const error = await http.request('/slow-pre-aborted', { signal: external.signal }).catch((e) => e)
    expect(error).not.toBeInstanceOf(http.HttpError)
    expect((error as { name?: string }).name).toBe('AbortError')
    // fetch 收到的是已取消的组合信号。
    expect(fetchMock.mock.calls[0]?.[1]?.signal?.aborted).toBe(true)
  })

  it('超时覆盖响应体读取：响应头已返回但 JSON 一直不完成时仍报「请求超时」', async () => {
    const { http } = await loadModules()
    vi.useFakeTimers()
    fetchMock.mockImplementationOnce((_input, init) => {
      const signal = init?.signal
      const body = new Promise<never>((_resolve, reject) => {
        const fail = (): void =>
          reject(signal?.reason ?? new DOMException('This operation was aborted', 'AbortError'))
        if (signal?.aborted) {
          fail()
          return
        }
        signal?.addEventListener('abort', fail, { once: true })
      })
      return Promise.resolve({
        status: 200,
        ok: true,
        headers: new Headers({ 'content-type': 'application/json' }),
        json: () => body,
      } as unknown as Response)
    })

    const pending = http.request('/slow-body', { timeoutMs: 1_000 })
    const assertion = expect(pending).rejects.toMatchObject({
      status: 0,
      message: expect.stringContaining('请求超时（已等待 1 秒）'),
    })
    await vi.advanceTimersByTimeAsync(1_000)
    await assertion
  })

  it('requestBlob 同样受超时保护，错误为含「请求超时」的 HttpError 且不清理会话', async () => {
    const { session, http } = await loadModules()
    session.setSession(alice)
    vi.useFakeTimers()
    mockHangingFetch()

    const pending = http.requestBlob('/governance/export', { timeoutMs: 2_000 })
    const assertion = expect(pending).rejects.toMatchObject({
      status: 0,
      message: expect.stringContaining('请求超时（已等待 2 秒）'),
    })
    await vi.advanceTimersByTimeAsync(2_000)
    await assertion
    expect(session.getSession()).toEqual(alice)
    expect(fetchMock.mock.calls[0]?.[1]?.signal?.aborted).toBe(true)
  })

  it('请求成功会清理超时定时器：不会在默认超时点之后产生迟到错误或影响后续请求', async () => {
    const { http } = await loadModules()
    vi.useFakeTimers()
    fetchMock.mockResolvedValueOnce(jsonResponse({ ok: true }))

    await expect(http.request<{ ok: boolean }>('/fast')).resolves.toEqual({ ok: true })
    const firstSignal = fetchMock.mock.calls[0]?.[1]?.signal
    await vi.advanceTimersByTimeAsync(60_000)
    expect(firstSignal?.aborted).toBe(false)

    fetchMock.mockResolvedValueOnce(jsonResponse({ ok: true }))
    await expect(http.request<{ ok: boolean }>('/fast-2')).resolves.toEqual({ ok: true })
  })

  it('普通 401 仍按原语义清理会话并回调，不被超时逻辑干扰', async () => {
    const { session, http } = await loadModules()
    const unauthorizedHandler = vi.fn()
    http.setUnauthorizedHandler(unauthorizedHandler)
    session.setSession(alice)
    vi.useFakeTimers()
    fetchMock.mockResolvedValueOnce(jsonResponse({ message: '登录已过期' }, 401))

    await expect(http.request('/auth/me')).rejects.toMatchObject({ status: 401 })
    expect(session.getSession()).toBeNull()
    expect(unauthorizedHandler).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(60_000)
    expect(unauthorizedHandler).toHaveBeenCalledTimes(1)
  })
})
