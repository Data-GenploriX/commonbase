import { request } from '@/api/http'
import type { OrgTreesResponse } from '@/types/api'

/** 组织树预留入口：GET /api/v1/system/org-trees（权限 system:org:read）。 */
export function fetchOrgTrees(): Promise<OrgTreesResponse> {
  return request<OrgTreesResponse>('/system/org-trees')
}
