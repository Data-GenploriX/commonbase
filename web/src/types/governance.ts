/**
 * Phase 4 数据治理 API 契约类型，字段以 docs/architecture/phase-4.md 为准。
 * 基础路径 /api/v1/governance；分页 {items,total,page,size}；错误体 {error,message}。
 */

/* ---------------- 4A 数据源 ---------------- */

/** GET /governance/source-types 返回的源类型描述。 */
export interface SourceTypeView {
  sourceType: string
  label: string
  capabilities: string[]
}

/** DataSourceView：接口永不返回密码，只返回 hasPassword。 */
export interface DataSourceView {
  id: number
  code: string
  name: string
  sourceType: string
  jdbcUrl: string
  username: string
  hasPassword: boolean
  description: string | null
  enabled: boolean
  lastSyncAt: string | null
  lastSyncStatus: string | null
  lastSyncMessage: string | null
  createdAt: string | null
  updatedAt: string | null
}

/** POST /governance/data-sources 请求体。 */
export interface DataSourceCreatePayload {
  code: string
  name: string
  sourceType: string
  jdbcUrl: string
  username: string
  password: string
  description?: string
  enabled: boolean
}

/** PUT /governance/data-sources/{id} 请求体；password 省略/空表示不修改。 */
export interface DataSourceUpdatePayload {
  name: string
  jdbcUrl: string
  username: string
  password?: string
  description?: string
  enabled: boolean
}

/** POST /governance/data-sources/{id}/test 响应；失败也返回 200。 */
export interface DataSourceTestResult {
  success: boolean
  message: string | null
  latencyMs: number | null
}

/** MetadataSyncRunView：同步运行记录。 */
export interface MetadataSyncRunView {
  id: number
  sourceId: number
  status: string
  requestedSchemas: string[]
  startedAt: string | null
  finishedAt: string | null
  tableCount: number
  columnCount: number
  errorMessage: string | null
  requestedBy: string | null
}

/* ---------------- 4A 目录/资产 ---------------- */

/** ClassificationView：分类分级目录项。kind 为 CATEGORY 或 LEVEL。 */
export interface ClassificationView {
  id: number
  code: string
  name: string
  kind: string
  rank: number
  description: string | null
  enabled: boolean
  createdAt: string | null
  updatedAt: string | null
}

/** POST/PUT /governance/classifications 请求体。 */
export interface ClassificationSavePayload {
  code: string
  name: string
  kind: string
  rank: number
  description?: string
  enabled: boolean
}

/** AssetIndexView：物理资产主键/索引元数据。 */
export interface AssetIndexView {
  name: string
  primaryKey: boolean
  unique: boolean
  columnNames: string[]
}

/** ColumnView：物理列 / 逻辑字段统一视图。 */
export interface ColumnView {
  id: string
  assetId: string
  name: string
  physicalName: string | null
  ordinalPosition: number
  dataType: string | null
  nullable: boolean | null
  defaultValue: string | null
  expression: string | null
  sourceComment: string | null
  description: string | null
  active: boolean
  lastSeenAt: string | null
  classifications: ClassificationView[]
  createdAt: string | null
  updatedAt: string | null
}

/** AssetView：目录列表中的资产。 */
export interface AssetView {
  id: string
  assetType: string
  code: string
  name: string
  description: string | null
  sourceId: number | null
  sourceCode: string | null
  sourceType: string | null
  sourceName: string | null
  schemaName: string | null
  physicalName: string | null
  definitionSql: string | null
  targetSourceId: number | null
  targetTableName: string | null
  /** Phase 7：目标 schema（宽表物化）与执行数据源（逻辑模型）；旧后端可能不返回。 */
  targetSchemaName?: string | null
  executionSourceId?: number | null
  /** Phase 7：宽表最近一次成功物化关联的物理资产。 */
  materializedAssetId?: string | null
  materializedAt?: string | null
  sourceComment: string | null
  enabled: boolean
  active: boolean
  lastSeenAt: string | null
  columnCount: number
  classifications: ClassificationView[]
  createdAt: string | null
  updatedAt: string | null
}

/** AssetDetailView = AssetView + columns + indexes。 */
export interface AssetDetailView extends AssetView {
  columns: ColumnView[]
  indexes: AssetIndexView[]
}

/** PUT /governance/assets/{id} 请求体。 */
export interface AssetUpdatePayload {
  name: string
  description?: string
  enabled: boolean
}

/** 分类分级分配目标类型。 */
export type ClassificationTargetType = 'ASSET' | 'COLUMN'

/** PUT /governance/classification-assignments 请求体与响应体。 */
export interface ClassificationAssignmentPayload {
  targetType: ClassificationTargetType
  targetId: string
  classificationIds: number[]
}

export interface ClassificationAssignmentsResponse {
  items: ClassificationView[]
}

/* ---------------- 4B 模型/宽表 ---------------- */

/** 模型资产类型仅 LOGICAL_MODEL / WIDE_TABLE。 */
export type ModelAssetType = 'LOGICAL_MODEL' | 'WIDE_TABLE'

/** ModelView：逻辑模型 / 宽表元数据。 */
export interface ModelView {
  id: string
  assetType: string
  code: string
  name: string
  description: string | null
  enabled: boolean
  definitionSql: string | null
  targetSourceId: number | null
  targetTableName: string | null
  /** Phase 7：逻辑模型执行数据源（可编辑）。 */
  executionSourceId?: number | null
  /** Phase 7：宽表目标 schema（可编辑）。 */
  targetSchemaName?: string | null
  /** Phase 7：宽表最近一次成功物化生成的物理资产（只读）。 */
  materializedAssetId?: string | null
  materializedAt?: string | null
  createdAt: string | null
  updatedAt: string | null
}

/** ModelFieldView：模型字段；id 即 gov_column.id，稳定不变。 */
export interface ModelFieldView {
  id: string
  assetId: string
  name: string
  dataType: string | null
  expression: string | null
  description: string | null
  ordinalPosition: number
  active: boolean
  sourceColumnIds: string[]
  createdAt: string | null
  updatedAt: string | null
}

/** ModelDetailView = ModelView + fields。 */
export interface ModelDetailView extends ModelView {
  fields: ModelFieldView[]
}

/** 字段创建/更新请求体。 */
export interface ModelFieldPayload {
  name: string
  dataType?: string
  expression?: string
  description?: string
  sourceColumnIds?: string[]
}

/** POST /governance/models 请求体。 */
export interface ModelCreatePayload {
  code: string
  name: string
  assetType: ModelAssetType
  description?: string
  enabled: boolean
  definitionSql?: string
  targetSourceId?: number | null
  targetTableName?: string
  targetSchemaName?: string | null
  executionSourceId?: number | null
  fields?: ModelFieldPayload[]
}

/**
 * PUT /governance/models/{id} 请求体；code/assetType 创建后不可改。
 * targetSourceId / targetTableName：省略表示保持原值，显式传 null 表示清空
 * （targetTableName 传空字符串也视为清空）。前端编辑时按表单当前值提交，
 * 宽表清空目标数据源时显式传 null。
 */
export interface ModelUpdatePayload {
  name: string
  description?: string
  enabled: boolean
  definitionSql?: string
  targetSourceId?: number | null
  targetTableName?: string | null
  /** Phase 7：显式 null 清空执行数据源；省略保持原值。 */
  executionSourceId?: number | null
  /** Phase 7：显式 null/空字符串清空目标 schema；省略保持原值。 */
  targetSchemaName?: string | null
}

/* ---------------- 4B 血缘 ---------------- */

export type LineageDirection = 'UPSTREAM' | 'DOWNSTREAM' | 'BOTH'
export type LineageEdgeType = 'ASSET' | 'COLUMN'

/** LineageEdgeView：血缘边。 */
export interface LineageEdgeView {
  id: number
  sourceType: string
  sourceId: string
  targetType: string
  targetId: string
  origin: string
  description: string | null
  createdAt: string | null
}

/** AssetLineageNode。 */
export interface AssetLineageNode {
  id: string
  assetType: string
  code: string
  name: string
}

/** ColumnLineageNode。 */
export interface ColumnLineageNode {
  id: string
  name: string
  assetId: string
  assetCode: string
  assetName: string
}

/** GET /governance/lineage/assets/{assetId} 响应。 */
export interface AssetLineageResponse {
  nodes: AssetLineageNode[]
  edges: LineageEdgeView[]
}

/** GET /governance/lineage/columns/{columnId} 响应。 */
export interface ColumnLineageResponse {
  nodes: ColumnLineageNode[]
  edges: LineageEdgeView[]
}

/** POST /governance/lineage/edges 请求体；origin 固定 MANUAL。 */
export interface LineageEdgeCreatePayload {
  sourceType: LineageEdgeType
  sourceId: string
  targetType: LineageEdgeType
  targetId: string
  description?: string
}

/* ---------------- 4B 质量 ---------------- */

export type QualityRuleType = 'NOT_NULL' | 'UNIQUE' | 'REGEX' | 'RANGE' | 'ROW_COUNT'
export type QualitySeverity = 'ERROR' | 'WARN' | 'INFO'

/** QualityRuleView：规则定义（Phase 4 只保存，不执行）。 */
export interface QualityRuleView {
  id: number
  assetId: string
  columnId: string | null
  name: string
  ruleType: string
  params: Record<string, unknown> | string | null
  severity: string
  enabled: boolean
  description: string | null
  createdAt: string | null
  updatedAt: string | null
}

/** POST/PUT /governance/quality/rules 请求体。 */
export interface QualityRulePayload {
  assetId: string
  columnId: string | null
  name: string
  ruleType: QualityRuleType
  params: Record<string, unknown>
  severity: QualitySeverity
  enabled: boolean
  description?: string
}

/** QualityResultView：检查结果（只读）。 */
export interface QualityResultView {
  id: number
  ruleId: number
  runId: string
  status: string
  passed: boolean
  metrics: Record<string, unknown> | string | null
  message: string | null
  checkedAt: string | null
}

/* ---------------- Phase 7：采集 / 宽表物化 / 质量执行 ---------------- */

/** 采集写入模式。 */
export type CollectionWriteMode = 'FULL_OVERWRITE' | 'APPEND'

/** CollectionView：采集定义。 */
export interface CollectionView {
  id: string
  code: string
  name: string
  description: string | null
  sourceAssetId: string
  sourceAssetName: string | null
  targetSourceId: number | null
  targetSourceName: string | null
  targetSchemaName: string
  targetTableName: string
  writeMode: string
  createTarget: boolean
  enabled: boolean
  createdAt: string | null
  updatedAt: string | null
}

/** POST /governance/collections 请求体。 */
export interface CollectionCreatePayload {
  code: string
  name: string
  description?: string
  sourceAssetId: string
  targetSourceId: number
  targetSchemaName: string
  targetTableName: string
  writeMode: CollectionWriteMode
  createTarget: boolean
  enabled: boolean
}

/** PUT /governance/collections/{id} 请求体；code 不可改。 */
export interface CollectionUpdatePayload {
  name: string
  description?: string
  sourceAssetId: string
  targetSourceId: number
  targetSchemaName: string
  targetTableName: string
  writeMode: CollectionWriteMode
  createTarget: boolean
  enabled: boolean
}

/** CollectionRunView：采集运行记录（runId 即调度运行 UUID）。 */
export interface CollectionRunView {
  runId: string
  collectionId: string
  taskCode: string | null
  status: string
  rowsRead: number
  rowsWritten: number
  errorMessage: string | null
  startedAt: string | null
  finishedAt: string | null
  createdAt: string | null
  createdBy: string | null
}

/** WideTableBuildView：宽表物化构建记录（runId 即调度运行 UUID）。 */
export interface WideTableBuildView {
  runId: string
  assetId: string
  taskCode: string | null
  status: string
  targetSourceId: number | null
  targetSchemaName: string | null
  targetTableName: string | null
  rowsWritten: number
  errorMessage: string | null
  startedAt: string | null
  finishedAt: string | null
  createdAt: string | null
  createdBy: string | null
}

/** QualityCheckRunView：质量检查批次记录（runId 即调度运行 UUID）。 */
export interface QualityCheckRunView {
  runId: string
  taskCode: string | null
  assetId: string | null
  ruleCount: number
  passedCount: number
  failedCount: number
  errorCount: number
  status: string
  message: string | null
  startedAt: string | null
  finishedAt: string | null
  createdAt: string | null
  createdBy: string | null
}

/** POST /governance/quality/checks 可选的批量检查请求体。 */
export interface QualityCheckRequest {
  assetId?: string
  ruleIds?: number[]
}
