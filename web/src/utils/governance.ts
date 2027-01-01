/**
 * Phase 4 数据治理页面共用的展示映射与安全归一化工具。
 * 只做纯前端展示/清洗，不伪造后端数据。
 */

export interface OptionItem<T extends string = string> {
  value: T
  label: string
}

export type TagType = 'success' | 'info' | 'warning' | 'danger' | 'primary'

/* ---------------- 通用 ---------------- */

const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i

/** 判断字符串是否为标准 UUID（资产/列/字段 ID）。 */
export function isUuid(value: unknown): value is string {
  return typeof value === 'string' && UUID_PATTERN.test(value.trim())
}

/** 展示用短 ID；空值安全降级为 —。 */
export function shortId(value: string | null | undefined, length = 8): string {
  if (!value) {
    return '—'
  }
  const text = String(value)
  return text.length > length ? `${text.slice(0, length)}…` : text
}

/** 把后端可能返回的数组、JSON 数组文本或 null 归一化为字符串数组。 */
export function normalizeStringArray(raw: unknown): string[] {
  if (Array.isArray(raw)) {
    return raw.filter((item): item is string => typeof item === 'string')
  }
  if (typeof raw === 'string' && raw.trim()) {
    try {
      const parsed: unknown = JSON.parse(raw)
      if (Array.isArray(parsed)) {
        return parsed.filter((item): item is string => typeof item === 'string')
      }
    } catch {
      // 非 JSON 文本安全忽略
    }
  }
  return []
}

/** 把 params/metrics 等 JSON 对象字段归一化为普通对象；非法值安全降级为 {}。 */
export function normalizeJsonObject(raw: unknown): Record<string, unknown> {
  if (raw && typeof raw === 'object' && !Array.isArray(raw)) {
    return raw as Record<string, unknown>
  }
  if (typeof raw === 'string' && raw.trim()) {
    try {
      const parsed: unknown = JSON.parse(raw)
      if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
        return parsed as Record<string, unknown>
      }
    } catch {
      // 非 JSON 文本按空对象处理
    }
  }
  return {}
}

/** 展示用 JSON 文本：对象紧凑序列化，非法文本原样返回。 */
export function jsonText(raw: unknown): string {
  if (raw === null || raw === undefined || raw === '') {
    return '—'
  }
  if (typeof raw === 'string') {
    const trimmed = raw.trim()
    if (!trimmed) {
      return '—'
    }
    try {
      const parsed: unknown = JSON.parse(trimmed)
      if (parsed && typeof parsed === 'object') {
        return JSON.stringify(parsed)
      }
    } catch {
      // 非法 JSON 原样展示
    }
    return trimmed
  }
  if (typeof raw === 'object') {
    try {
      return JSON.stringify(raw)
    } catch {
      return String(raw)
    }
  }
  return String(raw)
}

/** 展示用表单化的 JSON：对象缩进 2 空格；非法文本原样返回（用于编辑表单回填）。 */
export function jsonPrettyText(raw: unknown): string {
  if (typeof raw === 'string' && raw.trim()) {
    try {
      const parsed: unknown = JSON.parse(raw)
      if (parsed && typeof parsed === 'object') {
        return JSON.stringify(parsed, null, 2)
      }
    } catch {
      return raw
    }
    return raw
  }
  if (raw && typeof raw === 'object') {
    return JSON.stringify(raw, null, 2)
  }
  return '{}'
}

/* ---------------- 数据源 ---------------- */

export const SOURCE_TYPE_FALLBACK_OPTIONS: OptionItem[] = [
  { value: 'POSTGRESQL', label: 'PostgreSQL' },
  { value: 'MYSQL', label: 'MySQL' },
]

export const SYNC_STATUS_OPTIONS: OptionItem[] = [
  { value: 'RUNNING', label: '运行中' },
  { value: 'SUCCEEDED', label: '成功' },
  { value: 'FAILED', label: '失败' },
]

export function syncStatusLabel(status: string | null | undefined): string {
  if (!status) {
    return '—'
  }
  return SYNC_STATUS_OPTIONS.find((item) => item.value === status)?.label ?? status
}

export function syncStatusTag(status: string | null | undefined): TagType {
  if (status === 'SUCCEEDED') {
    return 'success'
  }
  if (status === 'FAILED') {
    return 'danger'
  }
  if (status === 'RUNNING') {
    return 'warning'
  }
  return 'info'
}

/* ---------------- 资产 / 分类分级 ---------------- */

export const ASSET_TYPE_OPTIONS: OptionItem[] = [
  { value: 'PHYSICAL_TABLE', label: '物理表' },
  { value: 'PHYSICAL_VIEW', label: '物理视图' },
  { value: 'LOGICAL_MODEL', label: '逻辑模型' },
  { value: 'WIDE_TABLE', label: '宽表' },
]

export const MODEL_ASSET_TYPE_OPTIONS: OptionItem[] = [
  { value: 'LOGICAL_MODEL', label: '逻辑模型' },
  { value: 'WIDE_TABLE', label: '宽表' },
]

export function assetTypeLabel(assetType: string | null | undefined): string {
  if (!assetType) {
    return '—'
  }
  return ASSET_TYPE_OPTIONS.find((item) => item.value === assetType)?.label ?? assetType
}

export function assetTypeTag(assetType: string | null | undefined): TagType {
  if (assetType === 'PHYSICAL_TABLE') {
    return 'primary'
  }
  if (assetType === 'PHYSICAL_VIEW') {
    return 'info'
  }
  if (assetType === 'LOGICAL_MODEL') {
    return 'warning'
  }
  if (assetType === 'WIDE_TABLE') {
    return 'success'
  }
  return 'info'
}

export const CLASSIFICATION_KIND_OPTIONS: OptionItem[] = [
  { value: 'CATEGORY', label: '业务分类' },
  { value: 'LEVEL', label: '敏感级别' },
]

export function classificationKindLabel(kind: string | null | undefined): string {
  if (!kind) {
    return '—'
  }
  return CLASSIFICATION_KIND_OPTIONS.find((item) => item.value === kind)?.label ?? kind
}

export function classificationKindTag(kind: string | null | undefined): TagType {
  if (kind === 'CATEGORY') {
    return 'primary'
  }
  if (kind === 'LEVEL') {
    return 'warning'
  }
  return 'info'
}

/* ---------------- 模型 ---------------- */

export function modelAssetTypeValue(value: string | null | undefined): 'LOGICAL_MODEL' | 'WIDE_TABLE' {
  return value === 'WIDE_TABLE' ? 'WIDE_TABLE' : 'LOGICAL_MODEL'
}

/* ---------------- Phase 7：模型执行与宽表物化 ---------------- */

export interface BaseAssetQueryInfo {
  assetType: string
  enabled?: boolean | null
  active?: boolean | null
  executionSourceId?: number | null
  definitionSql?: string | null
  materializedAssetId?: string | null
}

export interface BaseAssetQueryability {
  queryable: boolean
  reason: string
}

/**
 * 数据集基座可查询性提示（与 Phase 7 后端校验口径对齐）：
 * - 物理表/视图：需启用且未失效；
 * - 逻辑模型：需启用、已绑定执行数据源且 definition_sql 非空；
 * - 宽表：需启用且已完成物化（materializedAssetId 存在）。
 * 数据源层面的禁用/连通性仍由后端校验，这里只做前端提示。
 */
export function baseAssetQueryability(asset: BaseAssetQueryInfo): BaseAssetQueryability {
  if (asset.enabled === false) {
    return { queryable: false, reason: '资产已停用' }
  }
  if (asset.assetType === 'LOGICAL_MODEL') {
    if (asset.executionSourceId === null || asset.executionSourceId === undefined) {
      return { queryable: false, reason: '未绑定执行数据源（executionSourceId）' }
    }
    if (!asset.definitionSql || !asset.definitionSql.trim()) {
      return { queryable: false, reason: '缺少定义 SQL（definitionSql）' }
    }
    return { queryable: true, reason: '' }
  }
  if (asset.assetType === 'WIDE_TABLE') {
    if (!asset.materializedAssetId) {
      return { queryable: false, reason: '尚未物化，需先在“模型与宽表”执行物化' }
    }
    return { queryable: true, reason: '' }
  }
  if (asset.assetType === 'PHYSICAL_TABLE' || asset.assetType === 'PHYSICAL_VIEW') {
    if (asset.active === false) {
      return { queryable: false, reason: '资产已失效，需重新同步元数据' }
    }
    return { queryable: true, reason: '' }
  }
  return { queryable: false, reason: '不支持的基座资产类型' }
}

/* ---------------- 血缘 ---------------- */

export const LINEAGE_DIRECTION_OPTIONS: OptionItem[] = [
  { value: 'UPSTREAM', label: '上游（UPSTREAM）' },
  { value: 'DOWNSTREAM', label: '下游（DOWNSTREAM）' },
  { value: 'BOTH', label: '双向（BOTH）' },
]

export const LINEAGE_EDGE_TYPE_OPTIONS: OptionItem[] = [
  { value: 'ASSET', label: '资产（ASSET）' },
  { value: 'COLUMN', label: '列（COLUMN）' },
]

export function lineageOriginLabel(origin: string | null | undefined): string {
  if (origin === 'MODEL_MAPPING') {
    return '模型映射'
  }
  if (origin === 'WIDE_TABLE') {
    return '宽表字段映射'
  }
  if (origin === 'MANUAL') {
    return '手工添加'
  }
  return origin || '—'
}

export function lineageOriginTag(origin: string | null | undefined): TagType {
  if (origin === 'MANUAL') {
    return 'warning'
  }
  if (origin === 'MODEL_MAPPING') {
    return 'primary'
  }
  if (origin === 'WIDE_TABLE') {
    return 'success'
  }
  return 'info'
}

export function lineageEdgeTypeLabel(type: string | null | undefined): string {
  if (type === 'ASSET') {
    return '资产'
  }
  if (type === 'COLUMN') {
    return '列'
  }
  return type || '—'
}

/* ---------------- 质量 ---------------- */

export const QUALITY_RULE_TYPE_OPTIONS: OptionItem[] = [
  { value: 'NOT_NULL', label: '非空（NOT_NULL）' },
  { value: 'UNIQUE', label: '唯一（UNIQUE）' },
  { value: 'REGEX', label: '正则（REGEX）' },
  { value: 'RANGE', label: '范围（RANGE）' },
  { value: 'ROW_COUNT', label: '行数（ROW_COUNT）' },
]

export function qualityRuleTypeLabel(ruleType: string | null | undefined): string {
  if (!ruleType) {
    return '—'
  }
  return QUALITY_RULE_TYPE_OPTIONS.find((item) => item.value === ruleType)?.label ?? ruleType
}

export function qualityRuleTypeTag(ruleType: string | null | undefined): TagType {
  if (ruleType === 'ROW_COUNT') {
    return 'warning'
  }
  if (ruleType === 'UNIQUE') {
    return 'primary'
  }
  if (ruleType === 'REGEX' || ruleType === 'RANGE') {
    return 'success'
  }
  return 'info'
}

export const QUALITY_SEVERITY_OPTIONS: OptionItem[] = [
  { value: 'ERROR', label: '错误（ERROR）' },
  { value: 'WARN', label: '警告（WARN）' },
  { value: 'INFO', label: '提示（INFO）' },
]

export function qualitySeverityTag(severity: string | null | undefined): TagType {
  if (severity === 'ERROR') {
    return 'danger'
  }
  if (severity === 'WARN') {
    return 'warning'
  }
  if (severity === 'INFO') {
    return 'info'
  }
  return 'info'
}

export const QUALITY_RESULT_STATUS_OPTIONS: OptionItem[] = [
  { value: 'PASSED', label: '通过' },
  { value: 'FAILED', label: '未通过' },
  { value: 'ERROR', label: '执行错误' },
]

export function qualityResultStatusLabel(status: string | null | undefined): string {
  if (!status) {
    return '—'
  }
  return QUALITY_RESULT_STATUS_OPTIONS.find((item) => item.value === status)?.label ?? status
}

export function qualityResultStatusTag(status: string | null | undefined): TagType {
  if (status === 'PASSED') {
    return 'success'
  }
  if (status === 'FAILED') {
    return 'danger'
  }
  if (status === 'ERROR') {
    return 'warning'
  }
  return 'info'
}

/** 各规则类型的 params JSON 示例，仅作为表单提示，不替代后端校验。 */
export function ruleParamsExample(ruleType: string): string {
  switch (ruleType) {
    case 'REGEX':
      return '{"pattern": "^[0-9]+$"}'
    case 'RANGE':
      return '{"min": 0, "max": 100}'
    case 'ROW_COUNT':
      return '{"min": 1}'
    case 'UNIQUE':
    case 'NOT_NULL':
    default:
      return '{}'
  }
}

/* ---------------- Phase 7：采集 / 运行 / 批次 ---------------- */

export const COLLECTION_WRITE_MODE_OPTIONS: OptionItem[] = [
  { value: 'FULL_OVERWRITE', label: '全量替换（FULL_OVERWRITE）' },
  { value: 'APPEND', label: '追加（APPEND）' },
]

export function collectionWriteModeLabel(mode: string | null | undefined): string {
  if (!mode) {
    return '—'
  }
  return COLLECTION_WRITE_MODE_OPTIONS.find((item) => item.value === mode)?.label ?? mode
}

export function collectionWriteModeTag(mode: string | null | undefined): TagType {
  if (mode === 'APPEND') {
    return 'warning'
  }
  if (mode === 'FULL_OVERWRITE') {
    return 'primary'
  }
  return 'info'
}

/** 采集/宽表/质量批次运行状态（V7 注释使用 CANCELLED，调度运行使用 CANCELED，两者都兼容）。 */
export const OPERATION_RUN_STATUS_OPTIONS: OptionItem[] = [
  { value: 'QUEUED', label: '排队中' },
  { value: 'RUNNING', label: '运行中' },
  { value: 'SUCCEEDED', label: '成功' },
  { value: 'FAILED', label: '失败' },
  { value: 'CANCELLED', label: '已取消' },
]

export function operationRunStatusLabel(status: string | null | undefined): string {
  if (!status) {
    return '—'
  }
  if (status === 'CANCELED') {
    return '已取消'
  }
  return OPERATION_RUN_STATUS_OPTIONS.find((item) => item.value === status)?.label ?? status
}

export function operationRunStatusTag(status: string | null | undefined): TagType {
  if (status === 'SUCCEEDED') {
    return 'success'
  }
  if (status === 'FAILED') {
    return 'danger'
  }
  if (status === 'RUNNING') {
    return 'warning'
  }
  if (status === 'QUEUED') {
    return 'primary'
  }
  return 'info'
}

/** 运行是否为进行中（用于运行历史轮询）。 */
export function isActiveOperationRun(status: string | null | undefined): boolean {
  return status === 'QUEUED' || status === 'RUNNING'
}
