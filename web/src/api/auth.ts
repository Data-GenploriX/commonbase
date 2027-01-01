import { request } from '@/api/http'
import type { MeResponse } from '@/types/api'

export interface LoginRequest {
  username: string
  password: string
}

/** 后端登录接口约定返回 { token, tokenType, expiresIn, username }。 */
export interface LoginResponse {
  token: string
  tokenType?: string
  expiresIn?: number
  username?: string
}

/**
 * 登录：POST /api/v1/auth/login，JSON {username, password}。
 */
export function login(payload: LoginRequest): Promise<LoginResponse> {
  return request<LoginResponse>('/auth/login', {
    method: 'POST',
    body: payload,
    auth: false,
  })
}

/** 当前登录用户：GET /api/v1/auth/me，携带 Bearer token，返回角色/权限/菜单树。 */
export function fetchCurrentUser(): Promise<MeResponse> {
  return request<MeResponse>('/auth/me')
}
