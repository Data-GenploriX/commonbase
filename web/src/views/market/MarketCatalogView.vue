<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import {
  ArrowLeft,
  ArrowRight,
  Download,
  Key,
  Refresh,
  Search,
  Tickets,
  View,
} from '@element-plus/icons-vue'

import {
  createApplication,
  exportProductCsv,
  getCatalogProduct,
  listCatalog,
  queryProduct,
} from '@/api/market'
import { HttpError } from '@/api/http'
import FilterEditor from '@/components/FilterEditor.vue'
import { useAuth } from '@/stores/auth'
import type {
  AnalyticsFilter,
  AnalyticsSort,
  FilterFieldOption,
  QueryResultView,
} from '@/types/analytics'
import type {
  ApplicationCreatePayload,
  MarketField,
  MarketProduct,
  ProductDeliveryRequest,
  ProductExportRequest,
} from '@/types/market'
import {
  buildApiFilters,
  buildTableRows,
  formatCellValue,
  normalizeQueryResult,
  SORT_DIRECTION_OPTIONS,
  validateFilterRows,
} from '@/utils/analytics'
import { errorText } from '@/utils/feedback'
import { formatDateTime } from '@/utils/format'
import {
  compareQueryExportFields,
  deliveryModeLabel,
  deliveryModeTag,
  exportFieldsFallback,
  isApiDeliveryMode,
  isFileDeliveryMode,
  marketFieldLabel,
  marketFieldNameList,
  mergeCategoryOptions,
  normalizeMarketProduct,
  productExportFields,
  productStatusLabel,
  toIsoDateTime,
  validateFutureDateTime,
} from '@/utils/market'

const auth = useAuth()
const router = useRouter()

const canReadCatalog = computed(() => auth.hasPermission('market:product:read'))
const canApply = computed(() => auth.hasPermission('market:request:create'))
const canQuery = computed(() => auth.hasPermission('market:delivery:query'))
const canExport = computed(() => auth.hasPermission('market:delivery:export'))
/** “我的申请/我的授权”入口按对应页面菜单权限展示。 */
const canOpenApplications = computed(() => auth.hasPermission('menu:market:applications'))
const canOpenGrants = computed(() => auth.hasPermission('menu:market:grants'))

function goApplications(): void {
  if (canOpenApplications.value) {
    void router.push({ name: 'market-applications' })
  }
}

function goGrants(): void {
  if (canOpenGrants.value) {
    void router.push({ name: 'market-grants' })
  }
}

/**
 * 目录/交付 409：上架版本的字段绑定快照与当前数据集不一致、版本快照失效或数据集不可查询。
 * 后端会把这类产品从目录列表与 total 中排除，详情/交付返回 409；前端必须明确提示重新发布，不能按 404 处理。
 */
const CATALOG_BINDING_CONFLICT_TITLE = '产品版本与数据集映射不一致，需发布方重新发布'
const CATALOG_BINDING_CONFLICT_DETAIL =
  '当前上架版本的字段绑定快照与当前数据集不一致、版本快照缺失/失效，或数据集当前不可查询；该产品暂不可查看或交付。需发布方重新下架、编辑并提交审核发布后恢复。'

/** 将交付 409 的服务端消息归类为用户可执行的提示（映射失效 / 交付方式 / 数据集 / 其他冲突）。 */
function describeDeliveryConflict(rawMessage: string): { title: string; hint: string } {
  const message = (rawMessage || '').toLowerCase()
  if (
    message.includes('delivery mode') ||
    message.includes('use the query endpoint') ||
    message.includes('use the export endpoint')
  ) {
    return {
      title: '交付方式不匹配（409）',
      hint: 'API 产品只能在线查询，FILE 产品只能导出 CSV；请使用与产品交付方式匹配的入口。',
    }
  }
  if (
    message.includes('binding') ||
    message.includes('snapshot') ||
    message.includes('catalog entry is unavailable') ||
    message.includes('resubmit') ||
    message.includes('republish') ||
    message.includes('published version') ||
    message.includes('allowed fields') ||
    message.includes('references a field') ||
    message.includes('no longer belongs')
  ) {
    return {
      title: CATALOG_BINDING_CONFLICT_TITLE,
      hint: '当前上架版本的字段绑定快照与当前数据集不一致（字段被删除/改名/换列/改类型，或旧版本缺少快照），或版本状态异常；需发布方重新下架、编辑并提交审核发布后恢复。',
    }
  }
  if (message.includes('dataset')) {
    return {
      title: '产品数据集当前不可用（409）',
      hint: '产品绑定/版本关联的数据集不存在、已停用或不可查询；需发布方或管理员恢复数据集，必要时重新下架、编辑并提交审核发布产品。',
    }
  }
  return {
    title: '交付冲突（409）',
    hint: '交付请求与当前产品/数据集状态冲突：可能为产品版本与数据集映射不一致（需发布方重新下架、编辑并提交审核发布）、数据集不可查询或交付方式不匹配；请刷新目录后重试或联系发布方。',
  }
}

/* ---------------- 已上架产品目录 ---------------- */

const keyword = ref('')
const category = ref('')
const categoryOptions = ref<string[]>([])
const page = ref(1)
const size = ref(12)
const total = ref(0)
const items = ref<MarketProduct[]>([])
const loading = ref(false)
const loadError = ref('')
let listSeq = 0

const applyNotice = ref('')

async function loadCatalog(): Promise<void> {
  if (!canReadCatalog.value) {
    return
  }
  const seq = ++listSeq
  loading.value = true
  loadError.value = ''
  try {
    const result = await listCatalog({
      keyword: keyword.value.trim() || undefined,
      category: category.value.trim() || undefined,
      page: page.value,
      size: size.value,
    })
    if (seq !== listSeq) {
      return
    }
    const normalized = (Array.isArray(result.items) ? result.items : []).map((item) =>
      normalizeMarketProduct(item),
    )
    items.value = normalized
    total.value = typeof result.total === 'number' ? result.total : normalized.length
    if (typeof result.page === 'number' && result.page > 0) {
      page.value = result.page
    }
    if (typeof result.size === 'number' && result.size > 0) {
      size.value = result.size
    }
    categoryOptions.value = mergeCategoryOptions(categoryOptions.value, normalized)
  } catch (error) {
    if (seq !== listSeq) {
      return
    }
    items.value = []
    total.value = 0
    loadError.value = errorText(error, '加载数据产品目录失败')
  } finally {
    if (seq === listSeq) {
      loading.value = false
    }
  }
}

function handleSearch(): void {
  page.value = 1
  void loadCatalog()
}

function handleReset(): void {
  keyword.value = ''
  category.value = ''
  page.value = 1
  void loadCatalog()
}

function handleSizeChange(): void {
  page.value = 1
  void loadCatalog()
}

function handleCurrentChange(): void {
  void loadCatalog()
}

/* ---------------- 产品详情 ---------------- */

const detailVisible = ref(false)
const detailLoading = ref(false)
const detailError = ref('')
/** 详情 409：版本绑定失效需重新发布（不是产品被删除/下架）。 */
const detailConflict = ref(false)
const detail = ref<MarketProduct | null>(null)
let detailSeq = 0

async function openDetail(raw: MarketProduct | null | undefined): Promise<void> {
  if (!raw || !raw.id) {
    return
  }
  const id = raw.id
  const seq = ++detailSeq
  detailVisible.value = true
  detail.value = null
  detailError.value = ''
  detailConflict.value = false
  detailLoading.value = true
  try {
    const response = await getCatalogProduct(id)
    if (seq !== detailSeq) {
      return
    }
    detail.value = normalizeMarketProduct(response)
  } catch (error) {
    if (seq !== detailSeq) {
      return
    }
    if (error instanceof HttpError && error.status === 409) {
      detailConflict.value = true
      detailError.value = error.message || '上架版本字段绑定不可用（409）'
      // 409 表示版本与数据集映射不一致/快照失效：保留弹窗明确提示，不按 404 关闭；刷新目录（后端已排除该产品）。
      void loadCatalog()
      return
    }
    detailConflict.value = false
    detailError.value = errorText(error, '加载产品详情失败')
    if (error instanceof HttpError && error.status === 404) {
      ElMessage.warning('产品已下架或不存在，已刷新产品目录')
      detailVisible.value = false
      void loadCatalog()
    }
  } finally {
    if (seq === detailSeq) {
      detailLoading.value = false
    }
  }
}

function handleDetailClosed(): void {
  detailSeq += 1
  detailLoading.value = false
  detail.value = null
  detailError.value = ''
  detailConflict.value = false
}

/* ---------------- 目录详情：QUERY / EXPORT 字段视图 ---------------- */

const detailIsFile = computed(() =>
  detail.value ? isFileDeliveryMode(detail.value.deliveryMode) : false,
)
const detailExportFallback = computed(() =>
  detail.value ? exportFieldsFallback(detail.value) : false,
)
const detailExportFieldCount = computed(() =>
  detail.value ? productExportFields(detail.value).length : 0,
)
const detailDiffText = computed(() => {
  const product = detail.value
  if (!product || !detailIsFile.value || !product.exportAllowedFieldsProvided) {
    return ''
  }
  const diff = compareQueryExportFields(product)
  if (!diff.differs) {
    return ''
  }
  const parts: string[] = [
    `QUERY 视图 ${product.allowedFields.length} 个 / EXPORT 视图 ${product.exportAllowedFields.length} 个`,
  ]
  if (diff.onlyQuery.length > 0) {
    parts.push(`仅 QUERY 可见：${marketFieldNameList(diff.onlyQuery)}`)
  }
  if (diff.onlyExport.length > 0) {
    parts.push(`仅 EXPORT 可见：${marketFieldNameList(diff.onlyExport)}`)
  }
  if (diff.maskDiff) {
    parts.push('MASK 标记不同，导出以 EXPORT 视图为准')
  }
  return parts.join('；')
})

interface DetailFieldView {
  key: string
  title: string
  fields: MarketField[]
  emptyText: string
  hint: string
}

const detailFieldViews = computed<DetailFieldView[]>(() => {
  const product = detail.value
  if (!product) {
    return []
  }
  const fileMode = isFileDeliveryMode(product.deliveryMode)
  const fallback = fileMode && exportFieldsFallback(product)
  const views: DetailFieldView[] = [
    {
      key: 'query',
      title: '允许字段 · QUERY 视图',
      fields: product.allowedFields,
      emptyText: fallback
        ? '当前账号没有 QUERY 可见的允许字段，且后端未返回 exportAllowedFields；无法作为导出回退字段，无法导出 CSV。'
        : '当前账号没有 QUERY 可见的允许字段（可能被数据权限 DENY，或产品配置为空）；API 在线查询会被拒绝。',
      hint: '来自已上架版本快照，按当前账号 QUERY 数据权限过滤/标记；API 在线查询与交付时 DENY/MASK 仍由后端强制生效。',
    },
  ]
  // 后端返回真实 EXPORT 字段视图时才展示第二张表；回退场景由上方警示与 QUERY 表说明。
  if (fileMode && product.exportAllowedFieldsProvided) {
    views.push({
      key: 'export',
      title: '导出字段 · EXPORT 视图',
      fields: product.exportAllowedFields,
      emptyText:
        '当前账号没有 EXPORT 可见的导出字段（EXPORT 数据权限 DENY 或产品未配置字段）；无法导出 CSV，QUERY 视图字段不能用于导出。',
      hint: '按当前账号 EXPORT 数据权限过滤/标记；FILE 导出仅能选择该视图字段，交付时仍由后端强制校验。',
    })
  }
  return views
})

/* ---------------- 申请使用 ---------------- */

const applyVisible = ref(false)
const applySaving = ref(false)
const applyError = ref('')
const applyTarget = ref<MarketProduct | null>(null)
const applyFormRef = ref<FormInstance>()
const applyForm = reactive<{
  purpose: string
  requestedExpiresAt: Date | null
}>({
  purpose: '',
  requestedExpiresAt: null,
})

const applyRules: FormRules = {
  purpose: [
    { required: true, message: '请填写申请用途', trigger: 'blur' },
    { max: 1024, message: '申请用途不超过 1024 个字符', trigger: 'blur' },
  ],
}

function disablePastDate(date: Date): boolean {
  const today = new Date()
  today.setHours(0, 0, 0, 0)
  return date.getTime() < today.getTime()
}

function openApply(raw: MarketProduct | null | undefined): void {
  if (!raw || !canApply.value) {
    return
  }
  applyTarget.value = raw
  applyForm.purpose = ''
  applyForm.requestedExpiresAt = null
  applyError.value = ''
  applySaving.value = false
  applyVisible.value = true
  void nextTick(() => applyFormRef.value?.clearValidate())
}

async function submitApply(): Promise<void> {
  const instance = applyFormRef.value
  const target = applyTarget.value
  if (!instance || !target || applySaving.value) {
    return
  }
  const valid = await instance.validate().catch(() => false)
  if (!valid) {
    return
  }
  const purpose = applyForm.purpose.trim()
  if (!purpose) {
    applyError.value = '请填写申请用途'
    return
  }
  const expiryError = validateFutureDateTime(applyForm.requestedExpiresAt, '期望到期时间')
  if (expiryError) {
    applyError.value = expiryError
    return
  }
  const payload: ApplicationCreatePayload = { productId: target.id, purpose }
  const iso = toIsoDateTime(applyForm.requestedExpiresAt)
  if (iso) {
    payload.requestedExpiresAt = iso
  }
  applySaving.value = true
  applyError.value = ''
  try {
    await createApplication(payload)
    ElMessage.success('申请已提交，等待审批')
    applyNotice.value = `已提交「${target.name}」的使用申请，等待审批；审批通过并生成有效授权后即可交付。`
    applyVisible.value = false
  } catch (error) {
    const message = errorText(error, '提交申请失败')
    if (error instanceof HttpError && error.status === 409) {
      const lower = message.toLowerCase()
      const duplicatePending =
        lower.includes('pending application') || lower.includes('already exists')
      applyError.value = duplicatePending
        ? `${message}（已有待审批申请，请先查看“我的申请”）`
        : `${message}（产品可能已下架或暂不可申请；已刷新产品目录）`
      if (!duplicatePending) {
        // 非重复申请：产品状态可能已变化（例如刚下架），刷新目录但保留弹窗显示原因。
        void loadCatalog()
      }
    } else {
      applyError.value = message
    }
    if (error instanceof HttpError && error.status === 404) {
      applyVisible.value = false
      void loadCatalog()
    }
  } finally {
    applySaving.value = false
  }
}

/* ---------------- 交付：API 查询 / FILE 导出 ---------------- */

const deliveryVisible = ref(false)
const deliveryLoading = ref(false)
const deliveryLoadError = ref('')
/** 交付前加载目录详情返回 409：版本绑定失效，需重新发布（不是产品不存在）。 */
const deliveryLoadConflict = ref(false)
const deliveryProductId = ref('')
const deliveryName = ref('')
const deliveryProduct = ref<MarketProduct | null>(null)
const deliveryFields = ref<string[]>([])
const deliveryFilters = ref<AnalyticsFilter[]>([])
const deliverySort = ref<AnalyticsSort[]>([])
const deliveryPage = ref(1)
const deliverySize = ref(50)
const deliveryQuerying = ref(false)
const deliveryExporting = ref(false)
const deliveryResult = ref<QueryResultView | null>(null)
const deliveryActionError = ref('')
const deliveryForbidden = ref(false)
/** 交付查询/导出返回 409：冲突原因（映射失效/交付方式/数据集/其他）。 */
const deliveryConflict = ref(false)
const deliveryConflictTitle = ref('')
const deliveryConflictHint = ref('')
const deliveryNotice = ref('')
const exportMaxRows = ref<number | null>(null)
const deliveryPageSizes = [20, 50, 100, 200]
let deliverySeq = 0
let deliveryQuerySeq = 0

const deliveryTitle = computed(() =>
  deliveryName.value ? `产品交付 · ${deliveryName.value}` : '产品交付',
)
const deliveryIsApi = computed(() => isApiDeliveryMode(deliveryProduct.value?.deliveryMode))
const deliveryIsFile = computed(() => isFileDeliveryMode(deliveryProduct.value?.deliveryMode))
const deliveryBusy = computed(() => deliveryQuerying.value || deliveryExporting.value)
const hasDeliveryResult = computed(() => deliveryResult.value !== null)
/**
 * 当前交付使用的字段视图：API 用 QUERY allowedFields；
 * FILE 用 EXPORT exportAllowedFields（后端未返回时回退 allowedFields，由下方提示说明）。
 */
const deliverySelectableFields = computed<MarketField[]>(() => {
  const product = deliveryProduct.value
  if (!product) {
    return []
  }
  return deliveryIsFile.value ? productExportFields(product) : product.allowedFields
})
/** FILE 且后端未返回 exportAllowedFields：导出字段回退 QUERY 视图，需在界面提示。 */
const deliveryExportFallback = computed(() => {
  const product = deliveryProduct.value
  return deliveryIsFile.value && !!product && exportFieldsFallback(product)
})
const deliveryFieldSourceLabel = computed(() => {
  if (deliveryIsFile.value) {
    return deliveryExportFallback.value ? 'QUERY 回退视图（缺少 EXPORT 视图）' : 'EXPORT 字段视图'
  }
  return 'QUERY 字段视图'
})
const deliveryFieldAlertType = computed<'info' | 'warning'>(() =>
  deliveryExportFallback.value ? 'warning' : 'info',
)
const deliveryFieldAlertTitle = computed(() => {
  if (deliveryIsFile.value) {
    return deliveryExportFallback.value
      ? '后端未返回 exportAllowedFields：导出字段回退 QUERY 视图'
      : 'FILE 导出按 EXPORT 数据权限评估'
  }
  return 'API 在线查询按 QUERY 数据权限评估'
})
const deliveryFieldHint = computed(() => {
  const product = deliveryProduct.value
  if (!product) {
    return ''
  }
  if (!deliveryIsFile.value) {
    return '仅允许选择产品版本的允许字段；字段元数据按当前账号 QUERY 数据权限过滤/标记，交付时 DENY/MASK 仍由后端强制生效。'
  }
  if (deliveryExportFallback.value) {
    return '后端尚未返回 exportAllowedFields：FILE 导出字段已回退为 allowedFields（QUERY 字段视图）。导出仍由后端按 EXPORT 数据权限裁决；若字段被 EXPORT 拒绝会返回 403。'
  }
  const diff = compareQueryExportFields(product)
  const queryCount = product.allowedFields.length
  const exportCount = product.exportAllowedFields.length
  const base = `FILE 导出按 EXPORT 数据权限评估：QUERY 视图 ${queryCount} 个字段，EXPORT 视图 ${exportCount} 个字段；导出仅可使用 EXPORT 视图字段。`
  if (!diff.differs) {
    return `${base}当前两视图的字段与 MASK 标记一致。`
  }
  const parts: string[] = [base]
  if (diff.onlyQuery.length > 0) {
    parts.push(`仅 QUERY 可见：${marketFieldNameList(diff.onlyQuery)}。`)
  }
  if (diff.onlyExport.length > 0) {
    parts.push(`仅 EXPORT 可见：${marketFieldNameList(diff.onlyExport)}。`)
  }
  if (diff.maskDiff) {
    parts.push('两视图的 MASK 标记不同，导出以 EXPORT 视图为准。')
  }
  return parts.join('')
})
const deliveryEmptyMessage = computed(() => {
  if (!deliveryProduct.value) {
    return ''
  }
  if (deliveryIsFile.value) {
    if (deliveryExportFallback.value) {
      return '当前账号没有可见的允许字段（QUERY 视图），且后端尚未返回 exportAllowedFields（EXPORT 字段视图）；无法选择导出字段，无法导出 CSV。'
    }
    return '当前账号没有 EXPORT 可见的导出字段（EXPORT 数据权限 DENY 或产品未配置字段）；QUERY 视图字段不能用于导出，无法导出 CSV。'
  }
  return '当前账号没有 QUERY 可见的允许字段（数据权限 DENY 或产品未配置字段），无法在线查询。'
})
const deliveryFieldOptions = computed<FilterFieldOption[]>(() =>
  deliverySelectableFields.value.map((field) => ({
    value: field.fieldId,
    label: marketFieldLabel(field),
    dataType: field.dataType,
  })),
)
const deliveryColumns = computed(() =>
  (deliveryResult.value?.columns ?? []).map((column, index) => ({
    ...column,
    prop: `c${index}`,
  })),
)
const deliveryRows = computed(() => buildTableRows(deliveryResult.value?.rows ?? []))
const canGoNextDelivery = computed(
  () =>
    hasDeliveryResult.value &&
    deliveryResult.value?.truncated === true &&
    (deliveryResult.value?.rows?.length ?? 0) > 0 &&
    !deliveryQuerying.value,
)
const deliveryExportHint = computed(() => {
  const limit = exportMaxRows.value
  if (limit !== null) {
    return `CSV 最多导出 ${limit} 行，超出请缩小筛选范围（超出上限的行不会进入 CSV）`
  }
  return 'CSV 导出上限以响应头 X-Export-Max-Rows 为准（默认 1000 行）；超出部分不会进入 CSV，请缩小筛选范围'
})

function resetDeliveryState(): void {
  deliveryFields.value = []
  deliveryFilters.value = []
  deliverySort.value = []
  deliveryPage.value = 1
  deliverySize.value = 50
  deliveryResult.value = null
  deliveryActionError.value = ''
  deliveryForbidden.value = false
  deliveryConflict.value = false
  deliveryConflictTitle.value = ''
  deliveryConflictHint.value = ''
  deliveryNotice.value = ''
  exportMaxRows.value = null
  deliveryLoadConflict.value = false
}

async function openDelivery(raw: MarketProduct | null | undefined): Promise<void> {
  if (!raw || !raw.id) {
    return
  }
  if (isApiDeliveryMode(raw.deliveryMode) && !canQuery.value) {
    ElMessage.warning('当前账号缺少 market:delivery:query 权限，无法在线查询')
    return
  }
  if (isFileDeliveryMode(raw.deliveryMode) && !canExport.value) {
    ElMessage.warning('当前账号缺少 market:delivery:export 权限，无法导出 CSV')
    return
  }
  if (!isApiDeliveryMode(raw.deliveryMode) && !isFileDeliveryMode(raw.deliveryMode)) {
    ElMessage.warning('产品交付方式未知，无法发起交付')
    return
  }
  deliverySeq += 1
  deliveryQuerySeq += 1
  const seq = deliverySeq
  deliveryVisible.value = true
  deliveryProductId.value = raw.id
  deliveryName.value = raw.name
  deliveryProduct.value = null
  deliveryLoadError.value = ''
  deliveryLoadConflict.value = false
  deliveryLoading.value = true
  resetDeliveryState()
  try {
    // 以最新目录详情为准：allowedFields 按当前用户 QUERY、exportAllowedFields 按 EXPORT 权限过滤/标记。
    const response = await getCatalogProduct(raw.id)
    if (seq !== deliverySeq) {
      return
    }
    const product = normalizeMarketProduct(response)
    deliveryProduct.value = product
    deliveryName.value = product.name || raw.name
    const selectable = isFileDeliveryMode(product.deliveryMode)
      ? productExportFields(product)
      : product.allowedFields
    deliveryFields.value = selectable.map((field) => field.fieldId)
  } catch (error) {
    if (seq !== deliverySeq) {
      return
    }
    if (error instanceof HttpError && error.status === 409) {
      deliveryLoadConflict.value = true
      deliveryLoadError.value = error.message || '上架版本字段绑定不可用（409）'
      // 版本绑定失效：保留交付弹窗并明确提示重新发布，不按 404 处理；刷新目录（后端已排除该产品）。
      void loadCatalog()
      return
    }
    deliveryLoadConflict.value = false
    deliveryLoadError.value = errorText(error, '加载产品交付信息失败')
    if (error instanceof HttpError && error.status === 404) {
      ElMessage.warning('产品已下架或不存在，已刷新产品目录')
      void loadCatalog()
    }
  } finally {
    if (seq === deliverySeq) {
      deliveryLoading.value = false
    }
  }
}

function handleDeliveryClosed(): void {
  deliverySeq += 1
  deliveryQuerySeq += 1
  deliveryLoading.value = false
  deliveryQuerying.value = false
  deliveryExporting.value = false
  deliveryProduct.value = null
  deliveryResult.value = null
  deliveryActionError.value = ''
  deliveryForbidden.value = false
  deliveryConflict.value = false
  deliveryConflictTitle.value = ''
  deliveryConflictHint.value = ''
  deliveryNotice.value = ''
  deliveryLoadError.value = ''
  deliveryLoadConflict.value = false
}

/**
 * 构造交付请求的字段/筛选/排序片段；返回 null 表示前端校验失败。
 * - API 查询使用 QUERY allowedFields；FILE 导出使用 EXPORT exportAllowedFields（缺失时回退 allowedFields）。
 * - 字段选项/默认值/校验都限定在当前视图内；fields 必须显式非空，前端不省略 fields、不伪造字段。
 * - 视图为空时由调用方先给出明确提示并禁用交付按钮，不发起请求。
 */
function buildDeliveryParts(isExport: boolean): {
  fields: string[]
  filters: AnalyticsFilter[]
  sort: AnalyticsSort[]
} | null {
  const product = deliveryProduct.value
  if (!product) {
    ElMessage.warning('产品交付信息尚未加载')
    return null
  }
  const useExportView = isExport && isFileDeliveryMode(product.deliveryMode)
  const selectable = useExportView ? productExportFields(product) : product.allowedFields
  const allowedIds = new Set(selectable.map((field) => field.fieldId))
  const selected = deliveryFields.value.filter((fieldId) => allowedIds.has(fieldId))
  if (selected.length === 0) {
    ElMessage.error(
      isExport
        ? '请至少选择一个导出字段（EXPORT 视图）；没有可导出字段时无法导出'
        : '请至少选择一个查询字段（QUERY 视图）',
    )
    return null
  }
  const filterError = validateFilterRows(deliveryFilters.value)
  if (filterError) {
    ElMessage.error(filterError)
    return null
  }
  const typeSources = selectable.map((field) => ({
    id: field.fieldId,
    dataType: field.dataType,
  }))
  const filters = buildApiFilters(deliveryFilters.value, typeSources).filter((filter) =>
    allowedIds.has(filter.fieldId),
  )
  const seenSort = new Set<string>()
  const sort: AnalyticsSort[] = []
  for (const item of deliverySort.value) {
    if (!item || !item.fieldId || !allowedIds.has(item.fieldId) || seenSort.has(item.fieldId)) {
      continue
    }
    seenSort.add(item.fieldId)
    sort.push({ fieldId: item.fieldId, direction: item.direction === 'DESC' ? 'DESC' : 'ASC' })
  }
  return {
    fields: selected,
    filters,
    sort,
  }
}

function handleDeliveryError(error: unknown, fallback: string): void {
  deliveryResult.value = null
  deliveryForbidden.value = false
  deliveryConflict.value = false
  deliveryConflictTitle.value = ''
  deliveryConflictHint.value = ''
  if (error instanceof HttpError && error.status === 403) {
    deliveryForbidden.value = true
    deliveryActionError.value = error.message || '当前账号没有该产品的有效授权，或产品/字段不可交付'
  } else if (error instanceof HttpError && error.status === 409) {
    const message = error.message || '交付冲突（409）'
    const conflict = describeDeliveryConflict(message)
    deliveryConflict.value = true
    deliveryConflictTitle.value = conflict.title
    deliveryConflictHint.value = conflict.hint
    deliveryActionError.value = message
  } else {
    deliveryActionError.value = errorText(error, fallback)
  }
  if (
    error instanceof HttpError &&
    (error.status === 404 || error.status === 403 || error.status === 409)
  ) {
    // 产品可能刚被下架/删除、授权状态已变化，或版本绑定失效被移出目录：刷新目录列表，但不关闭弹窗以便用户看到原因。
    void loadCatalog()
  }
}

async function submitDeliveryQuery(targetPage = 1): Promise<void> {
  const product = deliveryProduct.value
  if (!product || deliveryQuerying.value || deliveryExporting.value) {
    return
  }
  if (!canQuery.value || !deliveryIsApi.value) {
    ElMessage.warning('当前产品不支持在线查询，或当前账号缺少 market:delivery:query 权限')
    return
  }
  if (product.allowedFields.length === 0) {
    ElMessage.error('当前账号没有 QUERY 可见的允许字段，无法在线查询')
    return
  }
  const parts = buildDeliveryParts(false)
  if (!parts) {
    return
  }
  const productId = deliveryProductId.value
  const seq = ++deliveryQuerySeq
  deliveryQuerying.value = true
  deliveryActionError.value = ''
  deliveryForbidden.value = false
  deliveryConflict.value = false
  deliveryConflictTitle.value = ''
  deliveryConflictHint.value = ''
  deliveryNotice.value = ''
  try {
    const payload: ProductDeliveryRequest = {
      fields: parts.fields,
      filters: parts.filters,
      sort: parts.sort,
      page: targetPage,
      size: deliverySize.value,
    }
    const response = await queryProduct(productId, payload)
    if (seq !== deliveryQuerySeq) {
      return
    }
    const normalized = normalizeQueryResult(response)
    deliveryResult.value = normalized
    deliveryPage.value = normalized.page || targetPage
    if (normalized.size > 0) {
      deliverySize.value = normalized.size
    }
  } catch (error) {
    if (seq !== deliveryQuerySeq) {
      return
    }
    handleDeliveryError(error, '查询失败')
  } finally {
    if (seq === deliveryQuerySeq) {
      deliveryQuerying.value = false
    }
  }
}

function handleDeliveryQuery(): void {
  void submitDeliveryQuery(1)
}

function prevDeliveryPage(): void {
  if (deliveryPage.value <= 1 || deliveryBusy.value) {
    return
  }
  void submitDeliveryQuery(deliveryPage.value - 1)
}

function nextDeliveryPage(): void {
  if (!canGoNextDelivery.value) {
    return
  }
  void submitDeliveryQuery(deliveryPage.value + 1)
}

function handleDeliverySizeChange(): void {
  deliveryPage.value = 1
  if (hasDeliveryResult.value) {
    void submitDeliveryQuery(1)
  }
}

function addSort(): void {
  const first = deliverySelectableFields.value[0]
  if (!first || deliverySort.value.length >= 5) {
    return
  }
  deliverySort.value.push({ fieldId: first.fieldId, direction: 'ASC' })
}

function removeSort(index: number): void {
  deliverySort.value.splice(index, 1)
}

function setSortDirection(sort: AnalyticsSort, rawDirection: unknown): void {
  sort.direction = String(rawDirection) === 'DESC' ? 'DESC' : 'ASC'
}

function resetDeliveryConditions(): void {
  deliveryFields.value = deliverySelectableFields.value.map((field) => field.fieldId)
  deliveryFilters.value = []
  deliverySort.value = []
  deliveryPage.value = 1
  deliveryResult.value = null
  deliveryActionError.value = ''
  deliveryForbidden.value = false
  deliveryNotice.value = ''
  exportMaxRows.value = null
}

async function submitDeliveryExport(): Promise<void> {
  if (!deliveryProduct.value || deliveryExporting.value || deliveryQuerying.value) {
    return
  }
  if (!canExport.value || !deliveryIsFile.value) {
    ElMessage.warning('当前产品不支持文件导出，或当前账号缺少 market:delivery:export 权限')
    return
  }
  if (deliverySelectableFields.value.length === 0) {
    const message = deliveryExportFallback.value
      ? '当前账号没有可见的允许字段（QUERY 视图），且后端未返回 exportAllowedFields，无法选择导出字段'
      : '当前账号没有 EXPORT 可见的导出字段，无法导出 CSV'
    deliveryActionError.value = message
    ElMessage.error(message)
    return
  }
  const parts = buildDeliveryParts(true)
  if (!parts) {
    return
  }
  const payload: ProductExportRequest = { fields: parts.fields }
  if (parts.filters.length > 0) {
    payload.filters = parts.filters
  }
  if (parts.sort.length > 0) {
    payload.sort = parts.sort
  }
  const seq = ++deliveryQuerySeq
  deliveryExporting.value = true
  deliveryActionError.value = ''
  deliveryForbidden.value = false
  deliveryConflict.value = false
  deliveryConflictTitle.value = ''
  deliveryConflictHint.value = ''
  deliveryNotice.value = ''
  try {
    const downloaded = await exportProductCsv(deliveryProductId.value, payload)
    if (seq !== deliveryQuerySeq) {
      return
    }
    exportMaxRows.value = downloaded.maxRows
    const notice =
      downloaded.maxRows !== null
        ? `CSV 导出已开始：${downloaded.filename}（最多 ${downloaded.maxRows} 行，超出部分未导出）`
        : `CSV 导出已开始：${downloaded.filename}`
    deliveryNotice.value = notice
    ElMessage.success(notice)
  } catch (error) {
    if (seq !== deliveryQuerySeq) {
      return
    }
    handleDeliveryError(error, '导出 CSV 失败')
  } finally {
    if (seq === deliveryQuerySeq) {
      deliveryExporting.value = false
    }
  }
}

function applyFromDelivery(): void {
  const product = deliveryProduct.value
  if (!product || !canApply.value) {
    return
  }
  deliveryVisible.value = false
  openApply(product)
}

onMounted(() => {
  if (canReadCatalog.value) {
    void loadCatalog()
  }
})

// 刷新认证信息后若获得目录读取权限，自动加载产品目录。
watch(canReadCatalog, (allowed) => {
  if (allowed) {
    void loadCatalog()
  }
})
</script>

<template>
  <div class="page">
    <el-card shadow="never" class="page-card">
      <el-alert
        v-if="!canReadCatalog"
        title="缺少 market:product:read 权限"
        type="warning"
        :closable="false"
        show-icon
      />
      <p v-if="!canReadCatalog" class="no-permission-hint">
        当前账号没有查看数据产品目录的权限，页面不会请求目录数据。请联系管理员分配
        market:product:read 与 menu:market:catalog 权限，然后刷新认证信息或重新进入本页。
      </p>

      <template v-if="canReadCatalog">
        <div class="catalog-hero">
          <div>
            <h2 class="catalog-title">数据产品目录</h2>
            <p class="catalog-desc">
              浏览已上架的数据产品，查看允许字段与交付方式并提交使用申请；审批通过并获得有效授权后，可直接在线查询或导出 CSV。API 在线查询按 QUERY、FILE 导出按 EXPORT 数据权限评估字段视图；交付仍受列级数据权限约束（DENY 拒绝、MASK 脱敏）。
            </p>
          </div>
          <div class="hero-actions">
            <el-button v-if="canOpenApplications" :icon="Tickets" @click="goApplications">
              我的申请
            </el-button>
            <el-button v-if="canOpenGrants" :icon="Key" @click="goGrants">我的授权</el-button>
          </div>
        </div>

        <div class="page-toolbar">
          <div class="page-toolbar-left">
            <el-input
              v-model="keyword"
              placeholder="搜索产品名称或编码"
              clearable
              :prefix-icon="Search"
              class="page-search"
              @keyup.enter="handleSearch"
              @clear="handleSearch"
            />
            <el-select
              v-model="category"
              placeholder="全部分类"
              clearable
              filterable
              allow-create
              default-first-option
              class="filter-select"
              @change="handleSearch"
            >
              <el-option v-for="item in categoryOptions" :key="item" :label="item" :value="item" />
            </el-select>
            <el-button type="primary" :icon="Search" @click="handleSearch">查询</el-button>
            <el-button @click="handleReset">重置</el-button>
            <span class="muted-text">分类选项来自已加载产品，可输入自定义分类精确筛选</span>
          </div>
          <div class="page-toolbar-right">
            <el-button :icon="Refresh" :loading="loading" @click="loadCatalog">刷新</el-button>
          </div>
        </div>

        <el-alert
          v-if="applyNotice"
          type="success"
          show-icon
          class="load-alert"
          @close="applyNotice = ''"
        >
          <template #title>
            <span>{{ applyNotice }}</span>
            <el-button
              v-if="canOpenApplications"
              link
              type="primary"
              size="small"
              class="notice-link"
              @click="goApplications"
            >
              查看我的申请
            </el-button>
          </template>
        </el-alert>

        <el-alert
          v-if="loadError"
          :title="loadError"
          type="error"
          :closable="false"
          show-icon
          class="load-alert"
        />

        <div v-loading="loading" class="catalog-body">
          <div v-if="items.length > 0" class="catalog-grid">
            <el-card v-for="item in items" :key="item.id" shadow="hover" class="product-card">
              <div class="card-head">
                <div class="card-title-wrap">
                  <span class="product-name">{{ item.name }}</span>
                  <span class="code-text product-code">{{ item.code }}</span>
                </div>
                <el-tag size="small" effect="plain" :type="deliveryModeTag(item.deliveryMode)">
                  {{ deliveryModeLabel(item.deliveryMode) }}
                </el-tag>
              </div>
              <p class="card-desc">{{ item.description || '暂无产品说明' }}</p>
              <div class="card-tags">
                <el-tag v-if="item.category" size="small" effect="plain" type="info">
                  {{ item.category }}
                </el-tag>
                <el-tag v-for="tag in item.tags" :key="tag" size="small" effect="plain">
                  {{ tag }}
                </el-tag>
                <span v-if="!item.category && item.tags.length === 0" class="muted-text">未分类</span>
              </div>
              <div class="card-meta">
                <span v-if="isFileDeliveryMode(item.deliveryMode)">
                  EXPORT 导出字段 {{ productExportFields(item).length }} 个<template
                    v-if="exportFieldsFallback(item)"
                  >（回退 QUERY 视图）</template>
                  · QUERY 查询字段 {{ item.allowedFields.length }} 个
                </span>
                <span v-else>QUERY 允许字段 {{ item.allowedFields.length }} 个</span>
                <span v-if="item.versionNo !== null">版本 v{{ item.versionNo }}</span>
                <span>更新于 {{ formatDateTime(item.updatedAt) }}</span>
              </div>
              <div class="card-actions">
                <el-button link type="primary" :icon="View" @click="openDetail(item)">
                  查看详情
                </el-button>
                <el-button v-if="canApply" link type="primary" @click="openApply(item)">
                  申请使用
                </el-button>
                <el-button
                  v-if="canQuery && isApiDeliveryMode(item.deliveryMode)"
                  link
                  type="primary"
                  :icon="Search"
                  @click="openDelivery(item)"
                >
                  在线查询
                </el-button>
                <el-button
                  v-if="canExport && isFileDeliveryMode(item.deliveryMode)"
                  link
                  type="primary"
                  :icon="Download"
                  @click="openDelivery(item)"
                >
                  导出 CSV
                </el-button>
                <span
                  v-if="
                    !canApply &&
                    !(canQuery && isApiDeliveryMode(item.deliveryMode)) &&
                    !(canExport && isFileDeliveryMode(item.deliveryMode))
                  "
                  class="muted-text"
                >
                  仅可查看详情
                </span>
              </div>
            </el-card>
          </div>
          <el-empty
            v-else-if="!loading && !loadError"
            description="暂无已上架的数据产品；可稍后刷新，或联系产品管理员提交并上架产品"
            :image-size="80"
          />
        </div>

        <div class="page-pager">
          <el-pagination
            v-model:current-page="page"
            v-model:page-size="size"
            :total="total"
            :page-sizes="[12, 24, 48]"
            background
            layout="total, sizes, prev, pager, next, jumper"
            @size-change="handleSizeChange"
            @current-change="handleCurrentChange"
          />
        </div>
      </template>
    </el-card>

    <!-- 产品详情 -->
    <el-dialog
      v-model="detailVisible"
      title="产品详情"
      width="840px"
      top="6vh"
      destroy-on-close
      @closed="handleDetailClosed"
    >
      <div v-loading="detailLoading" class="dialog-body">
        <el-alert
          v-if="detailConflict"
          :title="CATALOG_BINDING_CONFLICT_TITLE"
          type="error"
          :closable="false"
          show-icon
          class="load-alert"
        >
          <p class="alert-line">{{ CATALOG_BINDING_CONFLICT_DETAIL }}</p>
          <p v-if="detailError" class="alert-line">服务端信息：{{ detailError }}</p>
          <p class="alert-line">已刷新产品目录（绑定失效的产品会从目录与总数中排除）；恢复后可重新查看。</p>
        </el-alert>
        <el-alert
          v-else-if="detailError"
          :title="detailError"
          type="error"
          :closable="false"
          show-icon
          class="load-alert"
        />
        <template v-if="detail">
          <div class="detail-head">
            <div>
              <div class="detail-title">{{ detail.name }}</div>
              <div class="code-text">{{ detail.code }}</div>
            </div>
            <div class="detail-tags">
              <el-tag size="small" effect="plain" type="success">
                {{ productStatusLabel(detail.status) }}
              </el-tag>
              <el-tag size="small" effect="plain" :type="deliveryModeTag(detail.deliveryMode)">
                {{ deliveryModeLabel(detail.deliveryMode) }}
              </el-tag>
              <el-tag v-if="detail.versionNo !== null" size="small" effect="plain" type="info">
                上架版本 v{{ detail.versionNo }}
              </el-tag>
            </div>
          </div>
          <p class="detail-desc">{{ detail.description || '暂无产品说明' }}</p>

          <el-descriptions :column="2" border size="small" class="detail-desc-table">
            <el-descriptions-item label="分类">
              {{ detail.category || '—' }}
            </el-descriptions-item>
            <el-descriptions-item label="标签">
              <template v-if="detail.tags.length">
                <el-tag
                  v-for="tag in detail.tags"
                  :key="tag"
                  size="small"
                  effect="plain"
                  class="tag-item"
                >
                  {{ tag }}
                </el-tag>
              </template>
              <span v-else class="muted-text">无</span>
            </el-descriptions-item>
            <el-descriptions-item label="绑定数据集">
              {{ detail.datasetName || '—' }}
              <span v-if="detail.datasetCode" class="muted-text">（{{ detail.datasetCode }}）</span>
            </el-descriptions-item>
            <el-descriptions-item label="更新时间">
              {{ formatDateTime(detail.updatedAt) }}
            </el-descriptions-item>
          </el-descriptions>

          <el-alert
            v-if="detailIsFile"
            type="info"
            :closable="false"
            show-icon
            class="load-alert"
            title="FILE 产品：导出字段按 EXPORT 数据权限评估"
            description="CSV 导出仅使用 EXPORT 视图字段，QUERY 视图仅用于在线查询/展示；两套视图分别按当前账号的数据权限过滤/标记，导出时 DENY 仍拒绝、MASK 仍脱敏。"
          />
          <el-alert
            v-if="detailIsFile && detailExportFallback"
            type="warning"
            :closable="false"
            show-icon
            class="load-alert"
            title="后端尚未返回 exportAllowedFields：导出字段回退 QUERY 视图"
            description="当前详情未包含 EXPORT 字段视图，导出字段暂以 allowedFields（QUERY 视图）作为候选；真正导出时仍由后端按 EXPORT 数据权限裁决，若字段被 EXPORT 拒绝会返回 403。"
          />
          <el-alert
            v-else-if="detailIsFile && detailExportFieldCount === 0"
            type="warning"
            :closable="false"
            show-icon
            class="load-alert"
            title="当前账号没有 EXPORT 可见字段，无法导出 CSV"
            description="EXPORT 数据权限拒绝了所有字段或产品未配置字段；QUERY 视图字段不能用于导出。"
          />
          <el-alert
            v-else-if="detailIsFile && detailDiffText"
            type="info"
            :closable="false"
            show-icon
            class="load-alert"
            :title="`QUERY 与 EXPORT 字段视图不同：${detailDiffText}`"
          />

          <template v-for="view in detailFieldViews" :key="view.key">
            <div class="section-title">{{ view.title }}（{{ view.fields.length }}）</div>
            <el-alert
              v-if="view.fields.length === 0"
              :title="view.emptyText"
              type="warning"
              :closable="false"
              show-icon
              class="load-alert"
            />
            <el-table
              v-else
              :data="view.fields"
              row-key="fieldId"
              border
              size="small"
              max-height="300"
            >
              <el-table-column label="字段名" min-width="150" show-overflow-tooltip>
                <template #default="{ row }">{{ row.name }}</template>
              </el-table-column>
              <el-table-column label="数据类型" width="120" show-overflow-tooltip>
                <template #default="{ row }">{{ row.dataType || '—' }}</template>
              </el-table-column>
              <el-table-column label="脱敏" width="130" align="center">
                <template #default="{ row }">
                  <el-tag v-if="row.masked" size="small" type="warning" effect="plain">
                    已脱敏{{ row.maskType ? `（${row.maskType}）` : '' }}
                  </el-tag>
                  <span v-else class="muted-text">否</span>
                </template>
              </el-table-column>
              <el-table-column label="说明" min-width="150" show-overflow-tooltip>
                <template #default="{ row }">{{ row.description || '—' }}</template>
              </el-table-column>
            </el-table>
            <div class="form-hint">{{ view.hint }}</div>
          </template>
          <el-alert
            type="info"
            :closable="false"
            show-icon
            class="load-alert delivery-hint"
            title="交付条件"
            description="需产品已上架、当前账号有该产品有效授权、交付方式匹配（API 产品在线查询使用 QUERY 视图 / FILE 产品导出 CSV 使用 EXPORT 视图），且数据权限允许；无授权或字段越界时不会返回数据。"
          />
        </template>
      </div>
      <template #footer>
        <el-button @click="detailVisible = false">关闭</el-button>
        <template v-if="detail">
          <el-button v-if="canApply" type="primary" plain @click="openApply(detail)">
            申请使用
          </el-button>
          <el-button
            v-if="canQuery && isApiDeliveryMode(detail.deliveryMode)"
            type="primary"
            :icon="Search"
            @click="openDelivery(detail)"
          >
            在线查询
          </el-button>
          <el-button
            v-if="canExport && isFileDeliveryMode(detail.deliveryMode)"
            type="primary"
            :icon="Download"
            @click="openDelivery(detail)"
          >
            导出 CSV
          </el-button>
        </template>
      </template>
    </el-dialog>

    <!-- 申请使用 -->
    <el-dialog
      v-model="applyVisible"
      title="申请使用数据产品"
      width="620px"
      top="10vh"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <el-form
        ref="applyFormRef"
        :model="applyForm"
        :rules="applyRules"
        label-position="top"
        @submit.prevent
      >
        <el-alert
          v-if="applyTarget"
          type="info"
          :closable="false"
          show-icon
          class="load-alert"
        >
          <template #title>
            申请产品：{{ applyTarget.name }}（{{ applyTarget.code }}）·
            {{ deliveryModeLabel(applyTarget.deliveryMode) }}
          </template>
        </el-alert>
        <el-alert
          v-if="applyError"
          :title="applyError"
          type="error"
          :closable="false"
          show-icon
          class="load-alert"
        />
        <el-form-item label="申请用途" prop="purpose">
          <el-input
            v-model="applyForm.purpose"
            type="textarea"
            :rows="4"
            maxlength="1024"
            show-word-limit
            placeholder="请说明使用用途、使用范围与预计使用方式"
          />
        </el-form-item>
        <el-form-item label="期望到期时间（可选）">
          <el-date-picker
            v-model="applyForm.requestedExpiresAt"
            type="datetime"
            class="full-width"
            placeholder="留空则由审批人决定（默认批准后 30 天）"
            :disabled-date="disablePastDate"
          />
          <div class="form-hint">
            期望到期时间必须晚于当前时间；最终到期时间以审批通过时填写为准。
          </div>
        </el-form-item>
        <el-alert
          type="info"
          :closable="false"
          show-icon
          title="申请提交后进入待审批状态；同一用户对同一产品同时只能有一个待审批申请。审批通过后自动生成授权（不会通知，请回到“我的申请/我的授权”查看）。"
        />
      </el-form>
      <template #footer>
        <el-button @click="applyVisible = false">取消</el-button>
        <el-button type="primary" :loading="applySaving" @click="submitApply">提交申请</el-button>
      </template>
    </el-dialog>

    <!-- 交付：API 查询 / FILE 导出 -->
    <el-dialog
      v-model="deliveryVisible"
      :title="deliveryTitle"
      width="980px"
      top="4vh"
      :close-on-click-modal="false"
      destroy-on-close
      @closed="handleDeliveryClosed"
    >
      <div v-loading="deliveryLoading" class="dialog-body">
        <el-alert
          v-if="deliveryLoadConflict"
          :title="CATALOG_BINDING_CONFLICT_TITLE"
          type="error"
          :closable="false"
          show-icon
          class="load-alert"
        >
          <p class="alert-line">{{ CATALOG_BINDING_CONFLICT_DETAIL }}</p>
          <p v-if="deliveryLoadError" class="alert-line">服务端信息：{{ deliveryLoadError }}</p>
          <p class="alert-line">已刷新产品目录；请等待发布方重新发布后再交付。</p>
        </el-alert>
        <el-alert
          v-else-if="deliveryLoadError"
          :title="deliveryLoadError"
          type="error"
          :closable="false"
          show-icon
          class="load-alert"
        />
        <template v-if="deliveryProduct">
          <div class="delivery-head">
            <div>
              <span class="detail-title">{{ deliveryProduct.name }}</span>
              <span class="code-text delivery-code">{{ deliveryProduct.code }}</span>
            </div>
            <div class="detail-tags">
              <el-tag
                size="small"
                effect="plain"
                :type="deliveryModeTag(deliveryProduct.deliveryMode)"
              >
                {{ deliveryModeLabel(deliveryProduct.deliveryMode) }}
              </el-tag>
              <el-tag
                v-if="deliveryProduct.versionNo !== null"
                size="small"
                effect="plain"
                type="info"
              >
                版本 v{{ deliveryProduct.versionNo }}
              </el-tag>
            </div>
          </div>

          <el-alert
            type="info"
            :closable="false"
            show-icon
            class="load-alert"
            title="交付校验"
            description="需产品已上架、当前账号有有效授权（已生效、未过期、未撤销）、交付方式匹配；已有授权不代表绕开数据权限：API 在线查询按 QUERY、FILE 导出按 EXPORT 数据权限评估字段视图，列级 DENY 仍拒绝、MASK 仍脱敏。"
          />

          <el-alert
            v-if="deliveryForbidden"
            type="error"
            :closable="false"
            show-icon
            class="load-alert"
            title="无法交付（403）"
          >
            <p class="alert-line">
              {{ deliveryActionError || '当前账号没有该产品的有效授权，或产品/字段不可交付。' }}
            </p>
            <p class="alert-line">
              可能原因：尚未获得授权、授权已过期/被撤销/尚未生效、产品已下架，或数据权限拒绝了所请求字段；FILE
              产品导出仅可使用 EXPORT 视图字段，且仍由 EXPORT 数据权限裁决。
            </p>
            <div class="alert-actions">
              <el-button v-if="canApply" size="small" type="primary" plain @click="applyFromDelivery">
                提交申请
              </el-button>
              <el-button v-if="canOpenApplications" size="small" plain @click="goApplications">
                查看我的申请
              </el-button>
              <el-button v-if="canOpenGrants" size="small" plain @click="goGrants">
                查看我的授权
              </el-button>
            </div>
          </el-alert>
          <el-alert
            v-else-if="deliveryConflict"
            :title="deliveryConflictTitle"
            type="error"
            :closable="false"
            show-icon
            class="load-alert"
          >
            <p class="alert-line">服务端信息：{{ deliveryActionError }}</p>
            <p class="alert-line">{{ deliveryConflictHint }}</p>
            <p class="alert-line">已刷新产品目录；请按提示处理后重试。</p>
          </el-alert>
          <el-alert
            v-else-if="deliveryActionError"
            :title="deliveryActionError"
            type="error"
            :closable="false"
            show-icon
            class="load-alert"
          />
          <el-alert
            v-if="deliveryNotice"
            :title="deliveryNotice"
            type="success"
            :closable="false"
            show-icon
            class="load-alert"
          />

          <el-alert
            v-if="deliverySelectableFields.length === 0"
            :title="deliveryIsFile ? '没有可导出的字段，无法导出 CSV' : '没有可查询的字段，无法在线查询'"
            :description="deliveryEmptyMessage"
            type="warning"
            :closable="false"
            show-icon
            class="load-alert"
          />
          <el-alert
            v-else
            :title="deliveryFieldAlertTitle"
            :description="deliveryFieldHint"
            :type="deliveryFieldAlertType"
            :closable="false"
            show-icon
            class="load-alert"
          />

          <div class="section-title">
            交付字段（{{ deliveryFields.length }} / {{ deliverySelectableFields.length }}）
            <el-tag
              size="small"
              effect="plain"
              :type="deliveryIsFile ? (deliveryExportFallback ? 'warning' : 'info') : 'primary'"
              class="field-view-tag"
            >
              {{ deliveryFieldSourceLabel }}
            </el-tag>
          </div>
          <el-select
            v-model="deliveryFields"
            class="full-width"
            multiple
            filterable
            collapse-tags
            collapse-tags-tooltip
            :disabled="deliveryBusy || deliverySelectableFields.length === 0"
            :placeholder="
              deliveryIsFile
                ? '选择可导出的 EXPORT 视图字段（至少一个）'
                : '选择可查询的 QUERY 视图字段（至少一个）'
            "
          >
            <el-option
              v-for="field in deliverySelectableFields"
              :key="field.fieldId"
              :label="marketFieldLabel(field)"
              :value="field.fieldId"
            />
          </el-select>
          <div class="form-hint">
            仅允许选择产品版本的允许字段；{{ deliveryIsFile ? 'FILE 导出使用 EXPORT 字段视图（按 EXPORT 数据权限过滤/标记）' : 'API 在线查询使用 QUERY 字段视图（按 QUERY 数据权限过滤/标记）' }}。筛选/排序字段同样只能来自当前视图；交付时 DENY/MASK 仍由后端强制生效。
          </div>

          <div class="section-title">筛选条件（可选）</div>
          <FilterEditor
            v-model="deliveryFilters"
            :fields="deliveryFieldOptions"
            :disabled="deliveryBusy || deliverySelectableFields.length === 0"
          />

          <div class="section-title">排序（可选）</div>
          <div v-if="deliverySort.length === 0" class="muted-text sort-empty">暂无排序条件</div>
          <div v-for="(sort, index) in deliverySort" :key="index" class="sort-row">
            <el-select
              v-model="sort.fieldId"
              class="sort-field"
              filterable
              :disabled="deliveryBusy"
              placeholder="排序字段"
            >
              <el-option
                v-for="field in deliverySelectableFields"
                :key="field.fieldId"
                :label="marketFieldLabel(field)"
                :value="field.fieldId"
              />
            </el-select>
            <el-select
              :model-value="sort.direction"
              class="sort-direction"
              :disabled="deliveryBusy"
              @change="(value: string | number | boolean) => setSortDirection(sort, value)"
            >
              <el-option
                v-for="option in SORT_DIRECTION_OPTIONS"
                :key="option.value"
                :label="option.label"
                :value="option.value"
              />
            </el-select>
            <el-button link type="danger" :disabled="deliveryBusy" @click="removeSort(index)">
              移除
            </el-button>
          </div>
          <el-button
            size="small"
            :disabled="deliveryBusy || deliverySort.length >= 5 || deliverySelectableFields.length === 0"
            @click="addSort"
          >
            添加排序条件
          </el-button>
          <span class="muted-text">最多 5 个排序条件</span>

          <div class="delivery-actions">
            <el-button :disabled="deliveryBusy" @click="resetDeliveryConditions">重置条件</el-button>
            <template v-if="deliveryIsApi">
              <el-select
                v-model="deliverySize"
                class="size-select"
                :disabled="deliveryBusy"
                @change="handleDeliverySizeChange"
              >
                <el-option
                  v-for="option in deliveryPageSizes"
                  :key="option"
                  :label="`每页 ${option} 条`"
                  :value="option"
                />
              </el-select>
              <el-button
                type="primary"
                :icon="Search"
                :loading="deliveryQuerying"
                :disabled="deliveryBusy || deliveryLoading || deliverySelectableFields.length === 0"
                @click="handleDeliveryQuery"
              >
                查询
              </el-button>
            </template>
            <template v-else-if="deliveryIsFile">
              <el-button
                type="primary"
                :icon="Download"
                :loading="deliveryExporting"
                :disabled="deliveryBusy || deliveryLoading || deliverySelectableFields.length === 0"
                @click="submitDeliveryExport"
              >
                导出 CSV
              </el-button>
            </template>
          </div>
          <div v-if="deliveryIsFile" class="form-hint export-hint">
            {{ deliveryExportHint }}；仅导出所选 EXPORT 视图字段，由后端完成脱敏与 CSV 中和。
          </div>

          <template v-if="deliveryIsApi">
            <div class="result-head">
              <div class="result-head-left">
                <span class="section-title">查询结果</span>
                <span v-if="hasDeliveryResult" class="muted-text">
                  第 {{ deliveryPage }} 页 · 本页 {{ deliveryResult?.rows.length ?? 0 }} 行 · 每页
                  {{ deliverySize }} 条
                </span>
              </div>
              <div v-if="hasDeliveryResult" class="result-head-right">
                <el-button
                  :icon="ArrowLeft"
                  :disabled="deliveryPage <= 1 || deliveryQuerying"
                  @click="prevDeliveryPage"
                >
                  上一页
                </el-button>
                <el-button :disabled="!canGoNextDelivery" @click="nextDeliveryPage">
                  下一页
                  <el-icon class="el-icon--right"><ArrowRight /></el-icon>
                </el-button>
              </div>
            </div>
            <el-alert
              v-if="deliveryResult?.truncated"
              title="结果已截断：当前仅返回本页数据，可通过“下一页”继续或缩小筛选范围。"
              type="warning"
              :closable="false"
              show-icon
              class="load-alert"
            />
            <div v-if="deliveryQuerying && !hasDeliveryResult" v-loading="true" class="result-loading">
              正在查询…
            </div>
            <el-table
              v-if="hasDeliveryResult"
              v-loading="deliveryQuerying"
              :data="deliveryRows"
              border
              stripe
              max-height="420"
              empty-text="查询结果为空"
            >
              <el-table-column type="index" label="#" width="60" />
              <el-table-column
                v-for="column in deliveryColumns"
                :key="column.prop"
                :prop="column.prop"
                :label="column.name"
                min-width="150"
                show-overflow-tooltip
              >
                <template #header>
                  <div class="column-header">
                    <span>{{ column.name }}</span>
                    <el-tag v-if="column.masked" size="small" effect="plain" type="warning">
                      已脱敏
                    </el-tag>
                  </div>
                </template>
                <template #default="{ row }">
                  <span :class="{ 'masked-cell': column.masked }">
                    {{ formatCellValue(row[column.prop]) }}
                  </span>
                </template>
              </el-table-column>
            </el-table>
            <el-empty
              v-else-if="!deliveryActionError && !deliveryQuerying"
              description="尚未查询；选择字段/筛选/排序后点击“查询”"
              :image-size="64"
            />
          </template>
        </template>
      </div>
      <template #footer>
        <el-button @click="deliveryVisible = false">关闭</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.load-alert {
  margin-bottom: 12px;
}

.no-permission-hint {
  margin: 12px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  line-height: 1.7;
}

.catalog-hero {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}

.catalog-title {
  margin: 0 0 6px;
  font-size: 18px;
  font-weight: 600;
}

.catalog-desc {
  max-width: 760px;
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  line-height: 1.7;
}

.hero-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.notice-link {
  margin-left: 8px;
  vertical-align: middle;
}

.filter-select {
  width: 170px;
}

.catalog-body {
  min-height: 160px;
}

.catalog-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(320px, 1fr));
  gap: 14px;
}

.product-card {
  display: flex;
  flex-direction: column;
  border-radius: 10px;
}

.card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
}

.card-title-wrap {
  display: flex;
  flex-direction: column;
  min-width: 0;
  gap: 3px;
}

.product-name {
  overflow: hidden;
  font-size: 15px;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.product-code {
  color: var(--el-text-color-secondary);
}

.card-desc {
  display: -webkit-box;
  min-height: 40px;
  margin: 10px 0;
  overflow: hidden;
  color: var(--el-text-color-regular);
  font-size: 13px;
  line-height: 1.6;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
}

.card-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  min-height: 24px;
  margin-bottom: 10px;
}

.card-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 10px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.card-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 2px;
  margin-top: auto;
  padding-top: 8px;
  border-top: 1px solid var(--el-border-color-lighter);
}

.dialog-body {
  min-height: 80px;
}

.detail-head,
.delivery-head {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
}

.detail-title {
  margin-right: 8px;
  font-size: 17px;
  font-weight: 600;
}

.delivery-code {
  color: var(--el-text-color-secondary);
}

.detail-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.detail-desc {
  margin: 6px 0 12px;
  color: var(--el-text-color-regular);
  font-size: 13px;
  line-height: 1.7;
}

.detail-desc-table {
  margin-bottom: 14px;
}

.tag-item {
  margin-right: 6px;
}

.section-title {
  margin: 14px 0 6px;
  font-size: 13px;
  font-weight: 600;
}

.field-view-tag {
  margin-left: 6px;
  vertical-align: middle;
}

.delivery-hint {
  margin-top: 12px;
}

.alert-line {
  margin: 2px 0;
  font-size: 13px;
  line-height: 1.6;
}

.alert-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 8px;
}

.sort-empty {
  margin-bottom: 6px;
}

.sort-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}

.sort-field {
  width: 280px;
}

.sort-direction {
  width: 150px;
}

.delivery-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-top: 14px;
}

.size-select {
  width: 130px;
}

.export-hint {
  margin-top: 8px;
}

.result-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin: 16px 0 10px;
}

.result-head-left,
.result-head-right {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.result-head .section-title {
  margin: 0;
}

.result-loading {
  min-height: 120px;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  text-align: center;
}

.column-header {
  display: flex;
  align-items: center;
  gap: 6px;
}

.masked-cell {
  color: var(--el-text-color-secondary);
  font-style: italic;
}
</style>
