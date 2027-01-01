import { LONG_REQUEST_TIMEOUT_MS, buildQuery, request, requestBlob } from '@/api/http'
import { saveBlob, safeFileName } from '@/utils/download'
import type { PageResult } from '@/types/api'
import type {
  ApplicationApprovePayload,
  ApplicationCreatePayload,
  ApplicationRejectPayload,
  ApplicationView,
  GrantView,
  MarketCsvDownloadResult,
  ProductCatalogDetailView,
  ProductCatalogView,
  ProductCreatePayload,
  ProductDeliveryRequest,
  ProductDetailView,
  ProductExportRequest,
  ProductQueryResultView,
  ProductReviewPayload,
  ProductUpdatePayload,
  ProductView,
} from '@/types/market'

/**
 * Phase 8 数据产品集市 API 封装，路径与字段以 docs/architecture/phase-8.md 与后端最终契约为准。
 * 基础路径 /api/v1/market；所有接口经 http.ts 统一附带 token，
 * 401 由全局处理清理会话并跳转登录页；错误体 {error,message}。
 * 前端不拼接 SQL，交付查询只传允许字段 ID 与白名单操作符。
 */

export interface MarketPageQuery {
  page?: number
  size?: number
}

export interface CatalogQuery extends MarketPageQuery {
  keyword?: string
  category?: string
}

export interface ProductManageQuery extends CatalogQuery {
  status?: string
}

export interface ApplicationQuery extends MarketPageQuery {
  status?: string
  productId?: string
}

export interface GrantQuery extends MarketPageQuery {
  status?: string
}

/* ---------------- 产品目录（只读 PUBLISHED，market:product:read） ---------------- */

/**
 * 已上架产品目录：GET /market/catalog?keyword=&category=&page=&size=。
 * allowedFields 按 QUERY 数据权限过滤/标记；exportAllowedFields（若后端返回）按 EXPORT 过滤/标记。
 */
export function listCatalog(query: CatalogQuery = {}): Promise<PageResult<ProductCatalogView>> {
  const qs = buildQuery({
    keyword: query.keyword,
    category: query.category,
    page: query.page,
    size: query.size,
  })
  return request<PageResult<ProductCatalogView>>(`/market/catalog${qs}`)
}

/**
 * 目录产品详情：GET /market/catalog/{id}（仅 PUBLISHED）。
 * allowedFields 按当前用户 QUERY 数据权限过滤/标记；exportAllowedFields（若返回）按 EXPORT 过滤/标记，
 * FILE 产品导出字段使用后者（缺失时前端回退 allowedFields 并提示）。
 */
export function getCatalogProduct(id: string): Promise<ProductCatalogDetailView> {
  return request<ProductCatalogDetailView>(`/market/catalog/${encodeURIComponent(id)}`)
}

/* ---------------- 产品管理（create/update/submit/review/offline 任一管理权限） ---------------- */

/** 产品管理列表：GET /market/products?keyword=&status=&category=&page=&size=。 */
export function listManagedProducts(
  query: ProductManageQuery = {},
): Promise<PageResult<ProductView>> {
  const qs = buildQuery({
    keyword: query.keyword,
    status: query.status,
    category: query.category,
    page: query.page,
    size: query.size,
  })
  return request<PageResult<ProductView>>(`/market/products${qs}`)
}

/** 产品管理详情：GET /market/products/{id}（全状态，含 versions 与当前定义允许字段）。 */
export function getManagedProduct(id: string): Promise<ProductDetailView> {
  return request<ProductDetailView>(`/market/products/${encodeURIComponent(id)}`)
}

/** 创建产品草稿：POST /market/products → 201 ProductDetailView。 */
export function createProduct(payload: ProductCreatePayload): Promise<ProductDetailView> {
  return request<ProductDetailView>('/market/products', { method: 'POST', body: payload })
}

/** 更新产品草稿/下架定义：PUT /market/products/{id}（整体替换，仅 DRAFT/OFFLINE）。 */
export function updateProduct(
  id: string,
  payload: ProductUpdatePayload,
): Promise<ProductDetailView> {
  return request<ProductDetailView>(`/market/products/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body: payload,
  })
}

/** 提交审核：POST /market/products/{id}/submit（生成新的不可变版本，状态 PENDING_REVIEW）。 */
export function submitProduct(id: string): Promise<ProductDetailView> {
  return request<ProductDetailView>(`/market/products/${encodeURIComponent(id)}/submit`, {
    method: 'POST',
  })
}

/** 审核：POST /market/products/{id}/review body {decision,comment?}；通过即 PUBLISHED，自审批 409。 */
export function reviewProduct(
  id: string,
  payload: ProductReviewPayload,
): Promise<ProductDetailView> {
  return request<ProductDetailView>(`/market/products/${encodeURIComponent(id)}/review`, {
    method: 'POST',
    body: payload,
  })
}

/** 下架：POST /market/products/{id}/offline（仅 PUBLISHED → OFFLINE）。 */
export function offlineProduct(id: string): Promise<ProductDetailView> {
  return request<ProductDetailView>(`/market/products/${encodeURIComponent(id)}/offline`, {
    method: 'POST',
  })
}

/* ---------------- 申请与审批 ---------------- */

/** 提交申请：POST /market/applications → 201 ApplicationView（market:request:create）。 */
export function createApplication(payload: ApplicationCreatePayload): Promise<ApplicationView> {
  return request<ApplicationView>('/market/applications', { method: 'POST', body: payload })
}

/** 我的申请：GET /market/applications/mine?status=&page=&size=（market:request:read，仅当前用户）。 */
export function listMyApplications(
  query: ApplicationQuery = {},
): Promise<PageResult<ApplicationView>> {
  const qs = buildQuery({
    status: query.status,
    page: query.page,
    size: query.size,
  })
  return request<PageResult<ApplicationView>>(`/market/applications/mine${qs}`)
}

/** 取消自己的待审批申请：POST /market/applications/{id}/cancel（market:request:cancel）。 */
export function cancelApplication(id: string): Promise<ApplicationView> {
  return request<ApplicationView>(`/market/applications/${encodeURIComponent(id)}/cancel`, {
    method: 'POST',
  })
}

/** 审核队列：GET /market/applications?status=&productId=&page=&size=（market:request:approve）。 */
export function listApplicationQueue(
  query: ApplicationQuery = {},
): Promise<PageResult<ApplicationView>> {
  const qs = buildQuery({
    status: query.status,
    productId: query.productId,
    page: query.page,
    size: query.size,
  })
  return request<PageResult<ApplicationView>>(`/market/applications${qs}`)
}

/** 批准申请并生成授权：POST /market/applications/{id}/approve（market:request:approve）。 */
export function approveApplication(
  id: string,
  payload: ApplicationApprovePayload = {},
): Promise<ApplicationView> {
  return request<ApplicationView>(`/market/applications/${encodeURIComponent(id)}/approve`, {
    method: 'POST',
    body: payload,
  })
}

/** 拒绝申请：POST /market/applications/{id}/reject（market:request:reject）。 */
export function rejectApplication(
  id: string,
  payload: ApplicationRejectPayload = {},
): Promise<ApplicationView> {
  return request<ApplicationView>(`/market/applications/${encodeURIComponent(id)}/reject`, {
    method: 'POST',
    body: payload,
  })
}

/* ---------------- 授权 ---------------- */

/** 我的授权：GET /market/grants/mine?status=&page=&size=（market:grant:read，仅当前用户）。 */
export function listMyGrants(query: GrantQuery = {}): Promise<PageResult<GrantView>> {
  const qs = buildQuery({
    status: query.status,
    page: query.page,
    size: query.size,
  })
  return request<PageResult<GrantView>>(`/market/grants/mine${qs}`)
}

/**
 * 全部授权：GET /market/grants?status=&page=&size=。
 * 权限：market:grant:revoke 或 market:request:approve 或 ADMIN。
 */
export function listAllGrants(query: GrantQuery = {}): Promise<PageResult<GrantView>> {
  const qs = buildQuery({
    status: query.status,
    page: query.page,
    size: query.size,
  })
  return request<PageResult<GrantView>>(`/market/grants${qs}`)
}

/** 撤销授权：POST /market/grants/{id}/revoke（market:grant:revoke，仅有效 ACTIVE 可撤销）。 */
export function revokeGrant(id: string): Promise<GrantView> {
  return request<GrantView>(`/market/grants/${encodeURIComponent(id)}/revoke`, {
    method: 'POST',
  })
}

/* ---------------- 交付 ---------------- */

/** API 交付查询：POST /market/products/{id}/query（market:delivery:query，API 模式 + 有效授权）。 */
export function queryProduct(
  id: string,
  payload: ProductDeliveryRequest,
): Promise<ProductQueryResultView> {
  return request<ProductQueryResultView>(`/market/products/${encodeURIComponent(id)}/query`, {
    method: 'POST',
    body: payload,
    timeoutMs: LONG_REQUEST_TIMEOUT_MS,
  })
}

/**
 * FILE 交付导出 CSV：POST /market/products/{id}/export（market:delivery:export，FILE 模式 + 有效授权）。
 * 通过 requestBlob 附带 Authorization 并以 POST 发送请求体；
 * 写入 CSV 前失败时后端返回 JSON {error,message}，由 http.ts 转成 HttpError 抛出。
 * 成功后触发浏览器下载并返回文件名/大小/导出上限。
 */
export async function exportProductCsv(
  id: string,
  payload: ProductExportRequest,
): Promise<MarketCsvDownloadResult> {
  const result = await requestBlob(`/market/products/${encodeURIComponent(id)}/export`, {
    method: 'POST',
    body: payload,
    headers: { Accept: 'text/csv, application/json' },
    timeoutMs: LONG_REQUEST_TIMEOUT_MS,
  })
  const filename = safeFileName(result.filename, `product-${id.slice(0, 8)}.csv`)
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
