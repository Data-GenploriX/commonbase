/**
 * 登录流程的纯函数：redirect 白名单与错误文案。
 * 抽离为独立模块便于单元测试，并避免 /me 失败被误报为账号密码错误。
 */
import { HttpError } from '@/api/http'

export const DEFAULT_POST_LOGIN_PATH = '/dashboard'

/**
 * 校验登录后的 redirect 参数：只允许站内绝对路径。
 * 拒绝外链、协议相对地址（//host）、反斜杠变体（/\host 会被浏览器解析为 //host）、
 * 控制字符、编码后的反斜杠/斜杠变体，以及登录页自身（避免回环）。
 */
export function resolveLoginRedirect(raw: unknown): string {
  if (typeof raw !== 'string' || raw.length === 0) {
    return DEFAULT_POST_LOGIN_PATH
  }
  if (!raw.startsWith('/')) {
    return DEFAULT_POST_LOGIN_PATH
  }
  if (raw.startsWith('//') || raw.startsWith('/\\')) {
    return DEFAULT_POST_LOGIN_PATH
  }
  if (/[\\\u0000-\u001f\u007f]/.test(raw) || /%5c/i.test(raw)) {
    return DEFAULT_POST_LOGIN_PATH
  }
  const lower = raw.toLowerCase()
  if (lower.startsWith('/%2f')) {
    return DEFAULT_POST_LOGIN_PATH
  }
  // 与登录页同前缀（含 /login、/login?...、/login/...，大小写不敏感）一律回退。
  if (lower.startsWith('/login')) {
    return DEFAULT_POST_LOGIN_PATH
  }
  return raw
}

/** 登录接口本身返回 401：凭据错误或账号停用。 */
export function resolveLoginError(error: unknown): string {
  if (error instanceof HttpError) {
    if (error.status === 401) {
      return '用户名或密码错误，或账号已被停用'
    }
    if (error.message) {
      return error.message
    }
  }
  return error instanceof Error && error.message ? error.message : '登录失败，请稍后重试'
}

/**
 * 登录成功后的 /me 加载失败。
 * 此时登录接口已经成功，401 只说明会话未被 /me 接受（失效或被清理），
 * 不能再提示「用户名或密码错误」误导用户。
 */
export function resolveLoadMeError(error: unknown): string {
  if (error instanceof HttpError) {
    if (error.status === 401) {
      return '登录凭证未被服务端接受，登录状态已失效，请重新登录'
    }
    if (error.message) {
      return `登录成功，但加载账号权限失败：${error.message}`
    }
  }
  if (error instanceof Error && error.message) {
    return `登录成功，但加载账号权限失败：${error.message}`
  }
  return '登录成功，但加载账号权限失败，请稍后重试'
}
