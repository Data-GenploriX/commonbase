/**
 * Phase 8 数据产品集市展示映射与归一化工具。
 * 只做纯前端展示/清洗/类型转换，不伪造后端数据；交付查询由后端白名单校验并绑定参数。
 */

import type {
  ApplicationStatus,
  GrantStatus,
  MarketField,
  MarketProduct,
  MarketVersion,
  ProductDeliveryMode,
  ProductStatus,
} from '@/types/market'

export interface MarketOption {
  value: string
  label: string
}

export type MarketTagType = 'primary' | 'success' | 'info' | 'warning' | 'danger'

/* ---------------- 选项 ---------------- */

export const PRODUCT_STATUS_OPTIONS: MarketOption[] = [
  { value: 'DRAFT', label: '草稿（DRAFT）' },
  { value: 'PENDING_REVIEW', label: '待审核（PENDING_REVIEW）' },
  { value: 'PUBLISHED', label: '已上架（PUBLISHED）' },
  { value: 'OFFLINE', label: '已下架（OFFLINE）' },
]

export const APPLICATION_STATUS_OPTIONS: MarketOption[] = [
  { value: 'PENDING', label: '待审批（PENDING）' },
  { value: 'APPROVED', label: '已批准（APPROVED）' },
  { value: 'REJECTED', label: '已拒绝（REJECTED）' },
  { value: 'CANCELLED', label: '已取消（CANCELLED）' },
]

export const GRANT_STATUS_OPTIONS: MarketOption[] = [
  { value: 'ACTIVE', label: '生效中（ACTIVE）' },
  { value: 'EXPIRED', label: '已过期（EXPIRED）' },
  { value: 'REVOKED', label: '已撤销（REVOKED）' },
]

export const DELIVERY_MODE_OPTIONS: MarketOption[] = [
  { value: 'API', label: 'API 在线查询' },
  { value: 'FILE', label: 'FILE 文件导出（CSV）' },
]

/* ---------------- 产品状态 ---------------- */

export function productStatusLabel(status: string | null | undefined): string {
  switch ((status ?? '').toUpperCase()) {
    case 'DRAFT':
      return '草稿'
    case 'PENDING_REVIEW':
      return '待审核'
    case 'PUBLISHED':
      return '已上架'
    case 'OFFLINE':
      return '已下架'
    default:
      return status || '未知'
  }
}

export function productStatusTag(status: string | null | undefined): MarketTagType {
  switch ((status ?? '').toUpperCase()) {
    case 'PUBLISHED':
      return 'success'
    case 'PENDING_REVIEW':
      return 'warning'
    case 'OFFLINE':
      return 'info'
    case 'DRAFT':
      return 'info'
    default:
      return 'info'
  }
}

/* ---------------- 交付方式 ---------------- */

export function deliveryModeLabel(mode: string | null | undefined): string {
  switch ((mode ?? '').toUpperCase()) {
    case 'API':
      return 'API 在线查询'
    case 'FILE':
      return 'FILE 文件导出'
    default:
      return mode || '—'
  }
}

export function deliveryModeTag(mode: string | null | undefined): MarketTagType {
  switch ((mode ?? '').toUpperCase()) {
    case 'API':
      return 'primary'
    case 'FILE':
      return 'warning'
    default:
      return 'info'
  }
}

/* ---------------- 版本状态 ---------------- */

export function versionStatusLabel(status: string | null | undefined): string {
  switch ((status ?? '').toUpperCase()) {
    case 'PENDING_REVIEW':
      return '待审核'
    case 'PUBLISHED':
      return '已发布'
    case 'REJECTED':
      return '已拒绝'
    case 'SUPERSEDED':
      return '已被替代'
    default:
      return status || '—'
  }
}

export function versionStatusTag(status: string | null | undefined): MarketTagType {
  switch ((status ?? '').toUpperCase()) {
    case 'PUBLISHED':
      return 'success'
    case 'PENDING_REVIEW':
      return 'warning'
    case 'REJECTED':
      return 'danger'
    case 'SUPERSEDED':
      return 'info'
    default:
      return 'info'
  }
}

/* ---------------- 申请状态 ---------------- */

export function applicationStatusLabel(status: string | null | undefined): string {
  switch ((status ?? '').toUpperCase()) {
    case 'PENDING':
      return '待审批'
    case 'APPROVED':
      return '已批准'
    case 'REJECTED':
      return '已拒绝'
    case 'CANCELLED':
      return '已取消'
    default:
      return status || '未知'
  }
}

export function applicationStatusTag(status: string | null | undefined): MarketTagType {
  switch ((status ?? '').toUpperCase()) {
    case 'APPROVED':
      return 'success'
    case 'PENDING':
      return 'warning'
    case 'REJECTED':
      return 'danger'
    case 'CANCELLED':
      return 'info'
    default:
      return 'info'
  }
}

/* ---------------- 授权状态与到期判定 ---------------- */

export type GrantDisplayStatus = 'ACTIVE' | 'EXPIRED' | 'REVOKED' | 'NOT_STARTED'

interface GrantTimeShape {
  status?: string | null
  startsAt?: string | null
  expiresAt?: string | null
}

function parseTime(value: string | null | undefined): number | null {
  if (!value) {
    return null
  }
  const time = Date.parse(value)
  return Number.isFinite(time) ? time : null
}

/**
 * 授权展示状态：存储状态 ACTIVE/REVOKED，到期按 expiresAt 判定；
 * 已到生效时间之前（startsAt 在未来）单独标为未生效，便于用户理解为何暂不可交付。
 */
export function grantEffectiveStatus(grant: GrantTimeShape): GrantDisplayStatus {
  const raw = (grant.status ?? '').toUpperCase()
  if (raw === 'REVOKED') {
    return 'REVOKED'
  }
  const now = Date.now()
  if (raw === 'EXPIRED') {
    return 'EXPIRED'
  }
  const startsAt = parseTime(grant.startsAt)
  const expiresAt = parseTime(grant.expiresAt)
  if (expiresAt !== null && expiresAt <= now) {
    return 'EXPIRED'
  }
  if (startsAt !== null && startsAt > now) {
    return 'NOT_STARTED'
  }
  return 'ACTIVE'
}

export function grantDisplayLabel(grant: GrantTimeShape): string {
  switch (grantEffectiveStatus(grant)) {
    case 'ACTIVE':
      return '生效中'
    case 'EXPIRED':
      return '已过期'
    case 'REVOKED':
      return '已撤销'
    case 'NOT_STARTED':
      return '未生效'
    default:
      return '—'
  }
}

export function grantDisplayTag(grant: GrantTimeShape): MarketTagType {
  switch (grantEffectiveStatus(grant)) {
    case 'ACTIVE':
      return 'success'
    case 'EXPIRED':
      return 'warning'
    case 'REVOKED':
      return 'danger'
    case 'NOT_STARTED':
      return 'warning'
    default:
      return 'info'
  }
}

/** 仅存储状态为 ACTIVE 且未过期时可撤销（后端最终校验，过期时后端返回 409）。 */
export function canRevokeGrant(grant: GrantTimeShape): boolean {
  if ((grant.status ?? '').toUpperCase() !== 'ACTIVE') {
    return false
  }
  return grantEffectiveStatus(grant) !== 'EXPIRED'
}

/* ---------------- 字符串/数组归一化 ---------------- */

function asRecord(raw: unknown): Record<string, unknown> | null {
  if (raw && typeof raw === 'object' && !Array.isArray(raw)) {
    return raw as Record<string, unknown>
  }
  return null
}

function cleanString(raw: unknown): string | null {
  if (typeof raw === 'string') {
    const trimmed = raw.trim()
    return trimmed ? trimmed : null
  }
  if (typeof raw === 'number' && Number.isFinite(raw)) {
    return String(raw)
  }
  return null
}

function firstString(...values: unknown[]): string | null {
  for (const value of values) {
    const text = cleanString(value)
    if (text !== null) {
      return text
    }
  }
  return null
}

function firstNumber(...values: unknown[]): number | null {
  for (const value of values) {
    if (typeof value === 'number' && Number.isFinite(value)) {
      return value
    }
    if (typeof value === 'string' && value.trim() !== '' && Number.isFinite(Number(value))) {
      return Number(value)
    }
  }
  return null
}

function uniqueStrings(values: string[]): string[] {
  const seen = new Set<string>()
  const result: string[] = []
  for (const value of values) {
    if (value && !seen.has(value)) {
      seen.add(value)
      result.push(value)
    }
  }
  return result
}

/** 归一化字符串列表：兼容数组、JSON 数组字符串与分隔文本。 */
export function normalizeStringList(raw: unknown, splitPattern: RegExp): string[] {
  if (Array.isArray(raw)) {
    return uniqueStrings(
      raw
        .map((item) => cleanString(item))
        .filter((item): item is string => item !== null),
    )
  }
  if (typeof raw === 'string') {
    const text = raw.trim()
    if (!text) {
      return []
    }
    if (text.startsWith('[')) {
      try {
        const parsed: unknown = JSON.parse(text)
        if (Array.isArray(parsed)) {
          return normalizeStringList(parsed, splitPattern)
        }
      } catch {
        // 非 JSON 数组文本，按分隔文本处理
      }
    }
    return uniqueStrings(
      text
        .split(splitPattern)
        .map((item) => item.trim())
        .filter((item) => item.length > 0),
    )
  }
  return []
}

/** 产品标签：兼容 string[] 与逗号分隔文本。 */
export function normalizeTags(raw: unknown): string[] {
  return normalizeStringList(raw, /[,，]/)
}

/** 字段 ID 列表：兼容 string[]、JSON 数组文本与逗号/空白分隔文本。 */
export function normalizeFieldIds(raw: unknown): string[] {
  return normalizeStringList(raw, /[,，\s]+/)
}

/* ---------------- 字段归一化 ---------------- */

/** 归一化允许字段：兼容 {fieldId|id, name|fieldName, dataType, sourceColumnName, masked} 等命名。 */
export function normalizeMarketField(raw: unknown): MarketField | null {
  const record = asRecord(raw)
  if (!record) {
    const text = cleanString(raw)
    if (!text) {
      return null
    }
    return {
      fieldId: text,
      name: text,
      dataType: null,
      sourceColumnName: null,
      description: null,
      masked: false,
      maskType: null,
    }
  }
  const fieldId = firstString(
    record.fieldId,
    record.field_id,
    record.id,
    record.datasetFieldId,
    record.dataset_field_id,
    record.columnId,
  )
  if (!fieldId) {
    return null
  }
  const name =
    firstString(
      record.name,
      record.fieldName,
      record.field_name,
      record.label,
      record.columnName,
      record.column_name,
    ) ?? fieldId
  const dataType = firstString(record.dataType, record.data_type, record.typeName, record.type)
  const sourceColumnName = firstString(
    record.sourceColumnName,
    record.source_column_name,
    record.sourceColumn,
    record.physicalName,
    record.physicalColumnName,
  )
  const description = firstString(record.description, record.comment, record.remark)
  return {
    fieldId,
    name,
    dataType,
    sourceColumnName,
    description,
    masked: record.masked === true || record.masked === 'true',
    maskType: firstString(record.maskType, record.mask_type),
  }
}

export function normalizeMarketFields(raw: unknown): MarketField[] {
  if (!Array.isArray(raw)) {
    return []
  }
  const fields: MarketField[] = []
  const seen = new Set<string>()
  for (const item of raw) {
    const field = normalizeMarketField(item)
    if (field && !seen.has(field.fieldId)) {
      seen.add(field.fieldId)
      fields.push(field)
    }
  }
  return fields
}

function mergeFields(...groups: MarketField[][]): MarketField[] {
  const seen = new Set<string>()
  const merged: MarketField[] = []
  for (const group of groups) {
    for (const field of group) {
      if (!seen.has(field.fieldId)) {
        seen.add(field.fieldId)
        merged.push(field)
      }
    }
  }
  return merged
}

/** 允许字段下拉展示名：字段名（来源列）· 已脱敏。 */
export function marketFieldLabel(field: MarketField): string {
  const source = field.sourceColumnName ? `（${field.sourceColumnName}）` : ''
  const masked = field.masked ? ' · 已脱敏' : ''
  return `${field.name}${source}${masked}`
}

/* ---------------- 版本归一化 ---------------- */

export function normalizeMarketVersion(raw: unknown): MarketVersion | null {
  const record = asRecord(raw)
  if (!record) {
    return null
  }
  const id = firstString(record.id, record.versionId, record.version_id)
  const versionNo = firstNumber(
    record.versionNo,
    record.version_no,
    record.versionNumber,
    record.version,
    record.no,
  )
  const status = cleanString(record.status)?.toUpperCase() ?? null
  const datasetId = firstString(record.datasetId, record.dataset_id)
  const fields = normalizeMarketFields(
    record.allowedFields ?? record.fields ?? record.allowed_fields,
  )
  const explicitFieldIds = normalizeFieldIds(
    record.fieldIds ?? record.allowedFieldIds ?? record.field_ids ?? record.allowed_field_ids,
  )
  const fieldIds = explicitFieldIds.length > 0 ? explicitFieldIds : fields.map((field) => field.fieldId)
  const deliveryMode =
    cleanString(record.deliveryMode ?? record.delivery_mode)?.toUpperCase() ?? null
  const version: MarketVersion = {
    id,
    versionNo,
    status,
    datasetId,
    fieldIds,
    deliveryMode,
    submittedBy: firstString(record.submittedBy, record.submitted_by),
    submittedAt: firstString(record.submittedAt, record.submitted_at),
    reviewedBy: firstString(record.reviewedBy, record.reviewed_by),
    reviewedAt: firstString(record.reviewedAt, record.reviewed_at),
    reviewComment: firstString(record.reviewComment, record.review_comment),
    createdAt: firstString(record.createdAt, record.created_at),
    fields,
  }
  if (
    !version.id &&
    version.versionNo === null &&
    !version.status &&
    version.fields.length === 0 &&
    version.fieldIds.length === 0
  ) {
    return null
  }
  return version
}

function normalizeVersionList(raw: unknown): MarketVersion[] {
  if (!Array.isArray(raw)) {
    return []
  }
  const versions = raw
    .map((item) => normalizeMarketVersion(item))
    .filter((item): item is MarketVersion => item !== null)
  versions.sort((a, b) => (b.versionNo ?? 0) - (a.versionNo ?? 0))
  return versions
}

/* ---------------- 产品归一化 ---------------- */

/**
 * 归一化产品视图（目录列表/详情、管理列表/详情共用）。
 * - 显式返回的允许字段列表（即使为空）优先使用，不回退到版本字段，避免重新暴露被数据权限隐藏的字段元数据；
 * - 未返回字段元数据时，才从 fieldIds/版本字段补齐用于展示；
 * - 版本历史/待审核版本/已发布版本兼容版本数组与内嵌对象。
 */
export function normalizeMarketProduct(raw: unknown): MarketProduct {
  const record = asRecord(raw) ?? {}
  const versions = normalizeVersionList(record.versions)
  const pendingVersion =
    normalizeMarketVersion(record.pendingVersion ?? record.pending_version) ??
    versions.find((version) => version.status === 'PENDING_REVIEW') ??
    null
  const publishedVersion =
    normalizeMarketVersion(record.publishedVersion ?? record.published_version) ??
    versions.find((version) => version.status === 'PUBLISHED') ??
    null
  const latestVersion =
    normalizeMarketVersion(record.currentVersion ?? record.latestVersion ?? record.versionInfo) ??
    versions[0] ??
    null

  const topFieldsRaw = record.allowedFields ?? record.fields ?? record.allowed_fields
  const topFieldsProvided = Array.isArray(topFieldsRaw)
  const topFields = normalizeMarketFields(topFieldsRaw)
  const versionFields = mergeFields(
    publishedVersion?.fields ?? [],
    latestVersion?.fields ?? [],
    pendingVersion?.fields ?? [],
    ...versions.map((version) => version.fields),
  )
  const allowedFields = topFieldsProvided ? topFields : versionFields
  const allowedFieldsProvided = topFieldsProvided || versionFields.length > 0

  const topFieldIds = normalizeFieldIds(
    record.fieldIds ?? record.allowedFieldIds ?? record.field_ids,
  )
  const versionFieldIds =
    publishedVersion?.fieldIds.length
      ? publishedVersion.fieldIds
      : latestVersion?.fieldIds.length
        ? latestVersion.fieldIds
        : pendingVersion?.fieldIds ?? []
  const fieldIds = topFieldIds.length > 0 ? topFieldIds : versionFieldIds
  if (!topFieldsProvided && allowedFields.length === 0 && fieldIds.length > 0) {
    // 后端未返回字段元数据时，用字段 ID 合成占位项，保证交付页仍可选择允许字段。
    for (const fieldId of fieldIds) {
      allowedFields.push({
        fieldId,
        name: fieldId,
        dataType: null,
        sourceColumnName: null,
        description: null,
        masked: false,
        maskType: null,
      })
    }
  }

  // 目录接口新增的 EXPORT 字段视图：仅当后端显式返回数组时视为已提供（空数组也算已过滤），
  // 缺失时由调用方回退 allowedFields 并提示，避免把 QUERY 视图误当成 EXPORT 视图。
  const exportFieldsRaw = record.exportAllowedFields ?? record.export_allowed_fields
  const exportFieldsProvided = Array.isArray(exportFieldsRaw)
  const exportAllowedFields = normalizeMarketFields(exportFieldsRaw)

  const versionNo = firstNumber(
    record.versionNo,
    record.version_no,
    record.latestVersionNo,
    record.latest_version_no,
    record.currentVersionNo,
    latestVersion?.versionNo,
    record.version,
  )
  const reviewComment = firstString(
    record.reviewComment,
    record.review_comment,
    record.latestReviewComment,
    latestVersion?.reviewComment,
    pendingVersion?.reviewComment,
    publishedVersion?.reviewComment,
  )
  const latestVersionNo =
    firstNumber(
      record.latestVersionNo,
      record.latest_version_no,
      record.versionNo,
      record.version_no,
    ) ??
    latestVersion?.versionNo ??
    null
  const publishedVersionNo =
    firstNumber(record.publishedVersionNo, record.published_version_no) ??
    publishedVersion?.versionNo ??
    null

  return {
    id: firstString(record.id) ?? '',
    code: firstString(record.code) ?? '',
    name: firstString(record.name) ?? firstString(record.code) ?? '',
    description: cleanString(record.description),
    category: firstString(record.category),
    tags: normalizeTags(record.tags),
    datasetId: firstString(record.datasetId, record.dataset_id) ?? '',
    datasetCode: firstString(record.datasetCode, record.dataset_code),
    datasetName: firstString(record.datasetName, record.dataset_name),
    fieldIds,
    fieldCount: firstNumber(record.fieldCount, record.field_count),
    deliveryMode: cleanString(record.deliveryMode ?? record.delivery_mode)?.toUpperCase() ?? '',
    status: cleanString(record.status)?.toUpperCase() ?? '',
    pendingVersionId: firstString(
      record.pendingVersionId,
      record.pending_version_id,
      pendingVersion?.id,
    ),
    publishedVersionId: firstString(
      record.publishedVersionId,
      record.published_version_id,
      publishedVersion?.id,
    ),
    createdBy: firstString(record.createdBy, record.created_by),
    updatedBy: firstString(record.updatedBy, record.updated_by),
    createdAt: firstString(record.createdAt, record.created_at),
    updatedAt: firstString(record.updatedAt, record.updated_at),
    versionNo,
    latestVersionNo,
    latestVersionStatus:
      firstString(record.latestVersionStatus, record.latest_version_status)?.toUpperCase() ??
      latestVersion?.status ??
      null,
    publishedVersionNo,
    pendingVersion,
    publishedVersion,
    versions,
    allowedFields,
    allowedFieldsProvided,
    exportAllowedFields,
    exportAllowedFieldsProvided: exportFieldsProvided,
    reviewComment,
  }
}

/**
 * FILE 导出使用的字段视图：优先 exportAllowedFields（EXPORT 数据权限），
 * 后端尚未返回时回退 allowedFields（QUERY 视图）；调用方需通过 exportFieldsFallback 提示回退。
 */
export function productExportFields(product: MarketProduct): MarketField[] {
  return product.exportAllowedFieldsProvided ? product.exportAllowedFields : product.allowedFields
}

/** 后端是否未返回 exportAllowedFields（此时 FILE 导出字段回退到 QUERY allowedFields）。 */
export function exportFieldsFallback(product: MarketProduct): boolean {
  return !product.exportAllowedFieldsProvided
}

export interface MarketFieldViewDiff {
  differs: boolean
  /** 仅在 QUERY 视图中可见的字段。 */
  onlyQuery: MarketField[]
  /** 仅在 EXPORT 视图中可见的字段。 */
  onlyExport: MarketField[]
  /** 同一字段在 QUERY 与 EXPORT 视图中的 MASK 标记不同。 */
  maskDiff: boolean
}

/**
 * 对比 QUERY 允许字段与 EXPORT 导出字段视图（按 fieldId 与 MASK 标记）。
 * 两列表都已由后端按当前用户对应数据权限过滤，前端仅做展示差异，不改变权限语义。
 */
export function compareQueryExportFields(product: MarketProduct): MarketFieldViewDiff {
  const queryFields = product.allowedFields
  const exportFields = productExportFields(product)
  const queryMap = new Map(queryFields.map((field) => [field.fieldId, field]))
  const exportMap = new Map(exportFields.map((field) => [field.fieldId, field]))
  const onlyQuery = queryFields.filter((field) => !exportMap.has(field.fieldId))
  const onlyExport = exportFields.filter((field) => !queryMap.has(field.fieldId))
  let maskDiff = false
  for (const [fieldId, queryField] of queryMap) {
    const exportField = exportMap.get(fieldId)
    if (!exportField) {
      continue
    }
    if (
      queryField.masked !== exportField.masked ||
      (queryField.maskType ?? '') !== (exportField.maskType ?? '')
    ) {
      maskDiff = true
    }
  }
  return {
    differs: onlyQuery.length > 0 || onlyExport.length > 0 || maskDiff,
    onlyQuery,
    onlyExport,
    maskDiff,
  }
}

/** 字段名列表（仅用于已对当前用户可见的字段差异提示）；过长时截断。 */
export function marketFieldNameList(fields: MarketField[], max = 6): string {
  const names = fields.map((field) => field.name)
  if (names.length === 0) {
    return '无'
  }
  if (names.length <= max) {
    return names.join('、')
  }
  return `${names.slice(0, max).join('、')} 等 ${names.length} 个`
}

/** 产品当前定义字段数（管理列表展示）。 */
export function productFieldCount(product: MarketProduct): number {
  if (product.fieldIds.length > 0) {
    return product.fieldIds.length
  }
  if (product.allowedFields.length > 0) {
    return product.allowedFields.length
  }
  return product.fieldCount ?? 0
}

/** 产品列表展示的版本号：优先当前/最新版本号，其次待审核/已发布版本号。 */
export function productVersionNumber(product: MarketProduct): number | null {
  return (
    product.versionNo ??
    product.pendingVersion?.versionNo ??
    product.publishedVersion?.versionNo ??
    product.versions[0]?.versionNo ??
    null
  )
}

/** 版本列表（版本数组缺失时用内嵌的已发布/待审核版本兜底）。 */
export function productVersionList(product: MarketProduct): MarketVersion[] {
  if (product.versions.length > 0) {
    return product.versions
  }
  const fallback: MarketVersion[] = []
  if (product.publishedVersion) {
    fallback.push(product.publishedVersion)
  }
  if (
    product.pendingVersion &&
    product.pendingVersion.id &&
    product.pendingVersion.id !== product.publishedVersion?.id
  ) {
    fallback.push(product.pendingVersion)
  }
  return fallback
}

/** 版本简短展示：v3 · 已发布；无版本号时回退短 ID。 */
export function marketVersionLabel(version: MarketVersion | null): string {
  if (!version) {
    return '—'
  }
  const no =
    version.versionNo !== null
      ? `v${version.versionNo}`
      : version.id
        ? `${version.id.slice(0, 8)}…`
        : '未知版本'
  const status = version.status ? versionStatusLabel(version.status) : ''
  return status ? `${no} · ${status}` : no
}

/* ---------------- 分类选项 ---------------- */

/** 合并已观察到的分类（后端未提供分类列表接口，仅从已加载产品中累计）。 */
export function mergeCategoryOptions(
  current: string[],
  items: Array<{ category?: string | null }>,
): string[] {
  const seen = new Set(current)
  const result = [...current]
  for (const item of items) {
    const category = item.category?.trim()
    if (category && !seen.has(category)) {
      seen.add(category)
      result.push(category)
    }
  }
  return result.sort((a, b) => a.localeCompare(b, 'zh-CN'))
}

/* ---------------- 时间辅助 ---------------- */

/** Date → ISO-8601 UTC 字符串；空值/非法值返回 undefined。 */
export function toIsoDateTime(value: Date | null | undefined): string | undefined {
  if (!(value instanceof Date) || Number.isNaN(value.getTime())) {
    return undefined
  }
  return value.toISOString()
}

/** 校验可选到期时间必须晚于当前时间；为空通过。返回错误文案或 null。 */
export function validateFutureDateTime(value: Date | null | undefined, label: string): string | null {
  if (value === null || value === undefined) {
    return null
  }
  if (!(value instanceof Date) || Number.isNaN(value.getTime())) {
    return `${label}格式不正确`
  }
  if (value.getTime() <= Date.now()) {
    return `${label}必须晚于当前时间`
  }
  return null
}

/* ---------------- 状态枚举判断 ---------------- */

export function isProductStatus(value: string): value is ProductStatus {
  return ['DRAFT', 'PENDING_REVIEW', 'PUBLISHED', 'OFFLINE'].includes(value)
}

export function isApplicationStatus(value: string): value is ApplicationStatus {
  return ['PENDING', 'APPROVED', 'REJECTED', 'CANCELLED'].includes(value)
}

export function isGrantStatus(value: string): value is GrantStatus {
  return ['ACTIVE', 'REVOKED', 'EXPIRED'].includes(value)
}

export function isApiDeliveryMode(mode: string | null | undefined): boolean {
  return (mode ?? '').toUpperCase() === 'API'
}

export function isFileDeliveryMode(mode: string | null | undefined): boolean {
  return (mode ?? '').toUpperCase() === 'FILE'
}

export type { ProductDeliveryMode }
