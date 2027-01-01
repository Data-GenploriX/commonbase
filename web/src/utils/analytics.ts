/**
 * Phase 6 探索分析页面共用的展示映射、查询方案归一化与图表选项构造。
 * 只做纯前端展示/清洗/类型转换，不伪造后端数据；SQL 始终由后端生成。
 */

import type { EChartsOption } from 'echarts'

import type {
  AnalyticsFilter,
  AnalyticsSort,
  ChartType,
  CubeAggregation,
  DatasetFieldView,
  FilterOperator,
  FilterScalar,
  FilterValue,
  QueryColumnMeta,
  QueryDefinition,
  QueryResultView,
  SortDirection,
} from '@/types/analytics'

export interface OptionItem<T extends string = string> {
  value: T
  label: string
}

export type TagType = 'success' | 'info' | 'warning' | 'danger' | 'primary'

/* ---------------- 通用 ---------------- */

export function shortId(value: string | null | undefined, length = 8): string {
  if (!value) {
    return '—'
  }
  const text = String(value)
  return text.length > length ? `${text.slice(0, length)}…` : text
}

export function isUuid(value: unknown): value is string {
  return (
    typeof value === 'string' &&
    /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(value.trim())
  )
}

/** 字段别名/维度指标名的 UTF-8 字节上限（与后端校验一致）。 */
export const ALIAS_MAX_BYTES = 63

/** 计算字符串的 UTF-8 字节数：中文通常 3 字节，不能按字符数判断。 */
export function utf8ByteLength(value: string): number {
  if (!value) {
    return 0
  }
  if (typeof TextEncoder !== 'undefined') {
    return new TextEncoder().encode(value).length
  }
  let bytes = 0
  for (const char of value) {
    const code = char.codePointAt(0) ?? 0
    if (code <= 0x7f) {
      bytes += 1
    } else if (code <= 0x7ff) {
      bytes += 2
    } else if (code <= 0xffff) {
      bytes += 3
    } else {
      bytes += 4
    }
  }
  return bytes
}

/** 校验字段别名/维度指标名 UTF-8 字节上限；通过返回 null，否则返回错误文案。 */
export function aliasByteLimitError(value: string, label: string): string | null {
  const bytes = utf8ByteLength(value)
  if (bytes <= ALIAS_MAX_BYTES) {
    return null
  }
  return `${label}最多 ${ALIAS_MAX_BYTES} 个 UTF-8 字节（中文约 21 字），当前 ${bytes} 字节`
}

/* ---------------- 筛选/排序 ---------------- */

export const FILTER_OPERATOR_OPTIONS: OptionItem<FilterOperator>[] = [
  { value: 'EQ', label: '等于（EQ）' },
  { value: 'NE', label: '不等于（NE）' },
  { value: 'GT', label: '大于（GT）' },
  { value: 'GTE', label: '大于等于（GTE）' },
  { value: 'LT', label: '小于（LT）' },
  { value: 'LTE', label: '小于等于（LTE）' },
  { value: 'LIKE', label: '模糊匹配（LIKE）' },
  { value: 'IN', label: '包含于（IN）' },
  { value: 'IS_NULL', label: '为空（IS_NULL）' },
  { value: 'IS_NOT_NULL', label: '非空（IS_NOT_NULL）' },
]

const OPERATOR_VALUES = new Set<string>(FILTER_OPERATOR_OPTIONS.map((item) => item.value))

export function filterOperatorLabel(operator: string | null | undefined): string {
  if (!operator) {
    return '—'
  }
  return FILTER_OPERATOR_OPTIONS.find((item) => item.value === operator)?.label ?? operator
}

/** 操作符是否需要筛选值；IS_NULL / IS_NOT_NULL 不需要。 */
export function filterOperatorNeedsValue(operator: FilterOperator): boolean {
  return operator !== 'IS_NULL' && operator !== 'IS_NOT_NULL'
}

export function filterOperatorUsesList(operator: FilterOperator): boolean {
  return operator === 'IN'
}

/** 拆分 IN 的输入：支持英文逗号、中文逗号与换行。 */
export function parseInValue(text: string): string[] {
  return text
    .split(/[,，\n]/)
    .map((item) => item.trim())
    .filter((item) => item.length > 0)
}

/**
 * 后端 FilterValueCoercer 会按治理列类型精确解析数值：
 * 整型走 BigInteger/Long，decimal/numeric/浮点走 BigDecimal。前端原样传递字符串即可无损，
 * 绝不能用 Number() 转换 bigint/decimal（超过 2^53 会静默丢精度）。
 */
const EXACT_NUMERIC_TYPE_PATTERN =
  /^(tinyint|smallint|mediumint|int|integer|bigint|int2|int4|int8|serial|bigserial|smallserial|year|numeric|decimal|dec|real|double|float|float4|float8|money)(\b|\s|\(|$)/i
/** 仅作为未知方言数值类型（如 number）的启发式判断。 */
const NUMERIC_TYPE_PATTERN =
  /^(tinyint|smallint|mediumint|int|integer|bigint|int2|int4|int8|serial|bigserial|smallserial|year|numeric|decimal|dec|real|double|float|float4|float8|money|number)(\b|\s|\(|$)/i
const BOOLEAN_TYPE_PATTERN = /^(bool|boolean)/i

function isTextLikeType(dataType?: string | null): boolean {
  const type = (dataType ?? '').trim()
  if (!type) {
    return true
  }
  return !NUMERIC_TYPE_PATTERN.test(type) && !BOOLEAN_TYPE_PATTERN.test(type)
}

/**
 * 按字段 dataType 做无损的筛选值准备：
 * - 数值类型：只去除首尾空白并保留字符串，由后端按 bigint/decimal 精确转换（前端不做 Number()）；
 *   `number` 等后端不识别的方言类型仅转换安全整数，超出安全范围仍保留字符串；
 * - 布尔类型：仅 true/false 转 boolean，其余原样交由后端校验；
 * - 文本与未知类型：原样返回，不 trim 用户有意输入的首尾空格（如 LIKE '  a  '）。
 */
function prepareScalarValue(raw: string, dataType?: string | null): FilterScalar {
  const type = (dataType ?? '').trim()
  if (type && EXACT_NUMERIC_TYPE_PATTERN.test(type)) {
    return raw.trim()
  }
  if (type && NUMERIC_TYPE_PATTERN.test(type)) {
    const trimmed = raw.trim()
    // 后端不识别该数值类型名：仅对安全整数保留旧的 number 语义，其余保持字符串避免精度丢失。
    if (/^[+-]?\d+$/.test(trimmed) && Number.isSafeInteger(Number(trimmed))) {
      return Number(trimmed)
    }
    return trimmed
  }
  if (type && BOOLEAN_TYPE_PATTERN.test(type)) {
    const lowered = raw.trim().toLowerCase()
    if (lowered === 'true' || lowered === 'false') {
      return lowered === 'true'
    }
    return raw
  }
  return raw
}

/** 校验筛选行：空行（未选字段）忽略；已选字段但缺少值/IN 列表时返回错误文案。 */
export function validateFilterRows(filters: AnalyticsFilter[]): string | null {
  for (let index = 0; index < filters.length; index += 1) {
    const filter = filters[index]
    if (!filter || !filter.fieldId) {
      continue
    }
    if (!filterOperatorNeedsValue(filter.operator)) {
      continue
    }
    if (filter.operator === 'IN') {
      const list = Array.isArray(filter.value)
        ? filter.value
        : typeof filter.value === 'string'
          ? parseInValue(filter.value)
          : []
      if (list.length === 0) {
        return `第 ${index + 1} 个筛选（IN）至少需要一个值，多个值用逗号分隔`
      }
      continue
    }
    const raw = Array.isArray(filter.value) ? filter.value[0] : filter.value
    if (raw === null || raw === undefined || String(raw).trim() === '') {
      return `第 ${index + 1} 个筛选缺少值`
    }
  }
  return null
}

/**
 * 把编辑态的筛选（值多为字符串/字符串数组）转换为 API 请求体：
 * 忽略未选字段的空行；IN 转为数组；按字段 dataType 做类型转换；预编译值由后端绑定。
 */
export function buildApiFilters(
  filters: AnalyticsFilter[],
  fields: Array<{ id: string; dataType?: string | null }>,
): AnalyticsFilter[] {
  const typeByField = new Map(fields.map((field) => [field.id, field.dataType ?? null]))
  const result: AnalyticsFilter[] = []
  for (const filter of filters) {
    if (!filter || !filter.fieldId || !OPERATOR_VALUES.has(filter.operator)) {
      continue
    }
    const base: AnalyticsFilter = { fieldId: filter.fieldId, operator: filter.operator }
    if (!filterOperatorNeedsValue(filter.operator)) {
      result.push(base)
      continue
    }
    const dataType = typeByField.get(filter.fieldId) ?? null
    if (filter.operator === 'IN') {
      // 数组值来自已保存模板/筛选编辑器：文本值保留原样（不 trim）；逗号分隔文本由 parseInValue 负责分隔与去空白。
      const rawItems = Array.isArray(filter.value)
        ? filter.value.map((item) => String(item))
        : typeof filter.value === 'string'
          ? parseInValue(filter.value)
          : []
      const textLike = isTextLikeType(dataType)
      const items = rawItems
        .filter((item) => item.trim().length > 0)
        .map((item) => (textLike ? item : item.trim()))
      if (items.length === 0) {
        continue
      }
      base.value = items.map((item) => prepareScalarValue(item, dataType))
    } else {
      const raw = Array.isArray(filter.value) ? filter.value[0] : filter.value
      if (raw === null || raw === undefined || String(raw).trim() === '') {
        continue
      }
      base.value = prepareScalarValue(String(raw), dataType)
    }
    result.push(base)
  }
  return result
}

export const SORT_DIRECTION_OPTIONS: OptionItem<SortDirection>[] = [
  { value: 'ASC', label: '升序（ASC）' },
  { value: 'DESC', label: '降序（DESC）' },
]

export function sortDirectionLabel(direction: string | null | undefined): string {
  return direction === 'DESC' ? '降序' : '升序'
}

/* ---------------- 查询方案/结果归一化 ---------------- */

function normalizeFilterValue(raw: unknown, operator: FilterOperator): FilterValue | undefined {
  if (!filterOperatorNeedsValue(operator)) {
    return undefined
  }
  if (Array.isArray(raw)) {
    const list = raw
      .filter(
        (item): item is string | number | boolean =>
          typeof item === 'string' || typeof item === 'number' || typeof item === 'boolean',
      )
      .map((item) => String(item))
    return list
  }
  if (typeof raw === 'string' || typeof raw === 'number' || typeof raw === 'boolean') {
    return String(raw)
  }
  return operator === 'IN' ? [] : ''
}

function normalizeFilter(raw: unknown): AnalyticsFilter | null {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) {
    return null
  }
  const record = raw as Record<string, unknown>
  const fieldId = typeof record.fieldId === 'string' ? record.fieldId : ''
  const operator = typeof record.operator === 'string' ? record.operator : ''
  if (!fieldId || !OPERATOR_VALUES.has(operator)) {
    return null
  }
  const typedOperator = operator as FilterOperator
  const value = normalizeFilterValue(record.value, typedOperator)
  return value === undefined
    ? { fieldId, operator: typedOperator }
    : { fieldId, operator: typedOperator, value }
}

function normalizeSort(raw: unknown): AnalyticsSort | null {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) {
    return null
  }
  const record = raw as Record<string, unknown>
  const fieldId = typeof record.fieldId === 'string' ? record.fieldId : ''
  if (!fieldId) {
    return null
  }
  const direction: SortDirection =
    typeof record.direction === 'string' && record.direction.toUpperCase() === 'DESC'
      ? 'DESC'
      : 'ASC'
  return { fieldId, direction }
}

/**
 * 归一化查询模板 definition：兼容后端返回对象或 JSON 字符串；
 * 缺失字段补空数组；筛选/排序校验字段与白名单操作符；字符串去重保持顺序。
 */
export function normalizeQueryDefinition(raw: unknown): QueryDefinition {
  let record: Record<string, unknown> | null = null
  if (typeof raw === 'string' && raw.trim()) {
    try {
      const parsed: unknown = JSON.parse(raw)
      if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
        record = parsed as Record<string, unknown>
      }
    } catch {
      record = null
    }
  } else if (raw && typeof raw === 'object' && !Array.isArray(raw)) {
    record = raw as Record<string, unknown>
  }

  const fieldIds: string[] = []
  const seenFields = new Set<string>()
  if (Array.isArray(record?.fields)) {
    for (const item of record.fields) {
      if (typeof item === 'string' && item && !seenFields.has(item)) {
        seenFields.add(item)
        fieldIds.push(item)
      }
    }
  }

  const filters: AnalyticsFilter[] = []
  if (Array.isArray(record?.filters)) {
    for (const item of record.filters) {
      const normalized = normalizeFilter(item)
      if (normalized) {
        filters.push(normalized)
      }
    }
  }

  const sort: AnalyticsSort[] = []
  if (Array.isArray(record?.sort)) {
    for (const item of record.sort) {
      const normalized = normalizeSort(item)
      if (normalized) {
        sort.push(normalized)
      }
    }
  }
  return { fields: fieldIds, filters, sort }
}

/** 提交模板前清洗方案：去掉空筛选/排序行与重复字段。 */
export function cleanQueryDefinition(definition: QueryDefinition): QueryDefinition {
  const normalized = normalizeQueryDefinition(definition)
  return normalized
}

/** 查询方案规范化后的比较键：忽略值类型差异（数字/字符串）与空筛选/排序行。 */
export function queryDefinitionKey(raw: unknown): string {
  return JSON.stringify(normalizeQueryDefinition(raw))
}

/** 判断两个查询方案在规范化后是否一致（用于模板更新时避免覆盖存储定义）。 */
export function isSameQueryDefinition(left: unknown, right: unknown): boolean {
  return queryDefinitionKey(left) === queryDefinitionKey(right)
}

/** 模板方案摘要：字段数 / 筛选数 / 排序数。 */
export function queryDefinitionSummary(raw: unknown): string {
  const definition = normalizeQueryDefinition(raw)
  return `字段 ${definition.fields.length} · 筛选 ${definition.filters.length} · 排序 ${definition.sort.length}`
}

/** 归一化查询结果，缺失字段安全降级，避免渲染时抛错。 */
export function normalizeQueryResult(raw: QueryResultView | null | undefined): QueryResultView {
  const columns: QueryColumnMeta[] = Array.isArray(raw?.columns)
    ? raw.columns
        .filter((column): column is QueryColumnMeta => !!column && typeof column.name === 'string')
        .map((column) => ({
          name: column.name,
          typeName: column.typeName ?? null,
          jdbcType: column.jdbcType ?? null,
          masked: column.masked === true,
        }))
    : []
  const rows: unknown[][] = Array.isArray(raw?.rows)
    ? raw.rows.map((row) => (Array.isArray(row) ? row : [row]))
    : []
  return {
    columns,
    rows,
    page: typeof raw?.page === 'number' && raw.page > 0 ? raw.page : 1,
    size: typeof raw?.size === 'number' && raw.size > 0 ? raw.size : rows.length,
    truncated: raw?.truncated === true,
  }
}

/** 结果单元格展示：null 显示 —，对象转 JSON 文本，其余转字符串。 */
export function formatCellValue(value: unknown): string {
  if (value === null || value === undefined) {
    return '—'
  }
  if (typeof value === 'object') {
    try {
      return JSON.stringify(value)
    } catch {
      return String(value)
    }
  }
  return String(value)
}

/** 查询结果表格行对象：列名可能重复，统一用 c0/c1 作为字段键。 */
export function buildTableRows(rows: unknown[][]): Array<Record<string, unknown>> {
  return rows.map((row) => {
    const record: Record<string, unknown> = {}
    row.forEach((value, index) => {
      record[`c${index}`] = value ?? null
    })
    return record
  })
}

/* ---------------- 字段/脱敏 ---------------- */

/** 字段选择器展示名：字段名（来源列名）。 */
export function fieldOptionLabel(field: {
  name: string
  sourceColumnName?: string | null
  masked?: boolean
}): string {
  const source = field.sourceColumnName ? `（${field.sourceColumnName}）` : ''
  const masked = field.masked ? ' · 已脱敏' : ''
  return `${field.name}${source}${masked}`
}

export function maskTypeLabel(maskType: string | null | undefined): string {
  if (maskType === 'NULL') {
    return '置空（NULL）'
  }
  if (maskType === 'PARTIAL') {
    return '部分脱敏（PARTIAL）'
  }
  return maskType || '—'
}

/** 数据权限隐藏字段提示：fieldCount 为全部字段数，fields.length 为当前可见字段数。 */
export function hasHiddenFields(dataset: { fieldCount?: number; fields?: unknown[] }): boolean {
  return (
    typeof dataset.fieldCount === 'number' &&
    Array.isArray(dataset.fields) &&
    dataset.fieldCount > dataset.fields.length
  )
}

/** 按字段名过滤：用于筛选/排序字段下拉的搜索。 */
export function fieldSelectLabel(field: DatasetFieldView): string {
  return fieldOptionLabel(field)
}

/* ---------------- Cube ---------------- */

export const CUBE_AGGREGATION_OPTIONS: OptionItem<CubeAggregation>[] = [
  { value: 'SUM', label: '求和（SUM）' },
  { value: 'COUNT', label: '计数（COUNT）' },
  { value: 'AVG', label: '平均值（AVG）' },
  { value: 'MIN', label: '最小值（MIN）' },
  { value: 'MAX', label: '最大值（MAX）' },
]

export function aggregationLabel(aggregation: string | null | undefined): string {
  if (!aggregation) {
    return '—'
  }
  return CUBE_AGGREGATION_OPTIONS.find((item) => item.value === aggregation)?.label ?? aggregation
}

/* ---------------- 仪表盘/图表 ---------------- */

export const CHART_TYPE_OPTIONS: OptionItem<ChartType>[] = [
  { value: 'TABLE', label: '表格（TABLE）' },
  { value: 'LINE', label: '折线图（LINE）' },
  { value: 'BAR', label: '柱状图（BAR）' },
]

export function chartTypeLabel(chartType: string | null | undefined): string {
  if (!chartType) {
    return '—'
  }
  return CHART_TYPE_OPTIONS.find((item) => item.value === chartType)?.label ?? chartType
}

export function chartTypeTag(chartType: string | null | undefined): TagType {
  if (chartType === 'LINE') {
    return 'success'
  }
  if (chartType === 'BAR') {
    return 'warning'
  }
  return 'info'
}

export interface ResolvedChartColumns {
  dimensionNames: string[]
  measureNames: string[]
}

/**
 * 解析图表的维度/指标列名：优先按 Cube 维度/指标 ID → 名称映射并与结果列交集；
 * 缺少 Cube 元数据时按结果列顺序降级（前 N 列为维度，其余为指标）。
 */
export function resolveChartColumns(params: {
  requestedDimensionIds: string[]
  requestedMeasureIds: string[]
  dimensionNameById: Map<string, string> | null
  measureNameById: Map<string, string> | null
  columns: QueryColumnMeta[]
}): ResolvedChartColumns {
  const columnNames = params.columns.map((column) => column.name)
  const columnSet = new Set(columnNames)
  const { requestedDimensionIds, requestedMeasureIds, dimensionNameById, measureNameById } = params

  if (dimensionNameById && measureNameById) {
    const dimensionNames = requestedDimensionIds
      .map((id) => dimensionNameById.get(id))
      .filter((name): name is string => !!name && columnSet.has(name))
    const measureNames = requestedMeasureIds
      .map((id) => measureNameById.get(id))
      .filter((name): name is string => !!name && columnSet.has(name))
    if (dimensionNames.length > 0 || measureNames.length > 0) {
      return { dimensionNames, measureNames }
    }
  }

  const dimensionCount = Math.min(requestedDimensionIds.length, columnNames.length)
  const dimensionNames = columnNames.slice(0, dimensionCount)
  const measureNames =
    requestedMeasureIds.length > 0 ? columnNames.slice(dimensionCount) : []
  return { dimensionNames, measureNames }
}

function toChartNumber(value: unknown): number | null {
  if (value === null || value === undefined || value === '') {
    return null
  }
  if (typeof value === 'number') {
    return Number.isFinite(value) ? value : null
  }
  if (typeof value === 'string') {
    const parsed = Number(value)
    return Number.isFinite(parsed) ? parsed : null
  }
  return null
}

/**
 * 构造 LINE/BAR 的 ECharts 选项：维度列拼接为类目轴，指标列为系列。
 * 指标列不存在或结果为空时返回 null，由页面展示空状态。
 */
export function buildCategoryChartOption(params: {
  chartType: 'LINE' | 'BAR'
  columns: QueryColumnMeta[]
  rows: unknown[][]
  dimensionNames: string[]
  measureNames: string[]
}): EChartsOption | null {
  const columnNames = params.columns.map((column) => column.name)
  const indexByName = new Map<string, number>()
  columnNames.forEach((name, index) => {
    if (!indexByName.has(name)) {
      indexByName.set(name, index)
    }
  })

  const dimensionColumns = params.dimensionNames
    .map((name) => ({ name, index: indexByName.get(name) }))
    .filter((item): item is { name: string; index: number } => item.index !== undefined)
  const measureColumns = params.measureNames
    .map((name) => ({ name, index: indexByName.get(name) }))
    .filter((item): item is { name: string; index: number } => item.index !== undefined)

  if (measureColumns.length === 0) {
    return null
  }

  const categories = params.rows.map((row, rowIndex) => {
    if (dimensionColumns.length === 0) {
      return String(rowIndex + 1)
    }
    return dimensionColumns
      .map((column) => formatCellValue(row[column.index]))
      .join(' / ')
  })

  const series = measureColumns.map((column) => ({
    name: column.name,
    type: params.chartType === 'LINE' ? ('line' as const) : ('bar' as const),
    smooth: params.chartType === 'LINE',
    emphasis: { focus: 'series' as const },
    data: params.rows.map((row) => toChartNumber(row[column.index])),
  }))

  const option: EChartsOption = {
    tooltip: { trigger: 'axis' },
    legend: { show: true, type: 'scroll', top: 0 },
    grid: { left: 12, right: 16, top: 36, bottom: 8, containLabel: true },
    xAxis: {
      type: 'category',
      data: categories,
      axisLabel: { interval: 'auto', hideOverlap: true },
    },
    yAxis: { type: 'value' },
    series,
  }
  return option
}

/** 仪表盘组件在 12 列网格中的位置与宽高（安全钳制，避免越界）。 */
export interface WidgetLayout {
  x: number
  y: number
  width: number
  height: number
}

function clampInt(
  value: number | null | undefined,
  min: number,
  max: number,
  fallback: number,
): number {
  if (typeof value !== 'number' || !Number.isFinite(value)) {
    return fallback
  }
  const rounded = Math.trunc(value)
  return Math.min(max, Math.max(min, rounded))
}

export function clampWidgetLayout(widget: {
  positionX?: number | null
  positionY?: number | null
  width?: number | null
  height?: number | null
}): WidgetLayout {
  const x = clampInt(widget.positionX, 0, 11, 0)
  const width = clampInt(widget.width, 1, 12 - x, Math.min(6, 12 - x))
  const y = clampInt(widget.positionY, 0, 9999, 0)
  const height = clampInt(widget.height, 1, 24, 4)
  return { x, y, width, height }
}
