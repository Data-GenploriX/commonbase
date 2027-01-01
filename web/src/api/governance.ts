import { LONG_REQUEST_TIMEOUT_MS, buildQuery, request } from '@/api/http'
import type { PageResult } from '@/types/api'
import type {
  AssetDetailView,
  AssetLineageResponse,
  AssetUpdatePayload,
  AssetView,
  ClassificationAssignmentPayload,
  ClassificationAssignmentsResponse,
  ClassificationSavePayload,
  ClassificationView,
  CollectionCreatePayload,
  CollectionRunView,
  CollectionUpdatePayload,
  CollectionView,
  ColumnLineageResponse,
  DataSourceCreatePayload,
  DataSourceTestResult,
  DataSourceUpdatePayload,
  DataSourceView,
  LineageDirection,
  LineageEdgeCreatePayload,
  LineageEdgeView,
  MetadataSyncRunView,
  ModelCreatePayload,
  ModelDetailView,
  ModelFieldPayload,
  ModelFieldView,
  ModelUpdatePayload,
  ModelView,
  QualityCheckRequest,
  QualityCheckRunView,
  QualityResultView,
  QualityRulePayload,
  QualityRuleView,
  SourceTypeView,
  WideTableBuildView,
} from '@/types/governance'

/**
 * Phase 4 数据治理 API 封装，路径与字段以 docs/architecture/phase-4.md 为准。
 * 基础路径 /api/v1/governance；所有接口经 http.ts 统一附带 token，
 * 401 由全局处理清理会话并跳转登录页；错误体 {error,message}。
 */

export interface PageQuery {
  page?: number
  size?: number
}

/* ---------------- 4A 数据源 ---------------- */

export interface DataSourceQuery extends PageQuery {
  keyword?: string
  sourceType?: string
  enabled?: boolean
}

/** 源类型列表：GET /governance/source-types → {items:[{sourceType,label,capabilities}]}。 */
export async function listSourceTypes(): Promise<SourceTypeView[]> {
  const result = await request<{ items: SourceTypeView[] }>('/governance/source-types')
  return Array.isArray(result?.items) ? result.items : []
}

/** 数据源列表：GET /governance/data-sources?page=&size=&keyword=&sourceType=&enabled=。 */
export function listDataSources(
  query: DataSourceQuery = {},
): Promise<PageResult<DataSourceView>> {
  const qs = buildQuery({
    page: query.page,
    size: query.size,
    keyword: query.keyword,
    sourceType: query.sourceType,
    enabled: query.enabled,
  })
  return request<PageResult<DataSourceView>>(`/governance/data-sources${qs}`)
}

/** 数据源详情：GET /governance/data-sources/{id}。 */
export function getDataSource(id: number): Promise<DataSourceView> {
  return request<DataSourceView>(`/governance/data-sources/${id}`)
}

/** 创建数据源：POST /governance/data-sources → 201 DataSourceView。 */
export function createDataSource(payload: DataSourceCreatePayload): Promise<DataSourceView> {
  return request<DataSourceView>('/governance/data-sources', { method: 'POST', body: payload })
}

/** 更新数据源：PUT /governance/data-sources/{id}；password 省略/空表示不修改。 */
export function updateDataSource(
  id: number,
  payload: DataSourceUpdatePayload,
): Promise<DataSourceView> {
  return request<DataSourceView>(`/governance/data-sources/${id}`, {
    method: 'PUT',
    body: payload,
  })
}

/** 删除数据源：DELETE /governance/data-sources/{id} → 204；被引用时 409。 */
export function deleteDataSource(id: number): Promise<void> {
  return request<void>(`/governance/data-sources/${id}`, { method: 'DELETE' })
}

/** 测试连接：POST /governance/data-sources/{id}/test → 200 {success,message,latencyMs}。 */
export function testDataSource(id: number): Promise<DataSourceTestResult> {
  return request<DataSourceTestResult>(`/governance/data-sources/${id}/test`, {
    method: 'POST',
    timeoutMs: LONG_REQUEST_TIMEOUT_MS,
  })
}

/** schema 列表：GET /governance/data-sources/{id}/schemas → {items:["public", ...]}。 */
export async function listDataSourceSchemas(id: number): Promise<string[]> {
  const result = await request<{ items: string[] }>(`/governance/data-sources/${id}/schemas`)
  return Array.isArray(result?.items)
    ? result.items.filter((item): item is string => typeof item === 'string')
    : []
}

/** 同步元数据：POST /governance/data-sources/{id}/sync（body 可选 {schemas}）→ 201 run。 */
export function syncDataSource(
  id: number,
  schemas?: string[],
): Promise<MetadataSyncRunView> {
  const body = schemas && schemas.length > 0 ? { schemas } : {}
  return request<MetadataSyncRunView>(`/governance/data-sources/${id}/sync`, {
    method: 'POST',
    body,
    timeoutMs: LONG_REQUEST_TIMEOUT_MS,
  })
}

/** 同步历史：GET /governance/data-sources/{id}/sync-runs?page=&size=。 */
export function listDataSourceSyncRuns(
  id: number,
  query: PageQuery = {},
): Promise<PageResult<MetadataSyncRunView>> {
  const qs = buildQuery({ page: query.page, size: query.size })
  return request<PageResult<MetadataSyncRunView>>(`/governance/data-sources/${id}/sync-runs${qs}`)
}

/* ---------------- 4A 目录/资产 ---------------- */

export interface AssetQuery extends PageQuery {
  keyword?: string
  assetType?: string
  sourceId?: number
  active?: boolean
  enabled?: boolean
  classificationId?: number
}

/** 资产目录：GET /governance/assets?page=&size=&keyword=&assetType=&sourceId=&active=&enabled=&classificationId=。 */
export function listAssets(query: AssetQuery = {}): Promise<PageResult<AssetView>> {
  const qs = buildQuery({
    page: query.page,
    size: query.size,
    keyword: query.keyword,
    assetType: query.assetType,
    sourceId: query.sourceId,
    active: query.active,
    enabled: query.enabled,
    classificationId: query.classificationId,
  })
  return request<PageResult<AssetView>>(`/governance/assets${qs}`)
}

/** 资产详情：GET /governance/assets/{id} → AssetDetailView（含 columns/indexes）。 */
export function getAsset(id: string): Promise<AssetDetailView> {
  return request<AssetDetailView>(`/governance/assets/${encodeURIComponent(id)}`)
}

/** 更新资产：PUT /governance/assets/{id}（name/description/enabled）→ AssetView。 */
export function updateAsset(id: string, payload: AssetUpdatePayload): Promise<AssetView> {
  return request<AssetView>(`/governance/assets/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body: payload,
  })
}

/* ---------------- 4A 分类分级 ---------------- */

export interface ClassificationQuery {
  kind?: string
  enabled?: boolean
}

/** 分类分级列表：GET /governance/classifications?kind=&enabled= → {items}。 */
export async function listClassifications(
  query: ClassificationQuery = {},
): Promise<ClassificationView[]> {
  const qs = buildQuery({ kind: query.kind, enabled: query.enabled })
  const result = await request<{ items: ClassificationView[] }>(`/governance/classifications${qs}`)
  return Array.isArray(result?.items) ? result.items : []
}

/** 创建分类分级：POST /governance/classifications → 201 ClassificationView。 */
export function createClassification(
  payload: ClassificationSavePayload,
): Promise<ClassificationView> {
  return request<ClassificationView>('/governance/classifications', {
    method: 'POST',
    body: payload,
  })
}

/** 更新分类分级：PUT /governance/classifications/{id} → 200 ClassificationView。 */
export function updateClassification(
  id: number,
  payload: ClassificationSavePayload,
): Promise<ClassificationView> {
  return request<ClassificationView>(`/governance/classifications/${id}`, {
    method: 'PUT',
    body: payload,
  })
}

/** 删除分类分级：DELETE /governance/classifications/{id} → 204；仍被分配时 409。 */
export function deleteClassification(id: number): Promise<void> {
  return request<void>(`/governance/classifications/${id}`, { method: 'DELETE' })
}

/** 查询目标已分配的分类分级：GET /governance/classification-assignments?targetType=&targetId=。 */
export async function getClassificationAssignments(
  targetType: 'ASSET' | 'COLUMN',
  targetId: string,
): Promise<ClassificationView[]> {
  const qs = buildQuery({ targetType, targetId })
  const result = await request<ClassificationAssignmentsResponse>(
    `/governance/classification-assignments${qs}`,
  )
  return Array.isArray(result?.items) ? result.items : []
}

/** 整体替换目标分类分级：PUT /governance/classification-assignments → {items}。 */
export async function replaceClassificationAssignments(
  payload: ClassificationAssignmentPayload,
): Promise<ClassificationView[]> {
  const result = await request<ClassificationAssignmentsResponse>(
    '/governance/classification-assignments',
    { method: 'PUT', body: payload },
  )
  return Array.isArray(result?.items) ? result.items : []
}

/* ---------------- 4B 模型/宽表 ---------------- */

export interface ModelQuery extends PageQuery {
  keyword?: string
  assetType?: string
  enabled?: boolean
}

/** 模型/宽表列表：GET /governance/models?page=&size=&keyword=&assetType=&enabled=。 */
export function listModels(query: ModelQuery = {}): Promise<PageResult<ModelView>> {
  const qs = buildQuery({
    page: query.page,
    size: query.size,
    keyword: query.keyword,
    assetType: query.assetType,
    enabled: query.enabled,
  })
  return request<PageResult<ModelView>>(`/governance/models${qs}`)
}

/** 模型详情：GET /governance/models/{id} → ModelDetailView（含 fields）。 */
export function getModel(id: string): Promise<ModelDetailView> {
  return request<ModelDetailView>(`/governance/models/${encodeURIComponent(id)}`)
}

/** 创建模型：POST /governance/models → 201 ModelDetailView。 */
export function createModel(payload: ModelCreatePayload): Promise<ModelDetailView> {
  return request<ModelDetailView>('/governance/models', { method: 'POST', body: payload })
}

/** 更新模型：PUT /governance/models/{id} → ModelView；code 创建后不可改。 */
export function updateModel(id: string, payload: ModelUpdatePayload): Promise<ModelView> {
  return request<ModelView>(`/governance/models/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body: payload,
  })
}

/** 删除模型：DELETE /governance/models/{id} → 204；有质量规则时 409。 */
export function deleteModel(id: string): Promise<void> {
  return request<void>(`/governance/models/${encodeURIComponent(id)}`, { method: 'DELETE' })
}

/** 新增字段：POST /governance/models/{id}/fields → 201 ModelFieldView。 */
export function createModelField(
  modelId: string,
  payload: ModelFieldPayload,
): Promise<ModelFieldView> {
  return request<ModelFieldView>(`/governance/models/${encodeURIComponent(modelId)}/fields`, {
    method: 'POST',
    body: payload,
  })
}

/** 更新字段：PUT /governance/models/{id}/fields/{fieldId} → ModelFieldView。 */
export function updateModelField(
  modelId: string,
  fieldId: string,
  payload: ModelFieldPayload,
): Promise<ModelFieldView> {
  return request<ModelFieldView>(
    `/governance/models/${encodeURIComponent(modelId)}/fields/${encodeURIComponent(fieldId)}`,
    { method: 'PUT', body: payload },
  )
}

/** 删除字段：DELETE /governance/models/{id}/fields/{fieldId} → 204；有质量规则时 409。 */
export function deleteModelField(modelId: string, fieldId: string): Promise<void> {
  return request<void>(
    `/governance/models/${encodeURIComponent(modelId)}/fields/${encodeURIComponent(fieldId)}`,
    { method: 'DELETE' },
  )
}

/* ---------------- 4B 血缘 ---------------- */

export interface LineageQuery {
  direction?: LineageDirection
  depth?: number
}

/** 资产级血缘：GET /governance/lineage/assets/{assetId}?direction=&depth=。 */
export function getAssetLineage(
  assetId: string,
  query: LineageQuery = {},
): Promise<AssetLineageResponse> {
  const qs = buildQuery({ direction: query.direction, depth: query.depth })
  return request<AssetLineageResponse>(
    `/governance/lineage/assets/${encodeURIComponent(assetId)}${qs}`,
    { timeoutMs: LONG_REQUEST_TIMEOUT_MS },
  )
}

/** 列级血缘：GET /governance/lineage/columns/{columnId}?direction=&depth=。 */
export function getColumnLineage(
  columnId: string,
  query: LineageQuery = {},
): Promise<ColumnLineageResponse> {
  const qs = buildQuery({ direction: query.direction, depth: query.depth })
  return request<ColumnLineageResponse>(
    `/governance/lineage/columns/${encodeURIComponent(columnId)}${qs}`,
    { timeoutMs: LONG_REQUEST_TIMEOUT_MS },
  )
}

/** 新增手工血缘边：POST /governance/lineage/edges → 201 LineageEdgeView（origin=MANUAL）。 */
export function createLineageEdge(payload: LineageEdgeCreatePayload): Promise<LineageEdgeView> {
  return request<LineageEdgeView>('/governance/lineage/edges', {
    method: 'POST',
    body: payload,
  })
}

/** 删除血缘边：DELETE /governance/lineage/edges/{id} → 204。 */
export function deleteLineageEdge(id: number): Promise<void> {
  return request<void>(`/governance/lineage/edges/${id}`, { method: 'DELETE' })
}

/* ---------------- 4B 质量 ---------------- */

export interface QualityRuleQuery extends PageQuery {
  assetId?: string
  columnId?: string
  ruleType?: string
  enabled?: boolean
}

export interface QualityResultQuery extends PageQuery {
  ruleId?: number
  status?: string
}

/** 质量规则列表：GET /governance/quality/rules?page=&size=&assetId=&columnId=&ruleType=&enabled=。 */
export function listQualityRules(
  query: QualityRuleQuery = {},
): Promise<PageResult<QualityRuleView>> {
  const qs = buildQuery({
    page: query.page,
    size: query.size,
    assetId: query.assetId,
    columnId: query.columnId,
    ruleType: query.ruleType,
    enabled: query.enabled,
  })
  return request<PageResult<QualityRuleView>>(`/governance/quality/rules${qs}`)
}

/** 质量规则详情：GET /governance/quality/rules/{id}。 */
export function getQualityRule(id: number): Promise<QualityRuleView> {
  return request<QualityRuleView>(`/governance/quality/rules/${id}`)
}

/** 创建质量规则：POST /governance/quality/rules → 201 QualityRuleView。 */
export function createQualityRule(payload: QualityRulePayload): Promise<QualityRuleView> {
  return request<QualityRuleView>('/governance/quality/rules', {
    method: 'POST',
    body: payload,
  })
}

/** 更新质量规则：PUT /governance/quality/rules/{id} → 200 QualityRuleView。 */
export function updateQualityRule(
  id: number,
  payload: QualityRulePayload,
): Promise<QualityRuleView> {
  return request<QualityRuleView>(`/governance/quality/rules/${id}`, {
    method: 'PUT',
    body: payload,
  })
}

/** 删除质量规则：DELETE /governance/quality/rules/{id} → 204。 */
export function deleteQualityRule(id: number): Promise<void> {
  return request<void>(`/governance/quality/rules/${id}`, { method: 'DELETE' })
}

/** 质量结果查询：GET /governance/quality/results?ruleId=&status=&page=&size=（只读）。 */
export function listQualityResults(
  query: QualityResultQuery = {},
): Promise<PageResult<QualityResultView>> {
  const qs = buildQuery({
    ruleId: query.ruleId,
    status: query.status,
    page: query.page,
    size: query.size,
  })
  return request<PageResult<QualityResultView>>(`/governance/quality/results${qs}`)
}

/* ---------------- Phase 7：数据采集 ---------------- */

export interface CollectionQuery extends PageQuery {
  keyword?: string
  enabled?: boolean
}

/** 采集列表：GET /governance/collections?keyword=&enabled=&page=&size=。 */
export function listCollections(
  query: CollectionQuery = {},
): Promise<PageResult<CollectionView>> {
  const qs = buildQuery({
    page: query.page,
    size: query.size,
    keyword: query.keyword,
    enabled: query.enabled,
  })
  return request<PageResult<CollectionView>>(`/governance/collections${qs}`)
}

/** 采集详情：GET /governance/collections/{id}。 */
export function getCollection(id: string): Promise<CollectionView> {
  return request<CollectionView>(`/governance/collections/${encodeURIComponent(id)}`)
}

/** 创建采集：POST /governance/collections → 201 CollectionView。 */
export function createCollection(payload: CollectionCreatePayload): Promise<CollectionView> {
  return request<CollectionView>('/governance/collections', { method: 'POST', body: payload })
}

/** 更新采集：PUT /governance/collections/{id} → CollectionView；code 不可改。 */
export function updateCollection(
  id: string,
  payload: CollectionUpdatePayload,
): Promise<CollectionView> {
  return request<CollectionView>(`/governance/collections/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body: payload,
  })
}

/** 删除采集：DELETE /governance/collections/{id} → 204；存在 QUEUED/RUNNING 运行时 409。 */
export function deleteCollection(id: string): Promise<void> {
  return request<void>(`/governance/collections/${encodeURIComponent(id)}`, { method: 'DELETE' })
}

/** 立即运行采集：POST /governance/collections/{id}/run → 201 CollectionRunView。 */
export function runCollection(id: string): Promise<CollectionRunView> {
  return request<CollectionRunView>(`/governance/collections/${encodeURIComponent(id)}/run`, {
    method: 'POST',
    timeoutMs: LONG_REQUEST_TIMEOUT_MS,
  })
}

/** 采集运行历史：GET /governance/collections/{id}/runs?page=&size=。 */
export function listCollectionRuns(
  id: string,
  query: PageQuery = {},
): Promise<PageResult<CollectionRunView>> {
  const qs = buildQuery({ page: query.page, size: query.size })
  return request<PageResult<CollectionRunView>>(
    `/governance/collections/${encodeURIComponent(id)}/runs${qs}`,
  )
}

/* ---------------- Phase 7：宽表物化 ---------------- */

/** 物化宽表：POST /governance/models/{id}/build → 201 WideTableBuildView。 */
export function buildWideTable(id: string): Promise<WideTableBuildView> {
  return request<WideTableBuildView>(
    `/governance/models/${encodeURIComponent(id)}/build`,
    { method: 'POST', timeoutMs: LONG_REQUEST_TIMEOUT_MS },
  )
}

/** 宽表构建历史：GET /governance/models/{id}/builds?page=&size=。 */
export function listWideTableBuilds(
  id: string,
  query: PageQuery = {},
): Promise<PageResult<WideTableBuildView>> {
  const qs = buildQuery({ page: query.page, size: query.size })
  return request<PageResult<WideTableBuildView>>(
    `/governance/models/${encodeURIComponent(id)}/builds${qs}`,
  )
}

/* ---------------- Phase 7：质量执行 ---------------- */

/** 立即运行质量规则：POST /governance/quality/rules/{id}/run → 201 QualityCheckRunView。 */
export function runQualityRule(id: number): Promise<QualityCheckRunView> {
  return request<QualityCheckRunView>(`/governance/quality/rules/${id}/run`, {
    method: 'POST',
    timeoutMs: LONG_REQUEST_TIMEOUT_MS,
  })
}

/** 质量检查批次历史：GET /governance/quality/check-runs?page=&size=。 */
export function listQualityCheckRuns(
  query: PageQuery = {},
): Promise<PageResult<QualityCheckRunView>> {
  const qs = buildQuery({ page: query.page, size: query.size })
  return request<PageResult<QualityCheckRunView>>(`/governance/quality/check-runs${qs}`)
}

/** 批量质量检查（可选）：POST /governance/quality/checks → 201 QualityCheckRunView。 */
export function runQualityChecks(payload: QualityCheckRequest): Promise<QualityCheckRunView> {
  return request<QualityCheckRunView>('/governance/quality/checks', {
    method: 'POST',
    body: payload,
    timeoutMs: LONG_REQUEST_TIMEOUT_MS,
  })
}
