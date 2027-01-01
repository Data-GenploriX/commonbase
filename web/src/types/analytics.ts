/**
 * Phase 6 探索分析 API 契约类型，字段以 docs/architecture/phase-6.md 与 6A/6B 后端实现口径为准。
 * 基础路径 /api/v1/analytics；分页 {items,total,page,size}；错误体 {error,message}。
 */

/* ---------------- 通用查询 ---------------- */

export type FilterOperator =
  | 'EQ'
  | 'NE'
  | 'GT'
  | 'GTE'
  | 'LT'
  | 'LTE'
  | 'LIKE'
  | 'IN'
  | 'IS_NULL'
  | 'IS_NOT_NULL'

export type SortDirection = 'ASC' | 'DESC'

export type FilterScalar = string | number | boolean
export type FilterValue = FilterScalar | null | FilterScalar[]

/** 数据集与 Cube 查询共用筛选条件。 */
export interface AnalyticsFilter {
  fieldId: string
  operator: FilterOperator
  value?: FilterValue
}

/** 排序条件：direction 仅 ASC / DESC。 */
export interface AnalyticsSort {
  fieldId: string
  direction: SortDirection
}

/** 筛选字段下拉选项（含 dataType 供值类型转换）。 */
export interface FilterFieldOption {
  value: string
  label: string
  dataType?: string | null
}

/** 查询模板保存的方案：fields 为数据集字段 ID 列表。 */
export interface QueryDefinition {
  fields: string[]
  filters: AnalyticsFilter[]
  sort: AnalyticsSort[]
}

/** 查询结果列：masked 来自引擎，表示当前用户对 MASK 字段的脱敏标记。 */
export interface QueryColumnMeta {
  name: string
  typeName?: string | null
  jdbcType?: number | null
  masked?: boolean
}

/** POST /datasets/{id}/query 与 POST /cubes/{id}/query 响应。 */
export interface QueryResultView {
  columns: QueryColumnMeta[]
  rows: unknown[][]
  page: number
  size: number
  truncated: boolean
}

/* ---------------- 数据集 ---------------- */

/** DatasetFieldView：字段 ID 稳定，映射治理列；masked/maskType 按当前用户数据权限标记。 */
export interface DatasetFieldView {
  id: string
  name: string
  description: string | null
  dataType: string | null
  sourceColumnId: string
  sourceColumnName: string | null
  sourceColumnPhysicalName: string | null
  ordinalPosition: number
  masked: boolean
  maskType: string | null
  createdAt: string | null
  updatedAt: string | null
}

/** DatasetView：数据集列表项。 */
export interface DatasetView {
  id: string
  code: string
  name: string
  description: string | null
  assetId: string
  assetCode: string | null
  assetName: string | null
  assetType: string | null
  sourceId: number | null
  sourceName: string | null
  enabled: boolean
  fieldCount: number
  createdAt: string | null
  updatedAt: string | null
}

/** DatasetDetailView = DatasetView + fields（已按当前用户数据权限过滤）。 */
export interface DatasetDetailView extends DatasetView {
  fields: DatasetFieldView[]
}

/** 新增/更新数据集时的字段输入；带 id 表示保留/更新已有字段。 */
export interface DatasetFieldInput {
  id?: string
  name: string
  description?: string
  dataType?: string
  sourceColumnId: string
}

/**
 * POST /datasets 请求体。Phase 7 起 assetId 可为：
 * 启用的 PHYSICAL_TABLE / PHYSICAL_VIEW、已绑定执行数据源且提供 definition_sql 的
 * LOGICAL_MODEL、已完成物化（materializedAssetId 存在）的 WIDE_TABLE；最终以后端校验为准。
 */
export interface DatasetCreatePayload {
  code: string
  name: string
  description?: string
  assetId: string
  enabled?: boolean
  fields: DatasetFieldInput[]
}

/** PUT /datasets/{id} 请求体；code、assetId 不可改；fields 存在时整表同步。 */
export interface DatasetUpdatePayload {
  name?: string
  description?: string
  enabled?: boolean
  fields?: DatasetFieldInput[]
}

/** POST /datasets/{id}/query 请求体。 */
export interface DatasetQueryRequest {
  fields: string[]
  filters?: AnalyticsFilter[]
  sort?: AnalyticsSort[]
  page?: number
  size?: number
}

/** POST /datasets/{id}/export 请求体（无分页）。 */
export interface DatasetExportRequest {
  fields: string[]
  filters?: AnalyticsFilter[]
  sort?: AnalyticsSort[]
}

/* ---------------- 查询模板 ---------------- */

/** QueryTemplateView：definition 为 JSON 对象。 */
export interface QueryTemplateView {
  id: string
  datasetId: string
  datasetName: string | null
  name: string
  description: string | null
  definition: QueryDefinition
  createdBy: string | null
  updatedBy: string | null
  createdAt: string | null
  updatedAt: string | null
}

/** POST /templates 请求体。 */
export interface QueryTemplateCreatePayload {
  datasetId: string
  name: string
  description?: string
  definition: QueryDefinition
}

/** PUT /templates/{id} 请求体。 */
export interface QueryTemplateUpdatePayload {
  name?: string
  description?: string
  definition?: QueryDefinition
}

/* ---------------- Cube ---------------- */

export type CubeAggregation = 'SUM' | 'COUNT' | 'AVG' | 'MIN' | 'MAX'

export interface CubeDimensionView {
  id: string
  name: string
  fieldId: string
  fieldName?: string | null
  description: string | null
  ordinalPosition: number
}

export interface CubeMeasureView {
  id: string
  name: string
  fieldId: string
  fieldName?: string | null
  aggregation: CubeAggregation | string
  description: string | null
  ordinalPosition: number
}

export interface CubeView {
  id: string
  code: string
  name: string
  description: string | null
  datasetId: string
  datasetName: string | null
  enabled: boolean
  dimensionCount: number
  measureCount: number
  createdAt: string | null
  updatedAt: string | null
}

export interface CubeDetailView extends CubeView {
  dimensions: CubeDimensionView[]
  measures: CubeMeasureView[]
}

export interface CubeDimensionInput {
  id?: string
  name: string
  fieldId: string
  description?: string
}

export interface CubeMeasureInput {
  id?: string
  name: string
  fieldId: string
  aggregation: CubeAggregation
  description?: string
}

export interface CubeCreatePayload {
  code: string
  name: string
  description?: string
  datasetId: string
  enabled?: boolean
  dimensions: CubeDimensionInput[]
  measures: CubeMeasureInput[]
}

export interface CubeUpdatePayload {
  name?: string
  description?: string
  enabled?: boolean
  dimensions?: CubeDimensionInput[]
  measures?: CubeMeasureInput[]
}

/** POST /cubes/{id}/query 请求体；filters 字段必须是 Cube 所属数据集的字段。 */
export interface CubeQueryRequest {
  dimensions: string[]
  measures: string[]
  filters?: AnalyticsFilter[]
  page?: number
  size?: number
}

/* ---------------- 仪表盘 ---------------- */

export type ChartType = 'TABLE' | 'LINE' | 'BAR'

export interface DashboardWidgetView {
  id: string
  title: string
  chartType: ChartType | string
  cubeId: string
  cubeName: string | null
  dimensions: string[]
  measures: string[]
  positionX: number
  positionY: number
  width: number
  height: number
}

export interface DashboardView {
  id: string
  code: string
  name: string
  description: string | null
  enabled: boolean
  widgetCount: number
  createdAt: string | null
  updatedAt: string | null
}

export interface DashboardDetailView extends DashboardView {
  widgets: DashboardWidgetView[]
}

export interface DashboardWidgetInput {
  id?: string
  title: string
  chartType: ChartType
  cubeId: string
  dimensions: string[]
  measures: string[]
  positionX?: number
  positionY?: number
  width?: number
  height?: number
}

export interface DashboardCreatePayload {
  code: string
  name: string
  description?: string
  enabled?: boolean
  widgets?: DashboardWidgetInput[]
}

export interface DashboardUpdatePayload {
  name?: string
  description?: string
  enabled?: boolean
  widgets?: DashboardWidgetInput[]
}
