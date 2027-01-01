/**
 * 数据权限策略（M4）页面共用的展示映射、表单模型、校验与归一化工具。
 *
 * 后端事实（DataPolicyController / DataPermissionPolicyService / PermissionEvaluator）：
 * - 主体：USER 使用 sys_user.id 数字字符串；ROLE 使用 sys_role.id 数字字符串；ORG_NODE 当前无默认解析器。
 * - 资源：DATASET/TABLE/COLUMN 的稳定 UUID（查询路径 [DATASET, TABLE, COLUMN]）。
 * - 动作：仅 QUERY / EXPORT 会被 PermissionEvaluator 实际匹配。
 * - 效果：DENY 或 MASK；MASK 仅允许 COLUMN，且 maskType 为 NULL/PARTIAL；DENY 时 maskType 必须为空。
 *
 * 本模块不伪造后端校验：只把“可生效”的支持范围前置到 UI，遗留/不支持的行由页面只读展示并提示。
 */
import type {
  DataPolicyAction,
  DataPolicyEffect,
  DataPolicyMaskType,
  DataPolicyPayload,
  DataPolicyResourceType,
  DataPolicySubjectType,
  DataPolicyView,
} from '@/types/api'
import { shortId } from '@/utils/governance'

export interface PolicyOption<T extends string = string> {
  value: T
  label: string
}

export const DATA_POLICY_SUBJECT_TYPE_OPTIONS: PolicyOption<DataPolicySubjectType>[] = [
  { value: 'USER', label: '用户（USER）' },
  { value: 'ROLE', label: '角色（ROLE）' },
]

export const DATA_POLICY_RESOURCE_TYPE_OPTIONS: PolicyOption<DataPolicyResourceType>[] = [
  { value: 'DATASET', label: '数据集（DATASET）' },
  { value: 'TABLE', label: '表/资产（TABLE）' },
  { value: 'COLUMN', label: '列（COLUMN）' },
]

export const DATA_POLICY_ACTION_OPTIONS: PolicyOption<DataPolicyAction>[] = [
  { value: 'QUERY', label: '查询（QUERY）' },
  { value: 'EXPORT', label: '导出（EXPORT）' },
]

export const DATA_POLICY_EFFECT_OPTIONS: PolicyOption<DataPolicyEffect>[] = [
  { value: 'DENY', label: '拒绝（DENY）' },
  { value: 'MASK', label: '脱敏（MASK）' },
]

export const DATA_POLICY_MASK_TYPE_OPTIONS: PolicyOption<DataPolicyMaskType>[] = [
  { value: 'NULL', label: '置空（NULL）' },
  { value: 'PARTIAL', label: '部分脱敏（PARTIAL）' },
]

const NUMERIC_ID_PATTERN = /^\d+$/
/** 不带 trim 的严格 UUID 校验：遗留行里带空白的 ID 实际不会命中查询路径。 */
const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i

export function isSupportedSubjectType(value: unknown): value is DataPolicySubjectType {
  return value === 'USER' || value === 'ROLE'
}

export function isSupportedResourceType(value: unknown): value is DataPolicyResourceType {
  return value === 'DATASET' || value === 'TABLE' || value === 'COLUMN'
}

export function isSupportedAction(value: unknown): value is DataPolicyAction {
  return value === 'QUERY' || value === 'EXPORT'
}

export function isSupportedEffect(value: unknown): value is DataPolicyEffect {
  return value === 'DENY' || value === 'MASK'
}

export function isSupportedMaskType(value: unknown): value is DataPolicyMaskType {
  return value === 'NULL' || value === 'PARTIAL'
}

/** 选项中文标签；未知值原样返回，便于展示后端遗留值。 */
export function dataPolicyOptionLabel<T extends string>(
  options: ReadonlyArray<PolicyOption<T>>,
  value: string | null | undefined,
): string {
  if (!value) {
    return '—'
  }
  return options.find((option) => option.value === value)?.label ?? value
}

function asNullableString(value: unknown): string | null {
  return typeof value === 'string' ? value : null
}

/**
 * 归一化后端列表项：保留主体/资源 ID 字符串（绝不 Number() 强转），
 * 缺失/非法项返回 null；未知枚举值原样保留以便识别遗留行。
 */
export function normalizeDataPolicyView(raw: unknown): DataPolicyView | null {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) {
    return null
  }
  const record = raw as Record<string, unknown>
  const id = typeof record.id === 'number' ? record.id : Number(record.id)
  if (!Number.isFinite(id) || id <= 0) {
    return null
  }
  const subjectType = asNullableString(record.subjectType)
  const subjectId = asNullableString(record.subjectId)
  const resourceType = asNullableString(record.resourceType)
  const resourceId = asNullableString(record.resourceId)
  const action = asNullableString(record.action)
  const effect = asNullableString(record.effect)
  if (
    !subjectType ||
    !subjectId ||
    !resourceType ||
    !resourceId ||
    !action ||
    !effect
  ) {
    return null
  }
  return {
    id,
    subjectType,
    subjectId,
    resourceType,
    resourceId,
    action,
    effect,
    maskType: asNullableString(record.maskType),
    enabled: record.enabled !== false,
    createdBy: asNullableString(record.createdBy),
    createdAt: asNullableString(record.createdAt),
    updatedBy: asNullableString(record.updatedBy),
    updatedAt: asNullableString(record.updatedAt),
  }
}

export interface PolicyRowSupport {
  /** 当前 UI 是否支持编辑/删除该策略；仅受支持的“有效”策略才允许变更。 */
  supported: boolean
  /** 不支持的原因（中文，用于 tooltip/提示）；受支持时为空数组。 */
  reasons: string[]
}

/**
 * 判断一行策略是否落在当前 UI/后端实际支持的范围内。
 * 不支持的遗留行（ORG_NODE、PREVIEW、非数字主体 ID、非 UUID 资源 ID、非法 MASK 组合等）
 * 只读展示并提示，不静默改写或删除。
 */
export function evaluatePolicyRowSupport(row: DataPolicyView): PolicyRowSupport {
  const reasons: string[] = []
  if (!isSupportedSubjectType(row.subjectType)) {
    reasons.push(`主体类型「${row.subjectType || '空'}」不受支持（仅 USER/ROLE）`)
  } else if (!NUMERIC_ID_PATTERN.test(row.subjectId)) {
    reasons.push('主体 ID 不是数字 ID（USER/ROLE 需使用 sys_user.id / sys_role.id）')
  }

  if (!isSupportedResourceType(row.resourceType)) {
    reasons.push(`资源类型「${row.resourceType || '空'}」不受支持（仅 DATASET/TABLE/COLUMN）`)
  } else if (!UUID_PATTERN.test(row.resourceId)) {
    reasons.push('资源 ID 不是标准 UUID（实际查询路径无法命中）')
  }

  if (!isSupportedAction(row.action)) {
    reasons.push(`动作「${row.action || '空'}」不受支持（仅 QUERY/EXPORT）`)
  }

  if (!isSupportedEffect(row.effect)) {
    reasons.push(`效果「${row.effect || '空'}」不受支持（仅 DENY/MASK）`)
  } else if (row.effect === 'MASK') {
    if (row.resourceType !== 'COLUMN') {
      reasons.push('MASK 仅允许用于 COLUMN 资源')
    }
    if (!isSupportedMaskType(row.maskType)) {
      reasons.push('MASK 需要 maskType 为 NULL/PARTIAL')
    }
  } else if (row.maskType !== null && row.maskType !== '') {
    reasons.push('DENY 不应携带 maskType')
  }

  return { supported: reasons.length === 0, reasons }
}

export function isPolicyRowSupported(row: DataPolicyView): boolean {
  return evaluatePolicyRowSupport(row).supported
}

/** 表单模型：maskType 用空字符串表示未选择（DENY 或尚未选择脱敏方式）。 */
export interface DataPolicyFormModel {
  subjectType: DataPolicySubjectType
  subjectId: string
  resourceType: DataPolicyResourceType
  resourceId: string
  action: DataPolicyAction
  effect: DataPolicyEffect
  maskType: DataPolicyMaskType | ''
  enabled: boolean
}

/** 新建策略表单默认值：DENY + DATASET，避免默认产生 MASK 组合。 */
export function createDataPolicyForm(): DataPolicyFormModel {
  return {
    subjectType: 'USER',
    subjectId: '',
    resourceType: 'DATASET',
    resourceId: '',
    action: 'QUERY',
    effect: 'DENY',
    maskType: '',
    enabled: true,
  }
}

/** 受支持的行转表单模型；遗留/不支持行返回 null（页面只读展示）。 */
export function policyToForm(row: DataPolicyView): DataPolicyFormModel | null {
  if (!evaluatePolicyRowSupport(row).supported) {
    return null
  }
  return {
    subjectType: row.subjectType as DataPolicySubjectType,
    subjectId: row.subjectId,
    resourceType: row.resourceType as DataPolicyResourceType,
    resourceId: row.resourceId,
    action: row.action as DataPolicyAction,
    effect: row.effect as DataPolicyEffect,
    maskType:
      row.effect === 'MASK' && isSupportedMaskType(row.maskType) ? row.maskType : '',
    enabled: row.enabled !== false,
  }
}

/**
 * 根据资源类型/效果联动清理非法组合（组件在切换字段时调用）：
 * - 非 COLUMN 资源不允许 MASK，自动回落为 DENY；
 * - 非 MASK 清空 maskType；MASK 下保留已选的 NULL/PARTIAL，否则置空等待选择。
 */
export function syncPolicyFormConstraints(form: DataPolicyFormModel): DataPolicyFormModel {
  let effect = form.effect
  let maskType = form.maskType
  if (form.resourceType !== 'COLUMN' && effect === 'MASK') {
    effect = 'DENY'
  }
  if (effect !== 'MASK') {
    maskType = ''
  } else if (!isSupportedMaskType(maskType)) {
    maskType = ''
  }
  if (effect === form.effect && maskType === form.maskType) {
    return form
  }
  return { ...form, effect, maskType }
}

/**
 * 表单校验：返回第一条错误文案或 null。
 * 与后端一致校验 effect/mask 规则与长度上限，并额外校验“可生效”的 ID 格式
 * （USER/ROLE 数字 ID、资源标准 UUID）；这些格式也是后端查询路径实际使用的标识。
 */
export function validatePolicyForm(form: DataPolicyFormModel): string | null {
  const subjectId = form.subjectId.trim()
  const resourceId = form.resourceId.trim()

  if (!isSupportedSubjectType(form.subjectType)) {
    return '主体类型仅支持 USER 或 ROLE'
  }
  if (!subjectId) {
    return '请选择或输入主体 ID'
  }
  if (subjectId.length > 128) {
    return '主体 ID 不能超过 128 个字符'
  }
  if (!NUMERIC_ID_PATTERN.test(subjectId)) {
    return 'USER/ROLE 主体 ID 必须是数字 ID（sys_user.id / sys_role.id）'
  }

  if (!isSupportedResourceType(form.resourceType)) {
    return '资源类型仅支持 DATASET、TABLE 或 COLUMN'
  }
  if (!resourceId) {
    return '请选择或输入资源 ID'
  }
  if (resourceId.length > 256) {
    return '资源 ID 不能超过 256 个字符'
  }
  if (!UUID_PATTERN.test(resourceId)) {
    return '资源 ID 必须是标准 UUID（请从选择器选择或手工输入 UUID）'
  }

  if (!isSupportedAction(form.action)) {
    return '动作仅支持 QUERY 或 EXPORT'
  }
  if (!isSupportedEffect(form.effect)) {
    return '效果仅支持 DENY 或 MASK'
  }
  if (form.effect === 'MASK') {
    if (form.resourceType !== 'COLUMN') {
      return 'MASK 仅允许用于 COLUMN 资源；其他资源请使用 DENY'
    }
    if (!isSupportedMaskType(form.maskType)) {
      return 'MASK 需要选择脱敏方式 NULL 或 PARTIAL'
    }
  } else if (form.maskType !== '') {
    return 'DENY 不能携带脱敏方式（maskType 必须为空）'
  }
  return null
}

/** 构造 POST/PUT 请求体：trim ID；DENY 强制 maskType=null；enabled 缺省 true。 */
export function buildDataPolicyPayload(form: DataPolicyFormModel): DataPolicyPayload {
  const effect = form.effect
  const useMask = effect === 'MASK' && form.resourceType === 'COLUMN'
  return {
    subjectType: form.subjectType,
    subjectId: form.subjectId.trim(),
    resourceType: form.resourceType,
    resourceId: form.resourceId.trim(),
    action: form.action,
    effect,
    maskType:
      useMask && isSupportedMaskType(form.maskType) ? form.maskType : null,
    enabled: form.enabled !== false,
  }
}

export interface DataPolicyFilters {
  subjectType?: string
  subjectId?: string
  resourceType?: string
  resourceId?: string
}

export interface NormalizedDataPolicyFilters {
  subjectType?: DataPolicySubjectType
  subjectId?: string
  resourceType?: DataPolicyResourceType
  resourceId?: string
}

/** 列表筛选归一化：只保留受支持的类型筛选与 trim 后的精确 ID 过滤（空值省略）。 */
export function normalizePolicyFilters(filters: DataPolicyFilters = {}): NormalizedDataPolicyFilters {
  const result: NormalizedDataPolicyFilters = {}
  if (isSupportedSubjectType(filters.subjectType)) {
    result.subjectType = filters.subjectType
  }
  const subjectId = (filters.subjectId ?? '').trim()
  if (subjectId) {
    result.subjectId = subjectId
  }
  if (isSupportedResourceType(filters.resourceType)) {
    result.resourceType = filters.resourceType
  }
  const resourceId = (filters.resourceId ?? '').trim()
  if (resourceId) {
    result.resourceId = resourceId
  }
  return result
}

/** 主体展示：优先解析出的标签（用户名/角色名），否则回退 #ID；未知类型原样显示。 */
export function formatDataPolicySubject(
  type: string,
  id: string,
  resolvedLabel?: string | null,
): string {
  const prefix =
    type === 'USER' ? '用户' : type === 'ROLE' ? '角色' : type || '未知主体'
  const detail = resolvedLabel && resolvedLabel.trim() ? resolvedLabel.trim() : `#${id || '—'}`
  return `${prefix}：${detail}`
}

/** 资源展示：优先解析出的标签（数据集/资产/列名），否则回退短 ID；未知类型原样显示。 */
export function formatDataPolicyResource(
  type: string,
  id: string,
  resolvedLabel?: string | null,
): string {
  const prefix =
    type === 'DATASET'
      ? '数据集'
      : type === 'TABLE'
        ? '表/资产'
        : type === 'COLUMN'
          ? '列'
          : type || '未知资源'
  const detail =
    resolvedLabel && resolvedLabel.trim() ? resolvedLabel.trim() : shortId(id)
  return `${prefix}：${detail}`
}

/** 效果展示：MASK 附带 maskType；未知/异常值原样显示。 */
export function dataPolicyEffectText(
  row: Pick<DataPolicyView, 'effect' | 'maskType'>,
): string {
  const effectLabel = dataPolicyOptionLabel(DATA_POLICY_EFFECT_OPTIONS, row.effect)
  if (row.effect === 'MASK' && row.maskType) {
    return `${effectLabel} · ${dataPolicyOptionLabel(DATA_POLICY_MASK_TYPE_OPTIONS, row.maskType)}`
  }
  return effectLabel
}
