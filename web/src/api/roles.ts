import { request } from '@/api/http'
import type { RoleView } from '@/types/api'

export interface RoleListResponse {
  items: RoleView[]
  total: number
}

/** 角色列表：GET /api/v1/system/roles → { items, total }。 */
export function listRoles(): Promise<RoleListResponse> {
  return request<RoleListResponse>('/system/roles')
}

export interface CreateRolePayload {
  code: string
  name: string
  enabled: boolean
}

/** 创建角色：POST /api/v1/system/roles → 201 RoleView。 */
export function createRole(payload: CreateRolePayload): Promise<RoleView> {
  return request<RoleView>('/system/roles', { method: 'POST', body: payload })
}

export interface UpdateRolePayload {
  name: string
  enabled: boolean
}

/** 更新角色：PUT /api/v1/system/roles/{id}（角色编码不可改）→ RoleView。 */
export function updateRole(id: number, payload: UpdateRolePayload): Promise<RoleView> {
  return request<RoleView>(`/system/roles/${id}`, { method: 'PUT', body: payload })
}

/** 分配权限资源：PUT /api/v1/system/roles/{id}/resources → RoleView。 */
export function assignRoleResources(id: number, resourceIds: number[]): Promise<RoleView> {
  return request<RoleView>(`/system/roles/${id}/resources`, {
    method: 'PUT',
    body: { resourceIds },
  })
}
