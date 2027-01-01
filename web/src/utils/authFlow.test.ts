import { describe, expect, it } from 'vitest'

import { HttpError } from '@/api/http'
import {
  DEFAULT_POST_LOGIN_PATH,
  resolveLoadMeError,
  resolveLoginError,
  resolveLoginRedirect,
} from '@/utils/authFlow'

describe('登录 redirect 白名单', () => {
  it.each([
    '/dashboard',
    '/system/users',
    '/system/users?page=2&keyword=alice',
    '/governance/sources?keyword=%E6%95%B0%E6%8D%AE#top',
    '/scheduler/tasks',
  ])('允许站内绝对路径：%s', (raw) => {
    expect(resolveLoginRedirect(raw)).toBe(raw)
  })

  it.each([
    ['非字符串 undefined', undefined],
    ['非字符串 null', null],
    ['非字符串数字', 42],
    ['非字符串数组', ['/dashboard', '//evil.example']],
    ['空字符串', ''],
    ['相对路径', 'dashboard'],
    ['外链 https', 'https://evil.example/dashboard'],
    ['外链 http', 'http://evil.example/'],
    ['协议相对地址', '//evil.example/dashboard'],
    ['反斜杠变体', '/\\evil.example'],
    ['反斜杠开头', '\\\\evil.example'],
    ['javascript 伪协议', 'javascript:alert(1)'],
    ['data 伪协议', 'data:text/html,<script>alert(1)</script>'],
    ['编码反斜杠', '/%5cevil.example'],
    ['编码斜杠开头', '/%2f%2fevil.example'],
    ['控制字符', '/dash\nboard'],
    ['制表符', '/\t/dashboard'],
    ['前导空格', ' /dashboard'],
    ['登录页自身', '/login'],
    ['登录页带查询', '/login?redirect=/dashboard'],
    ['登录页带 hash', '/login#section'],
    ['登录页子路径', '/login/callback'],
    ['登录页大写变体', '/LOGIN'],
    ['登录前缀路径', '/login-help'],
  ])('拒绝并回退到默认页：%s', (_name, raw) => {
    expect(resolveLoginRedirect(raw)).toBe(DEFAULT_POST_LOGIN_PATH)
  })

  it('默认回退页为工作台', () => {
    expect(DEFAULT_POST_LOGIN_PATH).toBe('/dashboard')
  })
})

describe('登录 / 加载账号信息的错误文案', () => {
  it('登录接口 401 才提示账号或密码错误', () => {
    const message = resolveLoginError(new HttpError(401, 'Unauthorized', { error: 'UNAUTHORIZED' }))
    expect(message).toBe('用户名或密码错误，或账号已被停用')
  })

  it('登录接口的其他错误透传后端信息', () => {
    expect(resolveLoginError(new HttpError(423, '账号已锁定'))).toBe('账号已锁定')
    expect(resolveLoginError(new HttpError(0, '无法连接后端服务'))).toBe('无法连接后端服务')
    expect(resolveLoginError(new Error('网络错误'))).toBe('网络错误')
    expect(resolveLoginError(undefined)).toBe('登录失败，请稍后重试')
  })

  it('/me 的 401 不提示为账号密码错误', () => {
    const message = resolveLoadMeError(new HttpError(401, 'Unauthorized', { message: 'expired' }))
    expect(message).toContain('登录凭证未被服务端接受')
    expect(message).toContain('请重新登录')
    expect(message).not.toContain('用户名或密码错误')
    expect(message).not.toBe(resolveLoginError(new HttpError(401, 'Unauthorized')))
  })

  it('/me 的其他错误说明登录已成功但权限加载失败', () => {
    expect(resolveLoadMeError(new HttpError(500, '服务异常'))).toBe(
      '登录成功，但加载账号权限失败：服务异常',
    )
    expect(resolveLoadMeError(new Error('网络错误'))).toBe(
      '登录成功，但加载账号权限失败：网络错误',
    )
    expect(resolveLoadMeError(undefined)).toBe('登录成功，但加载账号权限失败，请稍后重试')
  })
})
