import { buildQuery, request } from '@/api/http'
import type {
  ConcurrencyPolicy,
  MisfirePolicy,
  PageResult,
  SchedulerHandlerView,
  SchedulerHandlersResponse,
  SchedulerTaskView,
  TaskRunLogView,
  TaskRunStatus,
  TaskRunView,
} from '@/types/api'

/**
 * 调度模块 API 封装，路径与字段以 docs/architecture/phase-3.md 为准。
 * 所有接口都经 http.ts 统一附带 token；401 由全局处理清理会话并跳转登录页。
 */

export interface SchedulerTaskQuery {
  page?: number
  size?: number
  /** 按任务编码/名称模糊搜索 */
  keyword?: string
}

/** 任务列表：GET /api/v1/scheduler/tasks?page=&size=&keyword= → PageResult<TaskDefinitionView>。 */
export function listSchedulerTasks(
  query: SchedulerTaskQuery = {},
): Promise<PageResult<SchedulerTaskView>> {
  const qs = buildQuery({ page: query.page, size: query.size, keyword: query.keyword })
  return request<PageResult<SchedulerTaskView>>(`/scheduler/tasks${qs}`)
}

/** 任务详情：GET /api/v1/scheduler/tasks/{id} → TaskDefinitionView。 */
export function getSchedulerTask(id: number): Promise<SchedulerTaskView> {
  return request<SchedulerTaskView>(`/scheduler/tasks/${id}`)
}

/** PUT 请求字段：与创建相同，但不含不可修改的 code。 */
export interface SchedulerTaskUpdatePayload {
  name: string
  handlerType: string
  /** Phase 7：传空字符串表示仅手动任务（manual-only），不注册 Quartz 定时触发器。 */
  cronExpression: string
  timezone: string
  params: Record<string, unknown>
  enabled: boolean
  timeoutSeconds: number | null
  retryMaxAttempts: number
  retryBackoffSeconds: number
  concurrencyPolicy: ConcurrencyPolicy
  misfirePolicy: MisfirePolicy
}

/** POST 请求字段：在更新字段基础上增加唯一且创建后不可修改的 code。 */
export interface SchedulerTaskCreatePayload extends SchedulerTaskUpdatePayload {
  code: string
}

/** 创建任务：POST /api/v1/scheduler/tasks → 201 TaskDefinitionView。 */
export function createSchedulerTask(
  payload: SchedulerTaskCreatePayload,
): Promise<SchedulerTaskView> {
  return request<SchedulerTaskView>('/scheduler/tasks', { method: 'POST', body: payload })
}

/** 更新任务：PUT /api/v1/scheduler/tasks/{id} → TaskDefinitionView（code 不可修改）。 */
export function updateSchedulerTask(
  id: number,
  payload: SchedulerTaskUpdatePayload,
): Promise<SchedulerTaskView> {
  return request<SchedulerTaskView>(`/scheduler/tasks/${id}`, { method: 'PUT', body: payload })
}

/** 删除任务：DELETE /api/v1/scheduler/tasks/{id} → 204；存在进行中的运行会返回 409。 */
export function deleteSchedulerTask(id: number): Promise<void> {
  return request<void>(`/scheduler/tasks/${id}`, { method: 'DELETE' })
}

/** 暂停任务：POST /api/v1/scheduler/tasks/{id}/pause → TaskDefinitionView（paused=true）。 */
export function pauseSchedulerTask(id: number): Promise<SchedulerTaskView> {
  return request<SchedulerTaskView>(`/scheduler/tasks/${id}/pause`, { method: 'POST' })
}

/** 恢复任务：POST /api/v1/scheduler/tasks/{id}/resume → TaskDefinitionView（paused=false）。 */
export function resumeSchedulerTask(id: number): Promise<SchedulerTaskView> {
  return request<SchedulerTaskView>(`/scheduler/tasks/${id}/resume`, { method: 'POST' })
}

export interface TriggerTaskPayload {
  idempotencyKey?: string
}

/** 立即触发：POST /api/v1/scheduler/tasks/{id}/trigger → 201 TaskRunView（请求体可选）。 */
export function triggerSchedulerTask(
  id: number,
  payload: TriggerTaskPayload = {},
): Promise<TaskRunView> {
  const body: TriggerTaskPayload = {}
  if (payload.idempotencyKey) {
    body.idempotencyKey = payload.idempotencyKey
  }
  return request<TaskRunView>(`/scheduler/tasks/${id}/trigger`, { method: 'POST', body })
}

export interface SchedulerRunQuery {
  taskCode?: string
  status?: TaskRunStatus | ''
  page?: number
  size?: number
}

/** 运行历史：GET /api/v1/scheduler/runs?taskCode=&status=&page=&size= → PageResult<TaskRunView>。 */
export function listSchedulerRuns(
  query: SchedulerRunQuery = {},
): Promise<PageResult<TaskRunView>> {
  const qs = buildQuery({
    taskCode: query.taskCode,
    status: query.status,
    page: query.page,
    size: query.size,
  })
  return request<PageResult<TaskRunView>>(`/scheduler/runs${qs}`)
}

/** 运行详情：GET /api/v1/scheduler/runs/{runId} → TaskRunView。 */
export function getSchedulerRun(runId: string): Promise<TaskRunView> {
  return request<TaskRunView>(`/scheduler/runs/${encodeURIComponent(runId)}`)
}

export interface SchedulerRunLogQuery {
  page?: number
  size?: number
}

/** 运行日志：GET /api/v1/scheduler/runs/{runId}/logs?page=&size= → PageResult<TaskRunLogView>。 */
export function listSchedulerRunLogs(
  runId: string,
  query: SchedulerRunLogQuery = {},
): Promise<PageResult<TaskRunLogView>> {
  const qs = buildQuery({ page: query.page, size: query.size })
  return request<PageResult<TaskRunLogView>>(
    `/scheduler/runs/${encodeURIComponent(runId)}/logs${qs}`,
  )
}

/** Handler 列表：GET /api/v1/scheduler/handlers → { items: [{ handlerType, description }] }。 */
export async function listSchedulerHandlers(): Promise<SchedulerHandlerView[]> {
  const result = await request<SchedulerHandlersResponse>('/scheduler/handlers')
  return Array.isArray(result?.items) ? result.items : []
}
