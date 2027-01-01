import { request } from '@/api/http'
import type { ResourceView } from '@/types/api'

/** 菜单/权限资源树：GET /api/v1/system/resources/tree → { items: ResourceView[] }。 */
export function fetchResourceTree(): Promise<{ items: ResourceView[] }> {
  return request<{ items: ResourceView[] }>('/system/resources/tree')
}

export interface ResourcePayload {
  parentId: number | null
  code: string
  name: string
  type: string
  path: string | null
  method: string | null
  sortOrder: number
  enabled: boolean
}

/** 创建资源：POST /api/v1/system/resources → 201 ResourceView。 */
export function createResource(payload: ResourcePayload): Promise<ResourceView> {
  return request<ResourceView>('/system/resources', { method: 'POST', body: payload })
}

/** 更新资源：PUT /api/v1/system/resources/{id} → ResourceView。 */
export function updateResource(id: number, payload: ResourcePayload): Promise<ResourceView> {
  return request<ResourceView>(`/system/resources/${id}`, { method: 'PUT', body: payload })
}

/** 删除资源：DELETE /api/v1/system/resources/{id} → 204；有子节点时后端返回 409。 */
export function deleteResource(id: number): Promise<void> {
  return request<void>(`/system/resources/${id}`, { method: 'DELETE' })
}
