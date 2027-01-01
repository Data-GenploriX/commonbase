import { buildQuery, request } from '@/api/http'
import type { PageResult, UserView } from '@/types/api'

export interface UserQuery {
  page?: number
  size?: number
  keyword?: string
}

/** 用户列表：GET /api/v1/system/users?page=&size=&keyword= → PageResult<UserView>。 */
export function listUsers(query: UserQuery = {}): Promise<PageResult<UserView>> {
  const qs = buildQuery({ page: query.page, size: query.size, keyword: query.keyword })
  return request<PageResult<UserView>>(`/system/users${qs}`)
}

export interface CreateUserPayload {
  username: string
  password: string
  displayName: string
  enabled: boolean
  roleIds: number[]
}

/** 创建用户：POST /api/v1/system/users → 201 UserView。 */
export function createUser(payload: CreateUserPayload): Promise<UserView> {
  return request<UserView>('/system/users', { method: 'POST', body: payload })
}

export interface UpdateUserPayload {
  displayName: string
  enabled: boolean
}

/** 更新用户：PUT /api/v1/system/users/{id}（用户名不可改）→ UserView。 */
export function updateUser(id: number, payload: UpdateUserPayload): Promise<UserView> {
  return request<UserView>(`/system/users/${id}`, { method: 'PUT', body: payload })
}

/** 分配角色：PUT /api/v1/system/users/{id}/roles → UserView。 */
export function assignUserRoles(id: number, roleIds: number[]): Promise<UserView> {
  return request<UserView>(`/system/users/${id}/roles`, { method: 'PUT', body: { roleIds } })
}

/** 重置密码：POST /api/v1/system/users/{id}/reset-password → 204。 */
export function resetUserPassword(id: number, password: string): Promise<void> {
  return request<void>(`/system/users/${id}/reset-password`, {
    method: 'POST',
    body: { password },
  })
}
