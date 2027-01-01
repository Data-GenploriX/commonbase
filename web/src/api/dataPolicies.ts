import { buildQuery, request } from '@/api/http'
import type { DataPolicyPayload, DataPolicyView, PageResult } from '@/types/api'

export interface DataPolicyQuery {
  subjectType?: string
  subjectId?: string
  resourceType?: string
  resourceId?: string
  page?: number
  size?: number
}

/**
 * 数据策略列表：GET /api/v1/system/data-policies
 * ?subjectType=&subjectId=&resourceType=&resourceId=&page=&size=
 * → { items, total, page, size }（后端按 id 倒序；size 上限 100）。
 */
export function listDataPolicies(
  query: DataPolicyQuery = {},
): Promise<PageResult<DataPolicyView>> {
  const qs = buildQuery({
    subjectType: query.subjectType,
    subjectId: query.subjectId,
    resourceType: query.resourceType,
    resourceId: query.resourceId,
    page: query.page,
    size: query.size,
  })
  return request<PageResult<DataPolicyView>>(`/system/data-policies${qs}`)
}

/** 新建数据策略：POST /api/v1/system/data-policies → 201 DataPolicyView。 */
export function createDataPolicy(payload: DataPolicyPayload): Promise<DataPolicyView> {
  return request<DataPolicyView>('/system/data-policies', {
    method: 'POST',
    body: payload,
  })
}

/** 更新数据策略：PUT /api/v1/system/data-policies/{id}（全量字段）→ DataPolicyView。 */
export function updateDataPolicy(
  id: number,
  payload: DataPolicyPayload,
): Promise<DataPolicyView> {
  return request<DataPolicyView>(`/system/data-policies/${encodeURIComponent(String(id))}`, {
    method: 'PUT',
    body: payload,
  })
}

/** 删除数据策略：DELETE /api/v1/system/data-policies/{id} → 204。 */
export function deleteDataPolicy(id: number): Promise<void> {
  return request<void>(`/system/data-policies/${encodeURIComponent(String(id))}`, {
    method: 'DELETE',
  })
}
