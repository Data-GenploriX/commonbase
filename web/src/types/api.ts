/**
 * 系统与权限（/me、用户、角色、资源、审计、组织树）及调度 API 契约类型；
 * 字段以 docs/architecture/phase-2.md、phase-3.md 等后端契约为准。
 */

/** 分页响应统一结构：{ items, total, page, size }。 */
export interface PageResult<T> {
  items: T[]
  total: number
  page: number
  size: number
}

/** /auth/me 返回的菜单节点（树，子节点在 children 中）。 */
export interface MenuNode {
  id: number
  parentId: number | null
  code: string
  name: string
  type: string
  path: string | null
  sortOrder: number
  children: MenuNode[]
}

/** GET /api/v1/auth/me 响应。 */
export interface MeResponse {
  id: number
  username: string
  displayName: string
  enabled: boolean
  roles: string[]
  permissions: string[]
  menus: MenuNode[]
}

/** 用户视图中内嵌的角色摘要。 */
export interface RoleSummary {
  id: number
  code: string
  name: string
}

/** UserView。 */
export interface UserView {
  id: number
  username: string
  displayName: string
  enabled: boolean
  roles: RoleSummary[]
  createdAt: string | null
  updatedAt: string | null
}

/** RoleView。 */
export interface RoleView {
  id: number
  code: string
  name: string
  enabled: boolean
  resourceIds: number[]
  createdAt: string | null
  updatedAt: string | null
}

/** 资源类型：MENU 菜单、BUTTON 按钮、API 接口权限。 */
export type ResourceType = 'MENU' | 'BUTTON' | 'API'

/** ResourceView（树节点）。 */
export interface ResourceView {
  id: number
  parentId: number | null
  code: string
  name: string
  type: ResourceType | string
  path: string | null
  method: string | null
  sortOrder: number
  enabled: boolean
  children: ResourceView[]
}

/** AuditLogView。 */
export interface AuditLogView {
  id: number
  actor: string | null
  action: string
  resourceType: string | null
  resourceId: string | null
  result: string
  requestId: string | null
  ip: string | null
  detail: string | null
  createdAt: string | null
}

/** 组织树元数据（预留 SPI 返回）。 */
export interface OrgTree {
  treeKey: string
  name: string
  description: string | null
}

/** GET /api/v1/system/org-trees 响应。 */
export interface OrgTreesResponse {
  available: boolean
  trees: OrgTree[]
}

/**
 * Phase 3 调度 API 契约类型，字段以 docs/architecture/phase-3.md 为准。
 */

/** 并发策略：DISALLOW 同一任务不允许并发，ALLOW 允许并发。 */
export type ConcurrencyPolicy = 'DISALLOW' | 'ALLOW'

/** Misfire 策略：DO_NOTHING 错过不补，FIRE_ONCE_NOW 立即补一次。 */
export type MisfirePolicy = 'DO_NOTHING' | 'FIRE_ONCE_NOW'

/** 运行状态。 */
export type TaskRunStatus = 'QUEUED' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'CANCELED'

/** 触发方式：CRON 定时触发，MANUAL 手动触发。 */
export type TaskTriggerType = 'CRON' | 'MANUAL'

/** TaskDefinitionView：调度任务定义。 */
export interface SchedulerTaskView {
  id: number
  code: string
  name: string
  handlerType: string
  /** Phase 7：允许为空/null，表示仅手动触发（manual-only），不注册 Quartz 触发器。 */
  cronExpression: string | null
  timezone: string
  params: Record<string, unknown> | null
  enabled: boolean
  paused: boolean
  nextFireTime: string | null
  timeoutSeconds: number | null
  retryMaxAttempts: number
  retryBackoffSeconds: number
  concurrencyPolicy: ConcurrencyPolicy
  misfirePolicy: MisfirePolicy
  createdAt: string | null
  updatedAt: string | null
}

/** TaskRunView：一次任务运行。 */
export interface TaskRunView {
  id: number
  runId: string
  taskCode: string
  triggerType: TaskTriggerType
  status: TaskRunStatus
  attempt: number
  idempotencyKey: string
  scheduledFireTime: string | null
  startedAt: string | null
  finishedAt: string | null
  errorMessage: string | null
  createdAt: string | null
}

/** TaskRunLogView：运行日志条目。 */
export interface TaskRunLogView {
  id: number
  runId: string
  attempt: number
  level: string
  message: string
  createdAt: string | null
}

/** 已注册的 TaskHandler 摘要。 */
export interface SchedulerHandlerView {
  handlerType: string
  description: string | null
}

/** GET /api/v1/scheduler/handlers 响应。 */
export interface SchedulerHandlersResponse {
  items: SchedulerHandlerView[]
}

/**
 * 数据权限策略（M4）API 契约类型，字段以 docs/architecture/phase-2.md 与
 * DataPolicyController / DataPolicyView 为准。
 */
export type DataPolicySubjectType = 'USER' | 'ROLE'
export type DataPolicyResourceType = 'DATASET' | 'TABLE' | 'COLUMN'
export type DataPolicyAction = 'QUERY' | 'EXPORT'
export type DataPolicyEffect = 'DENY' | 'MASK'
export type DataPolicyMaskType = 'NULL' | 'PARTIAL'

/** 数据策略列表项/创建更新响应（后端字段为字符串枚举，保留 raw 字符串以识别遗留行）。 */
export interface DataPolicyView {
  id: number
  subjectType: string
  subjectId: string
  resourceType: string
  resourceId: string
  action: string
  effect: string
  maskType: string | null
  enabled: boolean
  createdBy: string | null
  createdAt: string | null
  updatedBy: string | null
  updatedAt: string | null
}

/** POST/PUT /api/v1/system/data-policies 请求体（PUT 为全量字段）。 */
export interface DataPolicyPayload {
  subjectType: DataPolicySubjectType
  subjectId: string
  resourceType: DataPolicyResourceType
  resourceId: string
  action: DataPolicyAction
  effect: DataPolicyEffect
  maskType: DataPolicyMaskType | null
  enabled: boolean
}
