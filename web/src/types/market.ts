/**
 * Phase 8 数据产品集市 API 契约类型，字段以 docs/architecture/phase-8.md 为准。
 * 基础路径 /api/v1/market；分页 {items,total,page,size}；错误体 {error,message}。
 *
 * 产品视图中的“版本信息/允许字段”由后端实现固定：下面 ProductView / ProductVersionView /
 * MarketFieldView 对常见命名做了可选兼容，页面统一经 utils/market.ts 归一化为 MarketProduct 后使用。
 */

import type { AnalyticsFilter, AnalyticsSort, QueryResultView } from '@/types/analytics'

/* ---------------- 枚举 ---------------- */

export type ProductStatus = 'DRAFT' | 'PENDING_REVIEW' | 'PUBLISHED' | 'OFFLINE'
export type ProductDeliveryMode = 'API' | 'FILE'
export type ProductReviewDecision = 'APPROVE' | 'REJECT'
export type ApplicationStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'CANCELLED'
export type GrantStatus = 'ACTIVE' | 'REVOKED' | 'EXPIRED'

/* ---------------- 产品原始视图 ---------------- */

/** 产品允许字段元数据（字段名以后端实现为准，前端做兼容归一化）。 */
export interface MarketFieldView {
  fieldId?: string | null
  id?: string | null
  name?: string | null
  fieldName?: string | null
  dataType?: string | null
  sourceColumnName?: string | null
  sourceColumnId?: string | null
  description?: string | null
  /** 当前用户对字段启用 MASK 时为 true（目录 QUERY 或 EXPORT 视图按对应 action 计算）。 */
  masked?: boolean | null
  /** MASK 类型（NULL / PARTIAL 等），目录接口按当前用户对应 action（QUERY / EXPORT）计算。 */
  maskType?: string | null
  [key: string]: unknown
}

/** 不可变版本快照（后端可能内嵌在 ProductView 中）。 */
export interface ProductVersionView {
  id?: string | null
  versionNo?: number | null
  version?: number | null
  status?: string | null
  datasetId?: string | null
  fieldIds?: string[] | string | null
  deliveryMode?: string | null
  submittedBy?: string | null
  submittedAt?: string | null
  reviewedBy?: string | null
  reviewedAt?: string | null
  reviewComment?: string | null
  createdAt?: string | null
  allowedFields?: MarketFieldView[] | null
  fields?: MarketFieldView[] | null
  [key: string]: unknown
}

/**
 * 产品视图：目录列表/详情与管理列表/详情共用。
 * 必含 id、code、name、description、category、tags、datasetId、fieldIds、deliveryMode、status、
 * pendingVersionId、publishedVersionId、createdBy、updatedBy、createdAt、updatedAt；
 * 版本信息/允许字段按后端实现固定，前端归一化层兼容多种命名。
 */
export interface ProductView {
  id: string
  code: string
  name: string
  description?: string | null
  category?: string | null
  tags?: string[] | string | null
  datasetId?: string | null
  datasetCode?: string | null
  datasetName?: string | null
  fieldIds?: string[] | string | null
  deliveryMode?: string | null
  status?: string | null
  pendingVersionId?: string | null
  publishedVersionId?: string | null
  createdBy?: string | null
  updatedBy?: string | null
  createdAt?: string | null
  updatedAt?: string | null
  versionNo?: number | null
  latestVersionNo?: number | null
  latestVersionStatus?: string | null
  publishedVersionNo?: number | null
  currentVersion?: ProductVersionView | null
  pendingVersion?: ProductVersionView | null
  publishedVersion?: ProductVersionView | null
  latestVersion?: ProductVersionView | null
  versions?: ProductVersionView[] | null
  allowedFields?: MarketFieldView[] | null
  /**
   * 目录列表/详情：按当前用户 EXPORT action 过滤/标记的允许字段（FILE 导出字段视图）。
   * 管理接口不返回；旧版后端可能缺失，前端回退 allowedFields 并提示。
   */
  exportAllowedFields?: MarketFieldView[] | null
  fields?: MarketFieldView[] | null
  reviewComment?: string | null
  [key: string]: unknown
}

export type ProductCatalogView = ProductView
export type ProductCatalogDetailView = ProductView
export type ProductDetailView = ProductView

export interface ProductCreatePayload {
  code: string
  name: string
  description?: string
  category?: string
  /** 标签数组：最多 16 个、每个不超过 64 个字符。 */
  tags?: string[]
  datasetId: string
  fieldIds: string[]
  deliveryMode: ProductDeliveryMode
}

export interface ProductUpdatePayload {
  name: string
  description?: string
  category?: string
  tags?: string[]
  datasetId: string
  fieldIds: string[]
  deliveryMode: ProductDeliveryMode
}

export interface ProductReviewPayload {
  decision: ProductReviewDecision
  comment?: string
}

/* ---------------- 归一化后的产品展示模型 ---------------- */

export interface MarketField {
  fieldId: string
  name: string
  dataType: string | null
  sourceColumnName: string | null
  description: string | null
  masked: boolean
  maskType: string | null
}

export interface MarketVersion {
  id: string | null
  versionNo: number | null
  status: string | null
  datasetId: string | null
  fieldIds: string[]
  deliveryMode: string | null
  submittedBy: string | null
  submittedAt: string | null
  reviewedBy: string | null
  reviewedAt: string | null
  reviewComment: string | null
  createdAt: string | null
  fields: MarketField[]
}

export interface MarketProduct {
  id: string
  code: string
  name: string
  description: string | null
  category: string | null
  tags: string[]
  datasetId: string
  datasetCode: string | null
  datasetName: string | null
  fieldIds: string[]
  fieldCount: number | null
  deliveryMode: string
  status: string
  pendingVersionId: string | null
  publishedVersionId: string | null
  createdBy: string | null
  updatedBy: string | null
  createdAt: string | null
  updatedAt: string | null
  /** 目录接口为已上架版本号；管理接口回退到 latestVersionNo。 */
  versionNo: number | null
  latestVersionNo: number | null
  latestVersionStatus: string | null
  publishedVersionNo: number | null
  pendingVersion: MarketVersion | null
  publishedVersion: MarketVersion | null
  versions: MarketVersion[]
  allowedFields: MarketField[]
  /** 后端是否返回了显式的允许字段列表（即使为空数组也视为已过滤）。 */
  allowedFieldsProvided: boolean
  /**
   * 按当前用户 EXPORT 数据权限过滤/标记的字段（FILE 导出字段视图）。
   * 后端未返回时为空数组，配合 exportAllowedFieldsProvided=false，由导出逻辑回退 allowedFields。
   */
  exportAllowedFields: MarketField[]
  /** 后端是否返回显式的 EXPORT 字段视图（即使为空数组也视为已过滤）；false 表示需回退 allowedFields 并提示。 */
  exportAllowedFieldsProvided: boolean
  reviewComment: string | null
}

/* ---------------- 申请 ---------------- */

export interface ApplicationView {
  id: string
  productId: string
  productCode: string | null
  productName: string | null
  productStatus?: string | null
  applicant: string | null
  purpose: string | null
  requestedExpiresAt: string | null
  status: ApplicationStatus | string
  reviewer: string | null
  reviewComment: string | null
  reviewedAt: string | null
  createdAt: string | null
  updatedAt: string | null
  grantId: string | null
}

export interface ApplicationCreatePayload {
  productId: string
  purpose: string
  requestedExpiresAt?: string
}

export interface ApplicationApprovePayload {
  comment?: string
  expiresAt?: string
}

export interface ApplicationRejectPayload {
  comment?: string
}

/* ---------------- 授权 ---------------- */

export interface GrantView {
  id: string
  productId: string
  productCode: string | null
  productName: string | null
  applicationId: string
  subjectType: string
  subjectId: string
  status: GrantStatus | string
  startsAt: string | null
  expiresAt: string | null
  grantedBy: string | null
  revokedBy: string | null
  revokedAt: string | null
  createdAt: string | null
}

/* ---------------- 交付 ---------------- */

/** POST /products/{id}/query 请求体；fields/filters/sort 只能使用产品版本的允许字段。 */
export interface ProductDeliveryRequest {
  fields?: string[]
  filters?: AnalyticsFilter[]
  sort?: AnalyticsSort[]
  page?: number
  size?: number
}

/** POST /products/{id}/export 请求体（page/size 忽略）。 */
export type ProductExportRequest = Omit<ProductDeliveryRequest, 'page' | 'size'>

/** 交付查询响应沿用 analytics 的 QueryPageResult {columns,rows,page,size,truncated}。 */
export type ProductQueryResultView = QueryResultView

export interface MarketCsvDownloadResult {
  filename: string
  size: number
  /** 引擎导出上限（响应头 X-Export-Max-Rows）；仅用于提示，不参与成功判定。 */
  maxRows: number | null
}
