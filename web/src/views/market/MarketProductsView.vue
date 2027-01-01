<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import {
  Bottom,
  CircleCheck,
  Edit,
  Plus,
  Refresh,
  Search,
  Upload,
  View,
} from '@element-plus/icons-vue'

import { getDataset, listDatasets } from '@/api/analytics'
import {
  createProduct,
  getManagedProduct,
  listManagedProducts,
  offlineProduct,
  reviewProduct as reviewProductApi,
  submitProduct,
  updateProduct,
} from '@/api/market'
import { HttpError } from '@/api/http'
import { useAuth } from '@/stores/auth'
import type { DatasetFieldView, DatasetView } from '@/types/analytics'
import type {
  MarketField,
  MarketProduct,
  ProductCreatePayload,
  ProductDeliveryMode,
  ProductReviewDecision,
  ProductReviewPayload,
  ProductUpdatePayload,
} from '@/types/market'
import { isUuid, shortId } from '@/utils/analytics'
import { errorText, showErrorMessage } from '@/utils/feedback'
import { formatDateTime } from '@/utils/format'
import { createLatestRequest, runLatest } from '@/utils/latestRequest'
import {
  deliveryModeLabel,
  deliveryModeTag,
  marketFieldLabel,
  marketVersionLabel,
  mergeCategoryOptions,
  normalizeFieldIds,
  normalizeMarketProduct,
  normalizeTags,
  productFieldCount,
  productStatusLabel,
  productStatusTag,
  productVersionList,
  PRODUCT_STATUS_OPTIONS,
  versionStatusLabel,
  versionStatusTag,
} from '@/utils/market'

const auth = useAuth()

/** 管理列表/详情接口要求任一管理权限（不含仅 product:read）。 */
const MANAGE_PERMISSIONS = [
  'market:product:create',
  'market:product:update',
  'market:product:submit',
  'market:product:review',
  'market:product:offline',
]
const canCreate = computed(() => auth.hasPermission('market:product:create'))
const canUpdate = computed(() => auth.hasPermission('market:product:update'))
const canSubmit = computed(() => auth.hasPermission('market:product:submit'))
const canReview = computed(() => auth.hasPermission('market:product:review'))
const canOffline = computed(() => auth.hasPermission('market:product:offline'))
const canManage = computed(() => auth.hasAnyPermission(MANAGE_PERMISSIONS))
const canDatasetRead = computed(() => auth.hasPermission('analytics:dataset:read'))
const currentUsername = computed(() => auth.state.me?.username || auth.state.username || '')

function readByPermission(): boolean {
  return canManage.value
}

/* ---------------- 产品管理列表 ---------------- */

const keyword = ref('')
const statusFilter = ref('')
const category = ref('')
const categoryOptions = ref<string[]>([])
const page = ref(1)
const size = ref(20)
const total = ref(0)
const items = ref<MarketProduct[]>([])
const loading = ref(false)
const loadError = ref('')
const busyKey = ref('')
let listSeq = 0

async function loadProducts(): Promise<void> {
  if (!readByPermission()) {
    return
  }
  const seq = ++listSeq
  loading.value = true
  loadError.value = ''
  try {
    const result = await listManagedProducts({
      keyword: keyword.value.trim() || undefined,
      status: statusFilter.value || undefined,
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
    loadError.value = errorText(error, '加载产品管理列表失败')
  } finally {
    if (seq === listSeq) {
      loading.value = false
    }
  }
}

function handleSearch(): void {
  page.value = 1
  void loadProducts()
}

function handleReset(): void {
  keyword.value = ''
  statusFilter.value = ''
  category.value = ''
  page.value = 1
  void loadProducts()
}

function handleSizeChange(): void {
  page.value = 1
  void loadProducts()
}

function handleCurrentChange(): void {
  void loadProducts()
}

function rowIndex(index: number): number {
  return (page.value - 1) * size.value + index + 1
}

function productVersionText(raw: unknown): string {
  const product = raw as MarketProduct
  const latest = product.latestVersionNo ?? product.versionNo
  if (latest === null) {
    return '—'
  }
  if (latest === 0) {
    return '未提交审核'
  }
  const status = product.latestVersionStatus
  return status ? `v${latest} · ${versionStatusLabel(status)}` : `v${latest}`
}

function publishedVersionText(raw: unknown): string {
  const product = raw as MarketProduct
  return product.publishedVersionNo === null ? '未发布' : `v${product.publishedVersionNo}`
}

function productDatasetText(raw: unknown): string {
  const product = raw as MarketProduct
  if (product.datasetName) {
    return product.datasetCode
      ? `${product.datasetName}（${product.datasetCode}）`
      : product.datasetName
  }
  return product.datasetCode || shortId(product.datasetId)
}

function canEditRow(raw: unknown): boolean {
  const product = raw as MarketProduct
  return canUpdate.value && (product.status === 'DRAFT' || product.status === 'OFFLINE')
}

function canSubmitRow(raw: unknown): boolean {
  const product = raw as MarketProduct
  return canSubmit.value && (product.status === 'DRAFT' || product.status === 'OFFLINE')
}

function canReviewRow(raw: unknown): boolean {
  const product = raw as MarketProduct
  return canReview.value && product.status === 'PENDING_REVIEW'
}

function canOfflineRow(raw: unknown): boolean {
  const product = raw as MarketProduct
  return canOffline.value && product.status === 'PUBLISHED'
}

/** el-table 插槽 row 为 DefaultRow，这里转回产品模型用于字段数展示。 */
function rowFieldCount(raw: unknown): number {
  return productFieldCount(raw as MarketProduct)
}

async function confirmAction(
  message: string,
  title: string,
  confirmButtonText: string,
): Promise<boolean> {
  try {
    await ElMessageBox.confirm(message, title, {
      type: 'warning',
      confirmButtonText,
      cancelButtonText: '取消',
      distinguishCancelAndClose: true,
    })
    return true
  } catch {
    return false
  }
}

async function handleSubmit(raw: unknown): Promise<void> {
  const row = raw as MarketProduct | null | undefined
  if (!row || !canSubmit.value || busyKey.value !== '') {
    return
  }
  if (row.status !== 'DRAFT' && row.status !== 'OFFLINE') {
    ElMessage.warning('仅草稿或已下架产品可提交审核')
    return
  }
  // 确认框弹出前先占用行级操作锁，避免确认期间重复点击并发提交。
  busyKey.value = `submit-${row.id}`
  try {
    const ok = await confirmAction(
      `提交后将生成新的不可变版本并进入待审核状态，审核通过前不会出现在目录中。是否提交「${row.name}」？`,
      '提交审核',
      '提交审核',
    )
    if (!ok) {
      return
    }
    await submitProduct(row.id)
    ElMessage.success('已提交审核，等待审核')
    await loadProducts()
  } catch (error) {
    showErrorMessage(error, '提交审核失败')
    if (error instanceof HttpError && (error.status === 404 || error.status === 409)) {
      await loadProducts()
    }
  } finally {
    busyKey.value = ''
  }
}

async function handleOffline(raw: unknown): Promise<void> {
  const row = raw as MarketProduct | null | undefined
  if (!row || !canOffline.value || busyKey.value !== '') {
    return
  }
  if (row.status !== 'PUBLISHED') {
    ElMessage.warning('仅已上架产品可下架')
    return
  }
  // 确认框弹出前先占用行级操作锁，避免确认期间重复点击并发下架。
  busyKey.value = `offline-${row.id}`
  try {
    const ok = await confirmAction(
      `下架后产品将从目录隐藏，已有授权将无法继续交付，待审批申请也无法批准；需重新提交审核才能再次上架。是否下架「${row.name}」？`,
      '下架产品',
      '下架',
    )
    if (!ok) {
      return
    }
    await offlineProduct(row.id)
    ElMessage.success('产品已下架')
    await loadProducts()
  } catch (error) {
    showErrorMessage(error, '下架产品失败')
    if (error instanceof HttpError && (error.status === 404 || error.status === 409)) {
      await loadProducts()
    }
  } finally {
    busyKey.value = ''
  }
}

/* ---------------- 产品详情抽屉 ---------------- */

const detailVisible = ref(false)
const detailLoading = ref(false)
const detailError = ref('')
const detailTarget = ref<MarketProduct | null>(null)
let detailSeq = 0

const detailVersions = computed(() =>
  detailTarget.value ? productVersionList(detailTarget.value) : [],
)

async function openDetail(raw: unknown): Promise<void> {
  const row = raw as MarketProduct | null | undefined
  if (!row || !readByPermission()) {
    return
  }
  const id = row.id
  const seq = ++detailSeq
  detailVisible.value = true
  detailTarget.value = null
  detailError.value = ''
  detailLoading.value = true
  try {
    const response = await getManagedProduct(id)
    if (seq !== detailSeq) {
      return
    }
    detailTarget.value = normalizeMarketProduct(response)
  } catch (error) {
    if (seq !== detailSeq) {
      return
    }
    detailError.value = errorText(error, '加载产品详情失败')
    if (error instanceof HttpError && error.status === 404) {
      ElMessage.warning('产品不存在或已被删除')
      detailVisible.value = false
      void loadProducts()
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
  detailTarget.value = null
  detailError.value = ''
}

/* ---------------- 新建 / 编辑产品 ---------------- */

type FormMode = 'create' | 'edit'

interface ProductForm {
  code: string
  name: string
  description: string
  category: string
  tags: string[]
  datasetId: string
  fieldIds: string[]
  deliveryMode: ProductDeliveryMode
}

const formVisible = ref(false)
const formMode = ref<FormMode>('create')
const editingId = ref<string | null>(null)
const editingCode = ref('')
const formRef = ref<FormInstance>()
const formLoading = ref(false)
const saving = ref(false)
const formError = ref('')
const isEdit = computed(() => formMode.value === 'edit')
const manualFieldIds = ref('')
let editSeq = 0

const form = reactive<ProductForm>({
  code: '',
  name: '',
  description: '',
  category: '',
  tags: [],
  datasetId: '',
  fieldIds: [],
  deliveryMode: 'API',
})

function validateDataset(
  _rule: unknown,
  value: unknown,
  callback: (error?: string | Error) => void,
): void {
  const text = typeof value === 'string' ? value.trim() : ''
  if (!text) {
    callback(new Error('请选择或输入数据集 UUID'))
    return
  }
  if (!isUuid(text)) {
    callback(new Error('数据集 ID 必须是合法 UUID'))
    return
  }
  callback()
}

function validateFieldIds(
  _rule: unknown,
  value: unknown,
  callback: (error?: string | Error) => void,
): void {
  const list = Array.isArray(value)
    ? value.filter((item): item is string => typeof item === 'string' && item.trim().length > 0)
    : []
  if (list.length === 0) {
    callback(new Error('请至少选择一个允许字段'))
    return
  }
  if (list.length > 200) {
    callback(new Error('允许字段最多 200 个'))
    return
  }
  if (list.some((item) => !isUuid(item.trim()))) {
    callback(new Error('允许字段 ID 必须是合法 UUID'))
    return
  }
  callback()
}

function validateTags(
  _rule: unknown,
  value: unknown,
  callback: (error?: string | Error) => void,
): void {
  const list = normalizeTags(value)
  if (list.length > 16) {
    callback(new Error('标签最多 16 个'))
    return
  }
  if (list.some((tag) => /[\r\n]/.test(tag))) {
    callback(new Error('标签不能包含换行符'))
    return
  }
  if (list.some((tag) => tag.length > 64)) {
    callback(new Error('每个标签不超过 64 个字符'))
    return
  }
  if (JSON.stringify(list).length > 512) {
    callback(new Error('标签序列化后超过 512 个字符，请减少标签数量或缩短标签'))
    return
  }
  callback()
}

function validateCode(
  _rule: unknown,
  value: unknown,
  callback: (error?: string | Error) => void,
): void {
  const text = typeof value === 'string' ? value.trim() : ''
  if (!text) {
    // 空值由 required 规则提示；提交前仍会再次校验 trim 后的编码。
    callback()
    return
  }
  if (!/^[A-Za-z0-9][A-Za-z0-9_.-]*$/.test(text)) {
    callback(new Error('产品编码需以字母或数字开头，仅含字母、数字、点、下划线或连字符'))
    return
  }
  callback()
}

const rules = computed<FormRules>(() => ({
  code: isEdit.value
    ? []
    : [
        { required: true, message: '请输入产品编码', trigger: 'blur' },
        { max: 128, message: '产品编码不超过 128 个字符', trigger: 'blur' },
        { validator: validateCode, trigger: 'blur' },
      ],
  name: [
    { required: true, message: '请输入产品名称', trigger: 'blur' },
    { max: 256, message: '产品名称不超过 256 个字符', trigger: 'blur' },
  ],
  description: [{ max: 1024, message: '产品描述不超过 1024 个字符', trigger: 'blur' }],
  category: [{ max: 128, message: '分类不超过 128 个字符', trigger: 'blur' }],
  tags: [{ validator: validateTags, trigger: 'change' }],
  datasetId: [{ validator: validateDataset, trigger: 'change' }],
  fieldIds: [{ validator: validateFieldIds, trigger: 'change' }],
  deliveryMode: [{ required: true, message: '请选择交付方式', trigger: 'change' }],
}))

/* ---------------- 数据集与字段选项（仅在具备 analytics:dataset:read 时浏览） ---------------- */

const datasetOptions = ref<DatasetView[]>([])
const datasetsLoading = ref(false)
const datasetsError = ref('')
const datasetsLoaded = ref(false)
const datasetsRequest = createLatestRequest()

const fieldOptions = ref<DatasetFieldView[]>([])
const presetFields = ref<MarketField[]>([])
const fieldsLoading = ref(false)
const fieldsError = ref('')
const fieldsDatasetId = ref('')
let fieldsSeq = 0

const selectedDataset = computed(
  () => datasetOptions.value.find((dataset) => dataset.id === form.datasetId) ?? null,
)

const tagOptions = computed(() => {
  const set = new Set<string>()
  for (const item of items.value) {
    for (const tag of item.tags) {
      set.add(tag)
    }
  }
  for (const tag of form.tags) {
    const text = typeof tag === 'string' ? tag.trim() : ''
    if (text) {
      set.add(text)
    }
  }
  return Array.from(set).sort((a, b) => a.localeCompare(b, 'zh-CN'))
})

interface FieldSelectOption {
  fieldId: string
  label: string
}

const selectableFieldOptions = computed<FieldSelectOption[]>(() => {
  const options: FieldSelectOption[] = []
  const seen = new Set<string>()
  for (const field of fieldOptions.value) {
    if (!field || typeof field.id !== 'string' || !field.id || seen.has(field.id)) {
      continue
    }
    seen.add(field.id)
    options.push({ fieldId: field.id, label: datasetFieldLabel(field) })
  }
  for (const field of presetFields.value) {
    if (!field || seen.has(field.fieldId)) {
      continue
    }
    seen.add(field.fieldId)
    options.push({ fieldId: field.fieldId, label: marketFieldLabel(field) })
  }
  for (const fieldId of form.fieldIds) {
    if (!fieldId || seen.has(fieldId)) {
      continue
    }
    seen.add(fieldId)
    options.push({ fieldId, label: `不可见字段（${shortId(fieldId)}）` })
  }
  return options
})

function datasetFieldLabel(field: DatasetFieldView): string {
  const source = field.sourceColumnName ? `（${field.sourceColumnName}）` : ''
  return `${field.name}${source}`
}

function datasetLabel(dataset: DatasetView): string {
  const suffix = dataset.enabled === false ? ' · 已停用' : ''
  return `${dataset.name}（${dataset.code}）${suffix}`
}

async function loadDatasetOptions(force = false): Promise<void> {
  if (!canDatasetRead.value) {
    return
  }
  if (datasetsLoaded.value && !force) {
    return
  }
  await runLatest(
    datasetsRequest,
    {
      onStart: () => {
        datasetsLoading.value = true
        datasetsError.value = ''
      },
      onSuccess: (result) => {
        datasetOptions.value = Array.isArray(result.items) ? result.items : []
        datasetsLoaded.value = true
      },
      onError: (error) => {
        datasetsError.value = errorText(error, '加载数据集列表失败')
        datasetsLoaded.value = false
      },
      onSettled: () => {
        datasetsLoading.value = false
      },
    },
    () => listDatasets({ page: 1, size: 200 }),
  )
}

async function loadDatasetFields(datasetId: string, preset: MarketField[] = []): Promise<void> {
  const seq = ++fieldsSeq
  presetFields.value = preset
  fieldOptions.value = []
  fieldsError.value = ''
  fieldsDatasetId.value = ''
  if (!datasetId || !canDatasetRead.value) {
    fieldsLoading.value = false
    return
  }
  fieldsLoading.value = true
  try {
    const detail = await getDataset(datasetId)
    if (seq !== fieldsSeq) {
      return
    }
    fieldOptions.value = Array.isArray(detail.fields) ? detail.fields : []
    fieldsDatasetId.value = datasetId
  } catch (error) {
    if (seq !== fieldsSeq) {
      return
    }
    fieldsError.value = errorText(error, '加载数据集字段失败')
  } finally {
    if (seq === fieldsSeq) {
      fieldsLoading.value = false
    }
  }
}

function handleDatasetChange(raw: unknown): void {
  const datasetId = typeof raw === 'string' ? raw.trim() : ''
  // 重新选中当前已加载字段的数据集时不重置已选字段（避免编辑时误清空配置）。
  if (datasetId && datasetId === fieldsDatasetId.value) {
    return
  }
  // 数据集变化后，原有字段选择不再属于新数据集，清空并重新加载可选字段。
  form.fieldIds = []
  manualFieldIds.value = ''
  void loadDatasetFields(datasetId)
}

function handleManualFieldIds(): void {
  form.fieldIds = normalizeFieldIds(manualFieldIds.value)
}

function resetFormDefaults(): void {
  form.code = ''
  form.name = ''
  form.description = ''
  form.category = ''
  form.tags = []
  form.datasetId = ''
  form.fieldIds = []
  form.deliveryMode = 'API'
  manualFieldIds.value = ''
  formError.value = ''
  fieldsSeq += 1
  fieldsLoading.value = false
  fieldsError.value = ''
  fieldsDatasetId.value = ''
  fieldOptions.value = []
  presetFields.value = []
}

function openCreate(): void {
  if (!canCreate.value) {
    return
  }
  editSeq += 1
  formMode.value = 'create'
  editingId.value = null
  editingCode.value = ''
  formLoading.value = false
  resetFormDefaults()
  formVisible.value = true
  void loadDatasetOptions()
  void nextTick(() => formRef.value?.clearValidate())
}

async function openEdit(raw: unknown): Promise<void> {
  const row = raw as MarketProduct | null | undefined
  if (!row || !canUpdate.value) {
    return
  }
  if (row.status !== 'DRAFT' && row.status !== 'OFFLINE') {
    ElMessage.warning('仅草稿或已下架产品可编辑；已上架产品请先下架')
    return
  }
  const id = row.id
  const seq = ++editSeq
  formMode.value = 'edit'
  editingId.value = id
  editingCode.value = row.code
  resetFormDefaults()
  formVisible.value = true
  formLoading.value = true
  void loadDatasetOptions()
  try {
    // 以最新详情回填，避免用列表快照覆盖并发修改。
    const response = await getManagedProduct(id)
    if (seq !== editSeq || editingId.value !== id) {
      return
    }
    const product = normalizeMarketProduct(response)
    if (product.status !== 'DRAFT' && product.status !== 'OFFLINE') {
      ElMessage.warning('产品状态已变化，当前不可编辑')
      formVisible.value = false
      void loadProducts()
      return
    }
    editingCode.value = product.code
    form.code = product.code
    form.name = product.name
    form.description = product.description ?? ''
    form.category = product.category ?? ''
    form.tags = [...product.tags]
    form.datasetId = product.datasetId
    form.fieldIds = [...product.fieldIds]
    form.deliveryMode = product.deliveryMode === 'FILE' ? 'FILE' : 'API'
    manualFieldIds.value = product.fieldIds.join(', ')
    if (product.datasetId) {
      void loadDatasetFields(product.datasetId, product.allowedFields)
    }
    void nextTick(() => formRef.value?.clearValidate())
  } catch (error) {
    if (seq !== editSeq) {
      return
    }
    formVisible.value = false
    showErrorMessage(error, '加载产品详情失败')
    if (error instanceof HttpError && error.status === 404) {
      void loadProducts()
    }
  } finally {
    if (seq === editSeq) {
      formLoading.value = false
    }
  }
}

async function submitForm(): Promise<void> {
  const instance = formRef.value
  if (!instance || saving.value || formLoading.value) {
    return
  }
  // 无数据集浏览权限时，字段 ID 由逗号分隔输入同步为数组后再校验。
  if (!canDatasetRead.value) {
    form.fieldIds = normalizeFieldIds(manualFieldIds.value)
  }
  const valid = await instance.validate().catch(() => false)
  if (!valid) {
    return
  }
  const name = form.name.trim()
  if (!name) {
    formError.value = '请输入产品名称'
    return
  }
  if (formMode.value === 'create' && !form.code.trim()) {
    formError.value = '请输入产品编码'
    return
  }
  if (form.fieldIds.length === 0) {
    formError.value = '请至少选择一个允许字段'
    return
  }
  const base: ProductUpdatePayload = {
    name,
    description: form.description.trim(),
    category: form.category.trim(),
    tags: normalizeTags(form.tags),
    datasetId: form.datasetId.trim(),
    fieldIds: [...form.fieldIds],
    deliveryMode: form.deliveryMode,
  }
  saving.value = true
  formError.value = ''
  try {
    if (formMode.value === 'create') {
      const payload: ProductCreatePayload = { ...base, code: form.code.trim() }
      await createProduct(payload)
      ElMessage.success('产品草稿已创建')
    } else if (editingId.value !== null) {
      await updateProduct(editingId.value, base)
      ElMessage.success('产品已更新')
    }
    formVisible.value = false
    await loadProducts()
  } catch (error) {
    formError.value = errorText(error, '保存产品失败')
    if (error instanceof HttpError && error.status === 404) {
      formVisible.value = false
      void loadProducts()
    }
  } finally {
    saving.value = false
  }
}

/* ---------------- 审核（通过 / 拒绝） ---------------- */

const reviewVisible = ref(false)
const reviewLoading = ref(false)
const reviewSubmitting = ref(false)
const reviewError = ref('')
const reviewProduct = ref<MarketProduct | null>(null)
const reviewTargetId = ref('')
const reviewDecision = ref<ProductReviewDecision>('APPROVE')
const reviewComment = ref('')
let reviewSeq = 0

/** 审核人不能审核自己创建/提交的产品（后端 409，前端提前提示并禁用提交）。 */
const reviewSelfBlocked = computed(() => {
  const product = reviewProduct.value
  const me = currentUsername.value
  if (!product || !me) {
    return false
  }
  if (product.pendingVersion?.submittedBy && product.pendingVersion.submittedBy === me) {
    return true
  }
  return !!product.createdBy && product.createdBy === me
})

function reviewTargetVersionLabel(product: MarketProduct): string {
  if (product.pendingVersion) {
    return marketVersionLabel(product.pendingVersion)
  }
  if (product.latestVersionNo !== null && product.latestVersionNo > 0) {
    const status = product.latestVersionStatus
    return status ? `v${product.latestVersionNo} · ${versionStatusLabel(status)}` : `v${product.latestVersionNo}`
  }
  return '—'
}

function reviewSubmitter(product: MarketProduct): string {
  return product.pendingVersion?.submittedBy || product.updatedBy || product.createdBy || '—'
}

async function openReview(raw: unknown): Promise<void> {
  const row = raw as MarketProduct | null | undefined
  if (!row || !canReview.value) {
    return
  }
  if (row.status !== 'PENDING_REVIEW') {
    ElMessage.warning('仅待审核产品可审核')
    return
  }
  const id = row.id
  const seq = ++reviewSeq
  reviewTargetId.value = id
  reviewVisible.value = true
  reviewProduct.value = null
  reviewError.value = ''
  reviewDecision.value = 'APPROVE'
  reviewComment.value = ''
  reviewSubmitting.value = false
  reviewLoading.value = true
  try {
    const response = await getManagedProduct(id)
    if (seq !== reviewSeq) {
      return
    }
    const product = normalizeMarketProduct(response)
    reviewProduct.value = product
    if (product.status !== 'PENDING_REVIEW') {
      reviewError.value = `产品状态已变为“${productStatusLabel(product.status)}”，当前不可审核；请刷新列表。`
    }
  } catch (error) {
    if (seq !== reviewSeq) {
      return
    }
    reviewError.value = errorText(error, '加载待审核产品失败')
    if (error instanceof HttpError && error.status === 404) {
      ElMessage.warning('产品不存在或已被删除')
      reviewVisible.value = false
      void loadProducts()
    }
  } finally {
    if (seq === reviewSeq) {
      reviewLoading.value = false
    }
  }
}

async function refreshReviewProduct(): Promise<void> {
  const product = reviewProduct.value
  if (!product || reviewTargetId.value !== product.id) {
    return
  }
  try {
    const latest = await getManagedProduct(product.id)
    if (reviewTargetId.value === product.id) {
      reviewProduct.value = normalizeMarketProduct(latest)
    }
  } catch {
    // 刷新失败时保留当前内容，由用户手动关闭/重开弹窗。
  }
}

async function submitReview(): Promise<void> {
  const product = reviewProduct.value
  if (!product || reviewSubmitting.value || reviewLoading.value) {
    return
  }
  if (!canReview.value) {
    return
  }
  if (product.status !== 'PENDING_REVIEW') {
    reviewError.value = '产品已不在待审核状态，请刷新列表后重试'
    return
  }
  if (reviewSelfBlocked.value) {
    reviewError.value = '不能审核自己创建/提交的产品（后端会返回 409）'
    return
  }
  const comment = reviewComment.value.trim()
  if (comment.length > 1024) {
    reviewError.value = '审核意见不超过 1024 个字符'
    return
  }
  const payload: ProductReviewPayload = { decision: reviewDecision.value }
  if (comment) {
    payload.comment = comment
  }
  reviewSubmitting.value = true
  reviewError.value = ''
  try {
    await reviewProductApi(product.id, payload)
    ElMessage.success(reviewDecision.value === 'APPROVE' ? '审核已通过，产品已上架' : '审核已拒绝')
    reviewVisible.value = false
    await loadProducts()
  } catch (error) {
    reviewError.value = errorText(error, '提交审核结果失败')
    if (error instanceof HttpError && (error.status === 404 || error.status === 409)) {
      void loadProducts()
      if (error.status === 404) {
        reviewVisible.value = false
        return
      }
      // 409：可能是自审批/状态已变化；刷新详情与列表，展示最新状态与服务端原因。
      await refreshReviewProduct()
    }
  } finally {
    reviewSubmitting.value = false
  }
}

function handleReviewClosed(): void {
  reviewSeq += 1
  reviewLoading.value = false
  reviewSubmitting.value = false
  reviewProduct.value = null
  reviewError.value = ''
  reviewTargetId.value = ''
}

onMounted(() => {
  if (canManage.value) {
    void loadProducts()
  }
})

// 刷新认证信息后若获得管理权限，自动加载产品列表。
watch(canManage, (allowed) => {
  if (allowed) {
    void loadProducts()
  }
})
</script>

<template>
  <div class="page">
    <el-card shadow="never" class="page-card">
      <el-alert
        v-if="!canManage"
        title="缺少产品管理权限"
        type="warning"
        :closable="false"
        show-icon
      />
      <p v-if="!canManage" class="no-permission-hint">
        产品管理列表与详情接口要求具备 market:product:create / update / submit / review / offline
        中至少一项权限；当前账号没有这些权限，页面不会请求产品列表。仅查看已上架产品请前往“产品目录”（market:product:read）。
      </p>

      <template v-if="canManage">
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
              v-model="statusFilter"
              placeholder="全部状态"
              clearable
              class="filter-select"
              @change="handleSearch"
            >
              <el-option
                v-for="option in PRODUCT_STATUS_OPTIONS"
                :key="option.value"
                :label="option.label"
                :value="option.value"
              />
            </el-select>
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
          </div>
          <div class="page-toolbar-right">
            <el-button :icon="Refresh" :loading="loading" @click="loadProducts">刷新</el-button>
            <el-button v-if="canCreate" type="primary" :icon="Plus" @click="openCreate">
              新建产品
            </el-button>
          </div>
        </div>

        <div class="status-strip">
          <el-tag size="small" effect="plain" type="info">
            草稿（DRAFT）/ 已下架（OFFLINE）可编辑并提交审核；提交生成不可变版本并进入待审核；审核通过即上架（PUBLISHED），拒绝回到草稿/下架；已上架需先下架才能重新编辑；不能审核自己创建/提交的产品。
          </el-tag>
        </div>

        <el-alert
          v-if="loadError"
          :title="loadError"
          type="error"
          :closable="false"
          show-icon
          class="load-alert"
        />

        <el-table
          v-loading="loading"
          :data="items"
          row-key="id"
          empty-text="暂无数据产品；点击“新建产品”创建草稿"
        >
          <el-table-column type="index" label="#" width="60" :index="rowIndex" />
          <el-table-column label="产品" min-width="190" show-overflow-tooltip>
            <template #default="{ row }">
              <div class="product-cell">
                <span class="product-name">{{ row.name }}</span>
                <span class="code-text">{{ row.code }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <el-tag size="small" effect="plain" :type="productStatusTag(row.status)">
                {{ productStatusLabel(row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="版本" min-width="150">
            <template #default="{ row }">
              <div class="version-cell">
                <span>{{ productVersionText(row) }}</span>
                <span class="muted-text">已发布：{{ publishedVersionText(row) }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="交付方式" width="140">
            <template #default="{ row }">
              <el-tag size="small" effect="plain" :type="deliveryModeTag(row.deliveryMode)">
                {{ deliveryModeLabel(row.deliveryMode) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="绑定数据集" min-width="160" show-overflow-tooltip>
            <template #default="{ row }">{{ productDatasetText(row) }}</template>
          </el-table-column>
          <el-table-column label="允许字段" width="90" align="center">
            <template #default="{ row }">{{ rowFieldCount(row) }}</template>
          </el-table-column>
          <el-table-column label="分类/标签" min-width="150" show-overflow-tooltip>
            <template #default="{ row }">
              <span v-if="row.category" class="category-text">{{ row.category }}</span>
              <span v-if="row.tags.length > 0" class="muted-text">
                {{ row.category ? ' · ' : '' }}{{ row.tags.join('、') }}
              </span>
              <span v-if="!row.category && row.tags.length === 0" class="muted-text">—</span>
            </template>
          </el-table-column>
          <el-table-column label="最近更新" width="170">
            <template #default="{ row }">
              <div class="version-cell">
                <span>{{ formatDateTime(row.updatedAt) }}</span>
                <span class="muted-text">by {{ row.updatedBy || '—' }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="330" fixed="right">
            <template #default="{ row }">
              <div class="row-actions">
                <el-button link type="primary" :icon="View" @click="openDetail(row)">
                  详情
                </el-button>
                <el-button
                  v-if="canEditRow(row)"
                  link
                  type="primary"
                  :icon="Edit"
                  :disabled="busyKey !== ''"
                  @click="openEdit(row)"
                >
                  编辑
                </el-button>
                <el-button
                  v-if="canSubmitRow(row)"
                  link
                  type="primary"
                  :icon="Upload"
                  :loading="busyKey === 'submit-' + row.id"
                  :disabled="busyKey !== ''"
                  @click="handleSubmit(row)"
                >
                  提交审核
                </el-button>
                <el-button
                  v-if="canReviewRow(row)"
                  link
                  type="primary"
                  :icon="CircleCheck"
                  :disabled="busyKey !== ''"
                  @click="openReview(row)"
                >
                  审核
                </el-button>
                <el-button
                  v-if="canOfflineRow(row)"
                  link
                  type="danger"
                  :icon="Bottom"
                  :loading="busyKey === 'offline-' + row.id"
                  :disabled="busyKey !== ''"
                  @click="handleOffline(row)"
                >
                  下架
                </el-button>
              </div>
            </template>
          </el-table-column>
        </el-table>

        <div class="page-pager">
          <el-pagination
            v-model:current-page="page"
            v-model:page-size="size"
            :total="total"
            :page-sizes="[10, 20, 50]"
            background
            layout="total, sizes, prev, pager, next, jumper"
            @size-change="handleSizeChange"
            @current-change="handleCurrentChange"
          />
        </div>
      </template>
    </el-card>

    <!-- 产品详情 -->
    <el-drawer
      v-model="detailVisible"
      :title="detailTarget ? `产品详情 · ${detailTarget.name}` : '产品详情'"
      size="72%"
      destroy-on-close
      @closed="handleDetailClosed"
    >
      <div v-loading="detailLoading" class="drawer-body">
        <el-alert
          v-if="detailError"
          :title="detailError"
          type="error"
          :closable="false"
          show-icon
          class="load-alert"
        />
        <template v-if="detailTarget">
          <div class="detail-head">
            <div>
              <span class="detail-title">{{ detailTarget.name }}</span>
              <span class="code-text detail-code">{{ detailTarget.code }}</span>
            </div>
            <div class="detail-tags">
              <el-tag size="small" effect="plain" :type="productStatusTag(detailTarget.status)">
                {{ productStatusLabel(detailTarget.status) }}
              </el-tag>
              <el-tag
                size="small"
                effect="plain"
                :type="deliveryModeTag(detailTarget.deliveryMode)"
              >
                {{ deliveryModeLabel(detailTarget.deliveryMode) }}
              </el-tag>
              <el-tag size="small" effect="plain" type="info">
                最新版本：{{ productVersionText(detailTarget) }}
              </el-tag>
              <el-tag size="small" effect="plain" type="info">
                已发布：{{ publishedVersionText(detailTarget) }}
              </el-tag>
            </div>
          </div>
          <p class="detail-desc">{{ detailTarget.description || '暂无产品说明' }}</p>

          <el-alert
            v-if="detailTarget.reviewComment"
            :title="`最近审核意见：${detailTarget.reviewComment}`"
            type="info"
            :closable="false"
            show-icon
            class="load-alert"
          />

          <el-descriptions :column="2" border size="small" class="detail-desc-table">
            <el-descriptions-item label="分类">
              {{ detailTarget.category || '—' }}
            </el-descriptions-item>
            <el-descriptions-item label="标签">
              <template v-if="detailTarget.tags.length">
                <el-tag
                  v-for="tag in detailTarget.tags"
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
              {{ productDatasetText(detailTarget) }}
            </el-descriptions-item>
            <el-descriptions-item label="当前定义字段数">
              {{ productFieldCount(detailTarget) }} 个
            </el-descriptions-item>
            <el-descriptions-item label="待审核版本">
              <template v-if="detailTarget.pendingVersionId">
                <span class="code-text">{{ shortId(detailTarget.pendingVersionId, 12) }}</span>
              </template>
              <span v-else class="muted-text">无</span>
            </el-descriptions-item>
            <el-descriptions-item label="已发布版本">
              <template v-if="detailTarget.publishedVersionId">
                <span class="code-text">{{ shortId(detailTarget.publishedVersionId, 12) }}</span>
              </template>
              <span v-else class="muted-text">未发布</span>
            </el-descriptions-item>
            <el-descriptions-item label="创建">
              {{ detailTarget.createdBy || '—' }} · {{ formatDateTime(detailTarget.createdAt) }}
            </el-descriptions-item>
            <el-descriptions-item label="最近更新">
              {{ detailTarget.updatedBy || '—' }} · {{ formatDateTime(detailTarget.updatedAt) }}
            </el-descriptions-item>
          </el-descriptions>

          <div class="section-title">
            当前定义允许字段（{{ detailTarget.allowedFields.length }}）
          </div>
          <el-table
            v-if="detailTarget.allowedFields.length > 0"
            :data="detailTarget.allowedFields"
            row-key="fieldId"
            border
            size="small"
            max-height="280"
          >
            <el-table-column type="index" label="#" width="55" />
            <el-table-column label="字段名" min-width="150" show-overflow-tooltip>
              <template #default="{ row }">{{ row.name }}</template>
            </el-table-column>
            <el-table-column label="数据类型" width="120" show-overflow-tooltip>
              <template #default="{ row }">{{ row.dataType || '—' }}</template>
            </el-table-column>
            <el-table-column label="说明" min-width="160" show-overflow-tooltip>
              <template #default="{ row }">{{ row.description || '—' }}</template>
            </el-table-column>
          </el-table>
          <el-empty
            v-else
            description="当前定义未返回允许字段；请编辑产品选择数据集字段"
            :image-size="60"
          />
          <div class="form-hint">
            管理详情展示当前定义（草稿态）的全部字段，不按数据策略过滤；目录详情与交付只读取已发布版本快照，并按查看者数据权限过滤/标记。
          </div>

          <div class="section-title">版本记录（{{ detailVersions.length }}）</div>
          <el-table
            v-if="detailVersions.length > 0"
            :data="detailVersions"
            border
            size="small"
            max-height="360"
          >
            <el-table-column label="版本" width="90">
              <template #default="{ row }">
                <span v-if="row.versionNo !== null">v{{ row.versionNo }}</span>
                <span v-else class="code-text">{{ shortId(row.id) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="105">
              <template #default="{ row }">
                <el-tag size="small" effect="plain" :type="versionStatusTag(row.status)">
                  {{ versionStatusLabel(row.status) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="交付方式" width="130">
              <template #default="{ row }">{{ deliveryModeLabel(row.deliveryMode) }}</template>
            </el-table-column>
            <el-table-column label="数据集" width="110">
              <template #default="{ row }">
                <span class="code-text">{{ shortId(row.datasetId) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="字段数" width="80" align="center">
              <template #default="{ row }">{{ row.fieldIds.length }}</template>
            </el-table-column>
            <el-table-column label="提交" min-width="150">
              <template #default="{ row }">
                <div class="version-cell">
                  <span>{{ row.submittedBy || '—' }}</span>
                  <span class="muted-text">{{ formatDateTime(row.submittedAt) }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="审核" min-width="150">
              <template #default="{ row }">
                <div class="version-cell">
                  <span>{{ row.reviewedBy || '—' }}</span>
                  <span class="muted-text">{{ formatDateTime(row.reviewedAt) }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="审核意见" min-width="170" show-overflow-tooltip>
              <template #default="{ row }">{{ row.reviewComment || '—' }}</template>
            </el-table-column>
          </el-table>
          <el-empty
            v-else
            description="尚未提交审核；提交后生成不可变版本快照"
            :image-size="60"
          />
          <div class="form-hint">
            已提交版本不可修改；版本字段/交付方式以快照固定。目录与交付只读取已发布版本。
          </div>
        </template>
      </div>
    </el-drawer>

    <!-- 新建 / 编辑产品 -->
    <el-dialog
      v-model="formVisible"
      :title="isEdit ? '编辑产品' : '新建产品'"
      width="860px"
      top="5vh"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <el-form
        ref="formRef"
        v-loading="formLoading"
        :model="form"
        :rules="rules"
        label-position="top"
        class="product-form"
        @submit.prevent
      >
        <el-alert
          v-if="formError"
          :title="formError"
          type="error"
          :closable="false"
          show-icon
          class="load-alert"
        />
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="产品编码" prop="code">
              <el-input
                v-model="form.code"
                :disabled="isEdit"
                placeholder="唯一标识，如 sales_order_product"
                maxlength="128"
                autocomplete="off"
              />
              <div class="form-hint">
                {{
                  isEdit
                    ? '产品编码创建后不可修改'
                    : '全局唯一，创建后不可修改；以字母或数字开头，仅含字母、数字、点、下划线或连字符'
                }}
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="产品名称" prop="name">
              <el-input v-model="form.name" placeholder="如：订单明细数据产品" maxlength="256" />
            </el-form-item>
          </el-col>
        </el-row>

        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="分类" prop="category">
              <el-input
                v-model="form.category"
                placeholder="如：经营分析（可选）"
                maxlength="128"
                autocomplete="off"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="交付方式" prop="deliveryMode">
              <el-radio-group v-model="form.deliveryMode">
                <el-radio value="API">API 在线查询</el-radio>
                <el-radio value="FILE">FILE 文件导出（CSV）</el-radio>
              </el-radio-group>
              <div class="form-hint">
                API 产品只能在线查询，FILE 产品只能导出 CSV；交付模式在提交时进入版本快照，需先下架才能修改。
              </div>
            </el-form-item>
          </el-col>
        </el-row>

        <el-form-item label="标签（可选）" prop="tags">
          <el-select
            v-model="form.tags"
            class="full-width"
            multiple
            filterable
            allow-create
            default-first-option
            :reserve-keyword="false"
            placeholder="输入标签后按回车添加，可添加多个"
          >
            <el-option v-for="tag in tagOptions" :key="tag" :label="tag" :value="tag" />
          </el-select>
          <div class="form-hint">
            最多 16 个标签，每个不超过 64 个字符，JSON 序列化后不超过 512 个字符；标签随产品保存，不进入版本快照。
          </div>
        </el-form-item>

        <el-form-item label="绑定数据集" prop="datasetId">
          <template v-if="canDatasetRead">
            <div class="dataset-row">
              <el-select
                v-model="form.datasetId"
                class="dataset-select"
                filterable
                :loading="datasetsLoading"
                placeholder="搜索并选择数据集"
                @change="handleDatasetChange"
              >
                <el-option
                  v-for="dataset in datasetOptions"
                  :key="dataset.id"
                  :label="datasetLabel(dataset)"
                  :value="dataset.id"
                />
              </el-select>
              <el-button
                :icon="Refresh"
                :loading="datasetsLoading"
                @click="loadDatasetOptions(true)"
              >
                刷新数据集
              </el-button>
            </div>
            <el-alert
              v-if="datasetsError"
              :title="datasetsError"
              type="warning"
              :closable="false"
              show-icon
              class="inline-alert"
            />
            <el-alert
              v-if="selectedDataset && selectedDataset.enabled === false"
              title="所选数据集已停用：数据集必须可查询，提交审核/发布可能失败，请先在“数据集”页启用。"
              type="warning"
              :closable="false"
              show-icon
              class="inline-alert"
            />
            <div class="form-hint">
              最多加载前 200 个数据集；数据集必须在创建/编辑保存与提交审核时均可查询（启用且基座可用），否则会被后端拒绝。停用数据集会标注“已停用”。
            </div>
          </template>
          <template v-else>
            <el-input
              v-model="form.datasetId"
              placeholder="输入数据集 UUID（当前账号无 analytics:dataset:read 权限）"
              autocomplete="off"
              @change="handleDatasetChange"
            />
            <div class="form-hint">
              当前账号没有 analytics:dataset:read 权限，无法浏览数据集列表；请直接输入数据集 UUID（须为合法 UUID）。
            </div>
          </template>
        </el-form-item>

        <el-form-item label="允许字段（至少一个）" prop="fieldIds">
          <template v-if="canDatasetRead">
            <el-select
              v-model="form.fieldIds"
              class="full-width"
              multiple
              filterable
              collapse-tags
              collapse-tags-tooltip
              :loading="fieldsLoading"
              :disabled="!form.datasetId"
              placeholder="先选择数据集，再选择允许暴露的字段"
            >
              <el-option
                v-for="field in selectableFieldOptions"
                :key="field.fieldId"
                :label="field.label"
                :value="field.fieldId"
              />
            </el-select>
            <el-alert
              v-if="fieldsError"
              :title="fieldsError"
              type="warning"
              :closable="false"
              show-icon
              class="inline-alert"
            />
            <div class="form-hint">
              字段多选，仅允许选择绑定数据集中的字段；已选 {{ form.fieldIds.length }} 个（至少 1 个、最多 200 个）。提交时字段进入不可变版本快照。已选但当前不可见的字段（数据权限隐藏/加载失败）显示为“不可见字段”，保留可避免丢失配置；后端会校验字段归属。
              <span v-if="fieldsDatasetId && fieldsDatasetId !== form.datasetId">
                字段列表仍对应切换前的数据集，请稍候或重新选择数据集。
              </span>
            </div>
          </template>
          <template v-else>
            <el-input
              v-model="manualFieldIds"
              type="textarea"
              :rows="2"
              placeholder="输入数据集字段 UUID，多个用英文逗号分隔"
              autocomplete="off"
              @change="handleManualFieldIds"
            />
            <div class="form-hint">
              当前账号没有 analytics:dataset:read 权限，无法浏览数据集字段；请直接输入至少一个字段 UUID（最多 200 个，必须属于绑定数据集）。已识别 {{ form.fieldIds.length }} 个字段 ID。
            </div>
          </template>
        </el-form-item>

        <el-form-item label="产品说明（可选）" prop="description">
          <el-input
            v-model="form.description"
            type="textarea"
            :rows="3"
            maxlength="1024"
            show-word-limit
            placeholder="说明产品用途、适用范围与使用方式"
          />
        </el-form-item>

        <el-alert
          type="info"
          :closable="false"
          show-icon
          title="提交后以版本快照固定字段与交付方式；已发布产品需先下架才能重新编辑。目录/交付只读取已发布版本；数据权限始终由后端强制，产品授权不覆盖列级 DENY/MASK。"
        />
      </el-form>
      <template #footer>
        <el-button @click="formVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="saving"
          :disabled="formLoading"
          @click="submitForm"
        >
          {{ isEdit ? '保存' : '创建草稿' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 审核弹窗 -->
    <el-dialog
      v-model="reviewVisible"
      title="审核数据产品"
      width="680px"
      top="8vh"
      :close-on-click-modal="false"
      destroy-on-close
      @closed="handleReviewClosed"
    >
      <div v-loading="reviewLoading" class="dialog-body">
        <el-alert
          v-if="reviewError"
          :title="reviewError"
          type="error"
          :closable="false"
          show-icon
          class="load-alert"
        />
        <template v-if="reviewProduct">
          <el-alert
            v-if="reviewSelfBlocked"
            title="不能审核自己创建/提交的产品"
            type="warning"
            :closable="false"
            show-icon
            class="load-alert"
          >
            产品创建人或待审核版本提交人与当前登录账号（{{ currentUsername || '—' }}）相同，后端会以
            409 拒绝自审批；请由其他具备 market:product:review 权限的用户审核。
          </el-alert>
          <el-descriptions :column="2" border size="small" class="review-desc">
            <el-descriptions-item label="产品">
              {{ reviewProduct.name }}（{{ reviewProduct.code }}）
            </el-descriptions-item>
            <el-descriptions-item label="当前状态">
              <el-tag size="small" effect="plain" :type="productStatusTag(reviewProduct.status)">
                {{ productStatusLabel(reviewProduct.status) }}
              </el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="待审核/最新版本">
              {{ reviewTargetVersionLabel(reviewProduct) }}
            </el-descriptions-item>
            <el-descriptions-item label="提交人">
              {{ reviewSubmitter(reviewProduct) }}
            </el-descriptions-item>
            <el-descriptions-item label="交付方式">
              {{ deliveryModeLabel(reviewProduct.deliveryMode) }}
            </el-descriptions-item>
            <el-descriptions-item label="允许字段">
              {{ productFieldCount(reviewProduct) }} 个（版本快照）
            </el-descriptions-item>
            <el-descriptions-item label="数据集" :span="2">
              {{ productDatasetText(reviewProduct) }}
            </el-descriptions-item>
            <el-descriptions-item v-if="reviewProduct.reviewComment" label="最近审核意见" :span="2">
              {{ reviewProduct.reviewComment }}
            </el-descriptions-item>
          </el-descriptions>

          <div class="review-fields">
            <div class="review-fields-title">
              允许字段（{{ reviewProduct.allowedFields.length }}）
            </div>
            <div class="review-field-list">
              <el-tag
                v-for="field in reviewProduct.allowedFields"
                :key="field.fieldId"
                size="small"
                effect="plain"
                class="field-tag"
              >
                {{ field.name }}
              </el-tag>
              <span v-if="reviewProduct.allowedFields.length === 0" class="muted-text">
                当前定义未返回允许字段
              </span>
            </div>
            <div class="form-hint">
              批准后目录与交付以该待审核版本快照为准；数据权限仍在交付时由后端强制（DENY 拒绝、MASK 脱敏）。
            </div>
          </div>

          <el-form label-position="top" class="review-form" @submit.prevent>
            <el-form-item label="审核结论">
              <el-radio-group v-model="reviewDecision" :disabled="reviewSubmitting">
                <el-radio value="APPROVE">通过并上架</el-radio>
                <el-radio value="REJECT">拒绝</el-radio>
              </el-radio-group>
            </el-form-item>
            <el-form-item label="审核意见（可选）">
              <el-input
                v-model="reviewComment"
                type="textarea"
                :rows="3"
                maxlength="1024"
                show-word-limit
                placeholder="可选；填写审核意见或拒绝原因"
              />
            </el-form-item>
          </el-form>

          <el-alert
            :title="
              reviewDecision === 'APPROVE'
                ? '通过即上架：待审核版本成为已发布版本，原已发布版本标记为 SUPERSEDED，目录立即可见。'
                : '拒绝：待审核版本标记为 REJECTED；无历史发布版本回到草稿（DRAFT），有历史发布版本回到下架（OFFLINE）。'
            "
            type="info"
            :closable="false"
            show-icon
          />
        </template>
      </div>
      <template #footer>
        <el-button @click="reviewVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="reviewSubmitting"
          :disabled="
            reviewLoading ||
            !reviewProduct ||
            reviewSelfBlocked ||
            reviewProduct.status !== 'PENDING_REVIEW'
          "
          @click="submitReview"
        >
          {{ reviewDecision === 'APPROVE' ? '通过并上架' : '拒绝' }}
        </el-button>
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

.status-strip {
  margin-bottom: 10px;
}

.filter-select {
  width: 160px;
}

.product-cell,
.version-cell {
  display: flex;
  flex-direction: column;
  min-width: 0;
  gap: 2px;
}

.product-name {
  overflow: hidden;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.version-cell .muted-text {
  line-height: 1.3;
}

.category-text {
  font-weight: 500;
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 2px;
}

.drawer-body {
  min-height: 120px;
}

.detail-head {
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

.detail-code {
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

.product-form :deep(.el-form-item) {
  margin-bottom: 20px;
}

.inline-alert {
  width: 100%;
  margin-top: 8px;
}

.dataset-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  width: 100%;
}

.dataset-select {
  flex: 1;
  min-width: 280px;
}

.dialog-body {
  min-height: 100px;
}

.review-desc {
  margin-bottom: 14px;
}

.review-fields {
  margin-bottom: 14px;
}

.review-fields-title {
  margin-bottom: 6px;
  font-size: 13px;
  font-weight: 600;
}

.review-field-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  max-height: 96px;
  margin-bottom: 4px;
  overflow-y: auto;
}

.field-tag {
  margin: 0;
}

.review-form {
  margin-bottom: 6px;
}
</style>
