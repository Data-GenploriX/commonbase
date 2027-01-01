import { buildQuery, request } from '@/api/http'
import type { AuditLogView, PageResult } from '@/types/api'

export interface AuditQuery {
  actor?: string
  action?: string
  /** ISO-8601 时间 */
  from?: string
  /** ISO-8601 时间 */
  to?: string
  page?: number
  size?: number
}

/** 审计日志：GET /api/v1/system/audit-logs → PageResult<AuditLogView>，按 createdAt 倒序。 */
export function listAuditLogs(query: AuditQuery = {}): Promise<PageResult<AuditLogView>> {
  const qs = buildQuery({
    actor: query.actor,
    action: query.action,
    from: query.from,
    to: query.to,
    page: query.page,
    size: query.size,
  })
  return request<PageResult<AuditLogView>>(`/system/audit-logs${qs}`)
}
