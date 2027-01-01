import { LONG_REQUEST_TIMEOUT_MS, buildQuery, request, requestBlob } from '@/api/http'
import { saveBlob, safeFileName } from '@/utils/download'
import type {
  CubeCreatePayload,
  CubeDetailView,
  CubeQueryRequest,
  CubeUpdatePayload,
  CubeView,
  DashboardCreatePayload,
  DashboardDetailView,
  DashboardUpdatePayload,
  DashboardView,
  DatasetCreatePayload,
  DatasetDetailView,
  DatasetExportRequest,
  DatasetQueryRequest,
  DatasetUpdatePayload,
  DatasetView,
  QueryResultView,
  QueryTemplateCreatePayload,
  QueryTemplateUpdatePayload,
  QueryTemplateView,
} from '@/types/analytics'
import type { PageResult } from '@/types/api'

/**
 * Phase 6 探索分析 API 封装，路径与字段以 docs/architecture/phase-6.md 为准。
 * 基础路径 /api/v1/analytics；所有接口经 http.ts 统一附带 token，
 * 401 由全局处理清理会话并跳转登录页；错误体 {error,message}。
 * 前端不拼接 SQL，筛选/排序只传字段 ID 与白名单操作符。
 */

export interface AnalyticsPageQuery {
  page?: number
  size?: number
  keyword?: string
  enabled?: boolean
}

/* ---------------- 数据集 ---------------- */

/** 数据集列表：GET /analytics/datasets?keyword=&enabled=&page=&size=。 */
export function listDatasets(query: AnalyticsPageQuery = {}): Promise<PageResult<DatasetView>> {
  const qs = buildQuery({
    page: query.page,
    size: query.size,
    keyword: query.keyword,
    enabled: query.enabled,
  })
  return request<PageResult<DatasetView>>(`/analytics/datasets${qs}`)
}

/** 数据集详情：GET /analytics/datasets/{id}（字段按当前用户数据权限过滤）。 */
export function getDataset(id: string): Promise<DatasetDetailView> {
  return request<DatasetDetailView>(`/analytics/datasets/${encodeURIComponent(id)}`)
}

/** 创建数据集：POST /analytics/datasets → 201 DatasetDetailView。 */
export function createDataset(payload: DatasetCreatePayload): Promise<DatasetDetailView> {
  return request<DatasetDetailView>('/analytics/datasets', { method: 'POST', body: payload })
}

/** 更新数据集：PUT /analytics/datasets/{id} → DatasetDetailView。 */
export function updateDataset(
  id: string,
  payload: DatasetUpdatePayload,
): Promise<DatasetDetailView> {
  return request<DatasetDetailView>(`/analytics/datasets/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body: payload,
  })
}

/** 删除数据集：DELETE /analytics/datasets/{id} → 204；被 Cube 引用时 409。 */
export function deleteDataset(id: string): Promise<void> {
  return request<void>(`/analytics/datasets/${encodeURIComponent(id)}`, { method: 'DELETE' })
}

/** 数据集查询：POST /analytics/datasets/{id}/query。 */
export function queryDataset(
  id: string,
  payload: DatasetQueryRequest,
): Promise<QueryResultView> {
  return request<QueryResultView>(`/analytics/datasets/${encodeURIComponent(id)}/query`, {
    method: 'POST',
    body: payload,
    timeoutMs: LONG_REQUEST_TIMEOUT_MS,
  })
}

export interface CsvDownloadResult {
  filename: string
  size: number
  /** 引擎导出上限（响应头 X-Export-Max-Rows）；仅用于提示，不参与成功判定。 */
  maxRows: number | null
}

/**
 * 数据集 CSV 导出：POST /analytics/datasets/{id}/export。
 * 通过 requestBlob 附带 Authorization 并以 POST 发送请求体；
 * 写入 CSV 前失败时后端返回 JSON {error,message}，由 http.ts 转成 HttpError 抛出。
 * 成功后触发浏览器下载并返回文件名/大小。
 */
export async function exportDatasetCsv(
  id: string,
  payload: DatasetExportRequest,
): Promise<CsvDownloadResult> {
  const result = await requestBlob(`/analytics/datasets/${encodeURIComponent(id)}/export`, {
    method: 'POST',
    body: payload,
    headers: { Accept: 'text/csv, application/json' },
    timeoutMs: LONG_REQUEST_TIMEOUT_MS,
  })
  const filename = safeFileName(result.filename, `dataset-${id.slice(0, 8)}.csv`)
  // X-Export-Max-Rows 由后端任务 33 起返回；缺省/非法值安全降级为 null。
  const maxRowsHeader = result.headers.get('x-export-max-rows')
  const parsedMaxRows =
    maxRowsHeader !== null && maxRowsHeader.trim() !== ''
      ? Number(maxRowsHeader)
      : Number.NaN
  const maxRows =
    Number.isFinite(parsedMaxRows) && parsedMaxRows > 0 ? Math.trunc(parsedMaxRows) : null
  saveBlob(result.blob, filename)
  return { filename, size: result.blob.size, maxRows }
}

/* ---------------- 查询模板 ---------------- */

export interface TemplateQuery {
  datasetId?: string
  keyword?: string
  page?: number
  size?: number
}

/** 查询模板列表：GET /analytics/templates?datasetId=&keyword=&page=&size=。 */
export function listTemplates(query: TemplateQuery = {}): Promise<PageResult<QueryTemplateView>> {
  const qs = buildQuery({
    datasetId: query.datasetId,
    keyword: query.keyword,
    page: query.page,
    size: query.size,
  })
  return request<PageResult<QueryTemplateView>>(`/analytics/templates${qs}`)
}

/** 查询模板详情：GET /analytics/templates/{id}。 */
export function getTemplate(id: string): Promise<QueryTemplateView> {
  return request<QueryTemplateView>(`/analytics/templates/${encodeURIComponent(id)}`)
}

/** 创建查询模板：POST /analytics/templates → 201。 */
export function createTemplate(
  payload: QueryTemplateCreatePayload,
): Promise<QueryTemplateView> {
  return request<QueryTemplateView>('/analytics/templates', { method: 'POST', body: payload })
}

/** 更新查询模板：PUT /analytics/templates/{id}。 */
export function updateTemplate(
  id: string,
  payload: QueryTemplateUpdatePayload,
): Promise<QueryTemplateView> {
  return request<QueryTemplateView>(`/analytics/templates/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body: payload,
  })
}

/** 删除查询模板：DELETE /analytics/templates/{id} → 204。 */
export function deleteTemplate(id: string): Promise<void> {
  return request<void>(`/analytics/templates/${encodeURIComponent(id)}`, { method: 'DELETE' })
}

/* ---------------- Cube ---------------- */

/** Cube 列表：GET /analytics/cubes?keyword=&enabled=&page=&size=。 */
export function listCubes(query: AnalyticsPageQuery = {}): Promise<PageResult<CubeView>> {
  const qs = buildQuery({
    page: query.page,
    size: query.size,
    keyword: query.keyword,
    enabled: query.enabled,
  })
  return request<PageResult<CubeView>>(`/analytics/cubes${qs}`)
}

/** Cube 详情：GET /analytics/cubes/{id}（含 dimensions/measures）。 */
export function getCube(id: string): Promise<CubeDetailView> {
  return request<CubeDetailView>(`/analytics/cubes/${encodeURIComponent(id)}`)
}

/** 创建 Cube：POST /analytics/cubes → 201。 */
export function createCube(payload: CubeCreatePayload): Promise<CubeDetailView> {
  return request<CubeDetailView>('/analytics/cubes', { method: 'POST', body: payload })
}

/** 更新 Cube：PUT /analytics/cubes/{id} → CubeDetailView。 */
export function updateCube(id: string, payload: CubeUpdatePayload): Promise<CubeDetailView> {
  return request<CubeDetailView>(`/analytics/cubes/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body: payload,
  })
}

/** 删除 Cube：DELETE /analytics/cubes/{id} → 204；被仪表盘组件引用时 409。 */
export function deleteCube(id: string): Promise<void> {
  return request<void>(`/analytics/cubes/${encodeURIComponent(id)}`, { method: 'DELETE' })
}

/** Cube 查询：POST /analytics/cubes/{id}/query。 */
export function queryCube(id: string, payload: CubeQueryRequest): Promise<QueryResultView> {
  return request<QueryResultView>(`/analytics/cubes/${encodeURIComponent(id)}/query`, {
    method: 'POST',
    body: payload,
    timeoutMs: LONG_REQUEST_TIMEOUT_MS,
  })
}

/* ---------------- 仪表盘 ---------------- */

/** 仪表盘列表：GET /analytics/dashboards?keyword=&enabled=&page=&size=。 */
export function listDashboards(
  query: AnalyticsPageQuery = {},
): Promise<PageResult<DashboardView>> {
  const qs = buildQuery({
    page: query.page,
    size: query.size,
    keyword: query.keyword,
    enabled: query.enabled,
  })
  return request<PageResult<DashboardView>>(`/analytics/dashboards${qs}`)
}

/** 仪表盘详情：GET /analytics/dashboards/{id}（含 widgets，按 positionY/positionX 排序）。 */
export function getDashboard(id: string): Promise<DashboardDetailView> {
  return request<DashboardDetailView>(`/analytics/dashboards/${encodeURIComponent(id)}`)
}

/** 创建仪表盘：POST /analytics/dashboards → 201。 */
export function createDashboard(
  payload: DashboardCreatePayload,
): Promise<DashboardDetailView> {
  return request<DashboardDetailView>('/analytics/dashboards', { method: 'POST', body: payload })
}

/** 更新仪表盘：PUT /analytics/dashboards/{id} → DashboardDetailView。 */
export function updateDashboard(
  id: string,
  payload: DashboardUpdatePayload,
): Promise<DashboardDetailView> {
  return request<DashboardDetailView>(`/analytics/dashboards/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body: payload,
  })
}

/** 删除仪表盘：DELETE /analytics/dashboards/{id} → 204。 */
export function deleteDashboard(id: string): Promise<void> {
  return request<void>(`/analytics/dashboards/${encodeURIComponent(id)}`, { method: 'DELETE' })
}
