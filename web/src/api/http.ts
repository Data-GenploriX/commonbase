import {
  clearSession,
  getSession,
  isRequestSessionStale,
  type StoredSession,
} from '@/utils/session'

/**
 * API 基地址：默认同源 `/api/v1`，开发经 Vite 代理、生产经反向代理转发到后端。
 * `VITE_API_BASE_URL` 必须保持同源（相对路径或同源绝对地址）；后端未启用 CORS，
 * 跨域绝对地址会被浏览器拦截，详见 web/README.md。
 */
const API_BASE_URL = (import.meta.env.VITE_API_BASE_URL || '/api/v1').replace(/\/+$/, '')

let unauthorizedHandler: (() => void) | null = null
let forbiddenHandler: ((path: string) => void) | null = null

/** 由 main.ts 注册：受保护接口返回 401 时清理会话并回到登录页。 */
export function setUnauthorizedHandler(handler: (() => void) | null): void {
  unauthorizedHandler = handler
}

/**
 * 由 main.ts 注册：受保护接口返回 403 时刷新 /me 权限缓存并按需提示。
 * 不在这里直接清理会话（403 不代表 token 失效）；`/auth/me` 自身的 403 由 auth store/路由守卫处理。
 */
export function setForbiddenHandler(handler: ((path: string) => void) | null): void {
  forbiddenHandler = handler
}

export class HttpError extends Error {
  readonly status: number
  readonly payload: unknown

  constructor(status: number, message: string, payload?: unknown) {
    super(message)
    this.name = 'HttpError'
    this.status = status
    this.payload = payload
  }
}

/** 默认请求超时（毫秒）：普通查询/命令 30 秒。 */
export const DEFAULT_REQUEST_TIMEOUT_MS = 30_000
/** 长请求超时（毫秒）：导出、大查询、同步/物化/质量执行等显式传入。 */
export const LONG_REQUEST_TIMEOUT_MS = 120_000

export interface RequestOptions {
  method?: 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE'
  body?: unknown
  /** 是否附带 Authorization 头，默认 true；登录接口传 false。 */
  auth?: boolean
  signal?: AbortSignal
  headers?: Record<string, string>
  /**
   * 请求超时（毫秒），覆盖默认 30s；传 0 表示不启用超时（仅由外部 signal 控制）。
   * 导出/长查询/同步等请显式传 LONG_REQUEST_TIMEOUT_MS（120s）。
   * 超时覆盖 fetch 与响应体读取，抛出 status=0、message 含「请求超时」的 HttpError。
   */
  timeoutMs?: number
}

export type QueryValue = string | number | boolean | null | undefined

const CONNECT_ERROR_MESSAGE =
  '无法连接后端服务，请确认后端已启动（开发环境经 Vite 代理 /api 转发到后端）'

/** 归一化超时配置：缺省/非法值/负数回退默认 30s；显式 0 表示不启用超时；正数按调用方指定。 */
export function resolveRequestTimeoutMs(timeoutMs?: number): number {
  if (timeoutMs === undefined) {
    return DEFAULT_REQUEST_TIMEOUT_MS
  }
  if (!Number.isFinite(timeoutMs)) {
    return DEFAULT_REQUEST_TIMEOUT_MS
  }
  if (timeoutMs === 0) {
    return 0
  }
  if (timeoutMs < 0) {
    return DEFAULT_REQUEST_TIMEOUT_MS
  }
  return timeoutMs
}

/** 请求超时错误文案：明确包含「请求超时」与等待时长。 */
export function requestTimeoutMessage(timeoutMs: number): string {
  const seconds = timeoutMs / 1000
  const duration = Number.isInteger(seconds) ? `${seconds} 秒` : `${Math.round(timeoutMs)} 毫秒`
  return `请求超时（已等待 ${duration}），请检查网络或稍后重试`
}

interface RequestControl {
  signal: AbortSignal | undefined
  timeoutMs: number
  timedOut: () => boolean
  cleanup: () => void
}

/**
 * 合并调用方 AbortSignal 与超时：
 * - 外部取消原样传播（保留 AbortError / 自定义 reason 语义），不会被误报为超时；
 * - 超时由内部 controller 统一 abort，同时覆盖 fetch 与后续响应体读取；
 * - cleanup 必须由调用方在 finally 中执行，清理定时器与监听器。
 */
function createRequestControl(
  externalSignal: AbortSignal | undefined,
  timeoutMs: number | undefined,
): RequestControl {
  const effectiveTimeout = resolveRequestTimeoutMs(timeoutMs)
  if (!externalSignal && effectiveTimeout === 0) {
    return { signal: undefined, timeoutMs: 0, timedOut: () => false, cleanup: () => undefined }
  }
  const controller = new AbortController()
  let timedOut = false
  let timer: ReturnType<typeof setTimeout> | undefined
  const onExternalAbort = (): void => {
    controller.abort(externalSignal?.reason)
  }
  if (externalSignal) {
    if (externalSignal.aborted) {
      controller.abort(externalSignal.reason)
    } else {
      externalSignal.addEventListener('abort', onExternalAbort, { once: true })
    }
  }
  if (effectiveTimeout > 0) {
    timer = setTimeout(() => {
      timedOut = true
      controller.abort()
    }, effectiveTimeout)
  }
  return {
    signal: controller.signal,
    timeoutMs: effectiveTimeout,
    timedOut: () => timedOut,
    cleanup: () => {
      if (timer !== undefined) {
        clearTimeout(timer)
      }
      externalSignal?.removeEventListener('abort', onExternalAbort)
    },
  }
}

function isAbortError(error: unknown): boolean {
  return (
    (typeof DOMException !== 'undefined' &&
      error instanceof DOMException &&
      error.name === 'AbortError') ||
    (error instanceof Error && error.name === 'AbortError')
  )
}

/** fetch 阶段失败：超时 → 明确超时错误；外部/底层取消 → 原样抛出；其余 → 连接失败。 */
function toFetchError(
  error: unknown,
  control: RequestControl,
  externalSignal: AbortSignal | undefined,
): unknown {
  if (control.timedOut()) {
    return new HttpError(0, requestTimeoutMessage(control.timeoutMs))
  }
  if (isAbortError(error) || externalSignal?.aborted) {
    return error
  }
  return new HttpError(0, CONNECT_ERROR_MESSAGE)
}

/** 响应体读取阶段失败：超时期间发生的底层 AbortError 同样转换成明确的超时错误。 */
function toBodyError(error: unknown, control: RequestControl): unknown {
  if (control.timedOut() && !(error instanceof HttpError)) {
    return new HttpError(0, requestTimeoutMessage(control.timeoutMs))
  }
  return error
}

/** 拼装查询字符串，自动忽略空值（undefined / null / 空字符串）。 */
export function buildQuery(params: Record<string, QueryValue>): string {
  const search = new URLSearchParams()
  for (const [key, value] of Object.entries(params)) {
    if (value === undefined || value === null || value === '') {
      continue
    }
    search.set(key, String(value))
  }
  const query = search.toString()
  return query ? `?${query}` : ''
}

async function parseError(response: Response): Promise<{ message: string; payload: unknown }> {
  const contentType = response.headers.get('content-type') ?? ''
  let payload: unknown
  let message = ''

  if (contentType.includes('application/json')) {
    try {
      payload = await response.json()
      const record = payload as Record<string, unknown> | null
      if (record && typeof record === 'object') {
        const candidate = record.message ?? record.detail ?? record.error ?? record.title
        if (typeof candidate === 'string') {
          message = candidate
        }
      }
    } catch {
      // 忽略非 JSON 错误体
    }
  } else {
    try {
      const text = await response.text()
      if (text) {
        message = text.slice(0, 200)
      }
    } catch {
      // ignore
    }
  }

  if (!message) {
    message = response.statusText || `请求失败（HTTP ${response.status}）`
  }
  return { message, payload }
}

export async function request<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const {
    method = 'GET',
    body,
    auth = true,
    signal,
    headers: extraHeaders,
    timeoutMs,
  } = options
  const headers = new Headers(extraHeaders)
  headers.set('Accept', 'application/json')

  // 会话唯一权威在 utils/session（内存）；不再直接读 localStorage，避免请求 token 与 UI 身份错配。
  const session = auth ? getSession() : null
  if (session) {
    headers.set('Authorization', `${session.tokenType} ${session.token}`)
  }

  let payload: BodyInit | undefined
  if (body !== undefined) {
    if (body instanceof FormData) {
      payload = body
    } else {
      headers.set('Content-Type', 'application/json')
      payload = JSON.stringify(body)
    }
  }

  const control = createRequestControl(signal, timeoutMs)
  try {
    let response: Response
    try {
      response = await fetch(`${API_BASE_URL}${path}`, {
        method,
        headers,
        body: payload,
        signal: control.signal,
      })
    } catch (error) {
      throw toFetchError(error, control, signal)
    }

    if (response.status === 401) {
      handleUnauthorized(auth, session)
      const { message, payload: errorPayload } = await parseError(response)
      throw new HttpError(401, message || '登录状态已失效，请重新登录', errorPayload)
    }

    if (response.status === 403) {
      handleForbidden(auth, path)
      const { message, payload: errorPayload } = await parseError(response)
      throw new HttpError(403, message, errorPayload)
    }

    if (!response.ok) {
      const { message, payload: errorPayload } = await parseError(response)
      throw new HttpError(response.status, message, errorPayload)
    }

    if (response.status === 204) {
      return undefined as T
    }

    const contentType = response.headers.get('content-type') ?? ''
    if (contentType.includes('application/json')) {
      return (await response.json()) as T
    }

    const text = await response.text()
    return (text || undefined) as T
  } catch (error) {
    // 响应体读取（json/text）也可能卡住直到超时；统一转换成明确的「请求超时」错误。
    throw toBodyError(error, control)
  } finally {
    control.cleanup()
  }
}

/**
 * 401 会话处理：仅当该请求使用的仍是当前最新会话时才清理并跳转，
 * 避免旧会话迟到的 401 清掉刚登录的新会话（或另一标签页刚替换的会话）。
 */
function handleUnauthorized(auth: boolean, requestSession: StoredSession | null): void {
  if (!auth) {
    return
  }
  // 旧会话迟到的 401：请求使用的 token 已不是当前内存会话；或共享存储中已有新会话
  // （另一标签页刚写入、storage 事件尚未派发）。两种情况都不能清掉新会话。
  if (!isRequestSessionStale(requestSession)) {
    // 除清理权威会话外，auth store 会通过订阅同步清空 UI 身份/权限；随后交给全局处理器跳转登录页。
    clearSession()
    unauthorizedHandler?.()
  }
}

/**
 * 403 权限变化提示：仅会话内业务请求触发。
 * 登录接口（auth=false）与 `/auth/me` 自身的 403 不走这里，避免刷新缓存时递归。
 */
function handleForbidden(auth: boolean, path: string): void {
  if (!auth || path === '/auth/me') {
    return
  }
  forbiddenHandler?.(path)
}

export interface BlobResponse {
  blob: Blob
  filename: string | null
  contentType: string
  headers: Headers
}

/** 从 Content-Disposition 提取文件名，兼容 RFC 5987 的 filename* 与普通 filename。 */
export function filenameFromContentDisposition(header: string | null): string | null {
  if (!header) {
    return null
  }
  const extended = /filename\*\s*=\s*(?:UTF-8'')?([^;]+)/i.exec(header)
  if (extended?.[1]) {
    const raw = extended[1].trim().replace(/^"|"$/g, '')
    try {
      return decodeURIComponent(raw)
    } catch {
      return raw
    }
  }
  const plain = /filename\s*=\s*"?([^";]+)"?/i.exec(header)
  return plain?.[1] ? plain[1].trim() : null
}

/**
 * 二进制请求（CSV 导出等）：与 request 相同地附带 Authorization、处理 401 会话失效，
 * 并以 HttpError 抛出后端的 {error,message} 错误体。
 */
export async function requestBlob(
  path: string,
  options: RequestOptions = {},
): Promise<BlobResponse> {
  const {
    method = 'GET',
    body,
    auth = true,
    signal,
    headers: extraHeaders,
    timeoutMs,
  } = options
  const headers = new Headers(extraHeaders)
  if (!headers.has('Accept')) {
    headers.set('Accept', '*/*')
  }

  const session = auth ? getSession() : null
  if (session) {
    headers.set('Authorization', `${session.tokenType} ${session.token}`)
  }

  let payload: BodyInit | undefined
  if (body !== undefined) {
    if (body instanceof FormData) {
      payload = body
    } else {
      headers.set('Content-Type', 'application/json')
      payload = JSON.stringify(body)
    }
  }

  const control = createRequestControl(signal, timeoutMs)
  try {
    let response: Response
    try {
      response = await fetch(`${API_BASE_URL}${path}`, {
        method,
        headers,
        body: payload,
        signal: control.signal,
      })
    } catch (error) {
      throw toFetchError(error, control, signal)
    }

    if (response.status === 401) {
      handleUnauthorized(auth, session)
      const { message, payload: errorPayload } = await parseError(response)
      throw new HttpError(401, message || '登录状态已失效，请重新登录', errorPayload)
    }

    if (response.status === 403) {
      handleForbidden(auth, path)
      const { message, payload: errorPayload } = await parseError(response)
      throw new HttpError(403, message, errorPayload)
    }

    if (!response.ok) {
      // 导出接口在写入 CSV 前失败时会返回 JSON 错误体 {error,message}。
      const { message, payload: errorPayload } = await parseError(response)
      throw new HttpError(response.status, message, errorPayload)
    }

    return {
      blob: await response.blob(),
      filename: filenameFromContentDisposition(response.headers.get('content-disposition')),
      contentType: response.headers.get('content-type') ?? '',
      headers: response.headers,
    }
  } catch (error) {
    // 读取二进制响应体期间同样受超时保护。
    throw toBodyError(error, control)
  } finally {
    control.cleanup()
  }
}
