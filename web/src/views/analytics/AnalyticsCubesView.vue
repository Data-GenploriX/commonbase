<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import {
  ArrowLeft,
  ArrowRight,
  Delete,
  Edit,
  Plus,
  Refresh,
  Search,
  View,
} from '@element-plus/icons-vue'

import {
  createCube,
  deleteCube,
  getDataset,
  getCube,
  listDatasets,
  listCubes,
  queryCube,
  updateCube,
} from '@/api/analytics'
import { HttpError } from '@/api/http'
import FilterEditor from '@/components/FilterEditor.vue'
import { useAuth } from '@/stores/auth'
import type {
  AnalyticsFilter,
  CubeAggregation,
  CubeCreatePayload,
  CubeDetailView,
  CubeDimensionInput,
  CubeMeasureInput,
  CubeUpdatePayload,
  CubeView,
  DatasetFieldView,
  DatasetView,
  FilterFieldOption,
  QueryResultView,
} from '@/types/analytics'
import {
  CUBE_AGGREGATION_OPTIONS,
  aggregationLabel,
  aliasByteLimitError,
  buildApiFilters,
  buildTableRows,
  fieldOptionLabel,
  formatCellValue,
  normalizeQueryResult,
  shortId,
  validateFilterRows,
} from '@/utils/analytics'
import { errorText, showErrorMessage } from '@/utils/feedback'
import { formatDateTime } from '@/utils/format'
import { createLatestRequest, runLatest } from '@/utils/latestRequest'

const auth = useAuth()

const canRead = computed(() => auth.hasPermission('analytics:cube:read'))
const canCreate = computed(() => auth.hasPermission('analytics:cube:create'))
const canUpdate = computed(() => auth.hasPermission('analytics:cube:update'))
const canDelete = computed(() => auth.hasPermission('analytics:cube:delete'))
const canQuery = computed(() => auth.hasPermission('analytics:cube:query'))
const canDatasetRead = computed(() => auth.hasPermission('analytics:dataset:read'))

/* ---------------- Cube 列表 ---------------- */

const keyword = ref('')
const enabledFilter = ref('')
const page = ref(1)
const size = ref(20)
const total = ref(0)
const items = ref<CubeView[]>([])
const loading = ref(false)
const loadError = ref('')
const listRequest = createLatestRequest()
const cubeDeletingId = ref<string | null>(null)

function rowIndex(index: number): number {
  return (page.value - 1) * size.value + index + 1
}

async function loadCubes(): Promise<void> {
  if (!canRead.value) {
    return
  }
  await runLatest(
    listRequest,
    {
      onStart: () => {
        loading.value = true
        loadError.value = ''
      },
      onSuccess: (result) => {
        items.value = Array.isArray(result.items) ? result.items : []
        total.value = typeof result.total === 'number' ? result.total : items.value.length
        if (typeof result.page === 'number' && result.page > 0) {
          page.value = result.page
        }
        if (typeof result.size === 'number' && result.size > 0) {
          size.value = result.size
        }
      },
      onError: (error) => {
        loadError.value = errorText(error, '加载 Cube 列表失败')
      },
      onSettled: () => {
        loading.value = false
      },
    },
    () =>
      listCubes({
        page: page.value,
        size: size.value,
        keyword: keyword.value.trim() || undefined,
        enabled:
          enabledFilter.value === 'true'
            ? true
            : enabledFilter.value === 'false'
              ? false
              : undefined,
      }),
  )
}

function handleSearch(): void {
  page.value = 1
  void loadCubes()
}

function handleReset(): void {
  keyword.value = ''
  enabledFilter.value = ''
  page.value = 1
  void loadCubes()
}

function handleSizeChange(): void {
  page.value = 1
  void loadCubes()
}

function handleCurrentChange(): void {
  void loadCubes()
}

/* ---------------- 数据集选项与字段 ---------------- */

const datasetOptions = ref<DatasetView[]>([])
const datasetOptionsLoading = ref(false)
const datasetOptionsError = ref('')
const datasetOptionsRequest = createLatestRequest()

async function loadDatasetOptions(): Promise<void> {
  // 无 cube:read 时页面不可进入，也不得请求数据集列表（task-35）。
  if (!canRead.value || !canDatasetRead.value) {
    return
  }
  await runLatest(
    datasetOptionsRequest,
    {
      onStart: () => {
        datasetOptionsLoading.value = true
        datasetOptionsError.value = ''
      },
      onSuccess: (result) => {
        datasetOptions.value = Array.isArray(result.items) ? result.items : []
      },
      onError: (error) => {
        datasetOptionsError.value = errorText(error, '加载数据集列表失败')
        datasetOptions.value = []
      },
      onSettled: () => {
        datasetOptionsLoading.value = false
      },
    },
    () => listDatasets({ page: 1, size: 200 }),
  )
}

async function fetchDatasetFields(datasetId: string): Promise<DatasetFieldView[]> {
  if (!datasetId || !canRead.value || !canDatasetRead.value) {
    return []
  }
  const detail = await getDataset(datasetId)
  return Array.isArray(detail.fields) ? detail.fields : []
}

/* ---------------- 新建 / 编辑 Cube ---------------- */

type FormMode = 'create' | 'edit'

interface DraftDimension {
  key: number
  id?: string
  name: string
  fieldId: string
  description: string
}

interface DraftMeasure {
  key: number
  id?: string
  name: string
  fieldId: string
  aggregation: CubeAggregation
  description: string
}

const formVisible = ref(false)
const formMode = ref<FormMode>('create')
const editingId = ref<string | null>(null)
const formRef = ref<FormInstance>()
const formLoading = ref(false)
const saving = ref(false)
const isEdit = computed(() => formMode.value === 'edit')
const form = reactive({
  code: '',
  name: '',
  description: '',
  enabled: true,
  datasetId: '',
})
const cubeFormDetail = ref<CubeDetailView | null>(null)
const datasetFields = ref<DatasetFieldView[]>([])
const datasetFieldsLoading = ref(false)
const datasetFieldsRequest = createLatestRequest()
const datasetFieldsError = ref('')
const draftDimensions = ref<DraftDimension[]>([])
const draftMeasures = ref<DraftMeasure[]>([])
let editSeq = 0
let draftKey = 0

const rules = computed<FormRules>(() => ({
  code: isEdit.value
    ? []
    : [
        { required: true, message: '请输入 Cube 编码', trigger: 'blur' },
        { max: 128, message: 'Cube 编码不超过 128 个字符', trigger: 'blur' },
      ],
  name: [
    { required: true, message: '请输入 Cube 名称', trigger: 'blur' },
    { max: 256, message: 'Cube 名称不超过 256 个字符', trigger: 'blur' },
  ],
  datasetId: [{ required: !isEdit.value, message: '请选择数据集', trigger: 'change' }],
}))

function knownFieldName(fieldId: string): string | null {
  const detail = cubeFormDetail.value
  if (!detail) {
    return null
  }
  return (
    detail.dimensions.find((item) => item.fieldId === fieldId)?.fieldName ||
    detail.measures.find((item) => item.fieldId === fieldId)?.fieldName ||
    null
  )
}

const cubeFormFieldOptions = computed<FilterFieldOption[]>(() => {
  const options: FilterFieldOption[] = []
  const known = new Set<string>()
  for (const field of datasetFields.value) {
    known.add(field.id)
    options.push({ value: field.id, label: fieldOptionLabel(field), dataType: field.dataType })
  }
  const addUnknown = (fieldId: string): void => {
    if (!fieldId || known.has(fieldId)) {
      return
    }
    known.add(fieldId)
    const name = knownFieldName(fieldId)
    options.push({
      value: fieldId,
      // Cube 详情可能因字段被数据权限隐藏而返回 null/空 fieldName，使用 fieldId 短码占位。
      label: name ? `${name}（当前已配置字段）` : `字段（${shortId(fieldId)}）`,
    })
  }
  for (const item of draftDimensions.value) {
    addUnknown(item.fieldId)
  }
  for (const item of draftMeasures.value) {
    addUnknown(item.fieldId)
  }
  return options
})

function resetFormToDefaults(): void {
  form.code = ''
  form.name = ''
  form.description = ''
  form.enabled = true
  form.datasetId = ''
  cubeFormDetail.value = null
  datasetFields.value = []
  datasetFieldsError.value = ''
  datasetFieldsRequest.invalidate()
  datasetFieldsLoading.value = false
  draftDimensions.value = []
  draftMeasures.value = []
}

async function loadDatasetFieldsForForm(datasetId: string): Promise<void> {
  const token = datasetFieldsRequest.begin()
  datasetFields.value = []
  datasetFieldsError.value = ''
  datasetFieldsLoading.value = false
  if (!datasetId) {
    return
  }
  if (!canDatasetRead.value) {
    datasetFieldsError.value =
      '缺少 analytics:dataset:read 权限，无法加载数据集字段；已有维度/指标可以保留，但新增字段不可选。'
    return
  }
  datasetFieldsLoading.value = true
  try {
    const fields = await fetchDatasetFields(datasetId)
    if (!datasetFieldsRequest.isCurrent(token)) {
      return
    }
    datasetFields.value = fields
  } catch (error) {
    if (!datasetFieldsRequest.isCurrent(token)) {
      return
    }
    datasetFieldsError.value = errorText(error, '加载数据集字段失败')
  } finally {
    if (datasetFieldsRequest.isCurrent(token)) {
      datasetFieldsLoading.value = false
    }
  }
}

async function handleFormDatasetChange(datasetId: string): Promise<void> {
  if (isEdit.value) {
    return
  }
  draftDimensions.value = []
  draftMeasures.value = []
  await loadDatasetFieldsForForm(datasetId)
}

function openCreate(): void {
  if (!canCreate.value || !canDatasetRead.value) {
    return
  }
  editSeq += 1
  formLoading.value = false
  formMode.value = 'create'
  editingId.value = null
  resetFormToDefaults()
  formVisible.value = true
  if (datasetOptions.value.length === 0) {
    void loadDatasetOptions()
  }
  void nextTick(() => formRef.value?.clearValidate())
}

function fillFormFromCube(cube: CubeDetailView): void {
  form.code = cube.code
  form.name = cube.name
  form.description = cube.description ?? ''
  form.enabled = cube.enabled !== false
  form.datasetId = cube.datasetId ?? ''
  cubeFormDetail.value = cube
  draftDimensions.value = (cube.dimensions ?? []).map((item) => ({
    key: ++draftKey,
    id: item.id,
    name: item.name,
    fieldId: item.fieldId,
    description: item.description ?? '',
  }))
  draftMeasures.value = (cube.measures ?? []).map((item) => ({
    key: ++draftKey,
    id: item.id,
    name: item.name,
    fieldId: item.fieldId,
    aggregation: (item.aggregation as CubeAggregation) || 'SUM',
    description: item.description ?? '',
  }))
}

async function openEdit(rawRow: unknown): Promise<void> {
  const row = rawRow as CubeView
  const seq = ++editSeq
  formMode.value = 'edit'
  editingId.value = row.id
  resetFormToDefaults()
  form.code = row.code
  form.name = row.name
  form.description = row.description ?? ''
  form.enabled = row.enabled !== false
  form.datasetId = row.datasetId
  formVisible.value = true
  formLoading.value = true
  try {
    const latest = await getCube(row.id)
    if (seq !== editSeq || formMode.value !== 'edit' || editingId.value !== row.id) {
      return
    }
    fillFormFromCube(latest)
    await loadDatasetFieldsForForm(latest.datasetId)
    if (seq !== editSeq) {
      return
    }
    void nextTick(() => formRef.value?.clearValidate())
  } catch (error) {
    if (seq !== editSeq) {
      return
    }
    showErrorMessage(error, '加载 Cube 详情失败')
    formVisible.value = false
    await loadCubes()
  } finally {
    if (seq === editSeq) {
      formLoading.value = false
    }
  }
}

function addDimension(): void {
  draftKey += 1
  draftDimensions.value.push({
    key: draftKey,
    name: '',
    fieldId: '',
    description: '',
  })
}

function removeDimension(index: number): void {
  draftDimensions.value.splice(index, 1)
}

function addMeasure(): void {
  draftKey += 1
  draftMeasures.value.push({
    key: draftKey,
    name: '',
    fieldId: '',
    aggregation: 'SUM',
    description: '',
  })
}

function removeMeasure(index: number): void {
  draftMeasures.value.splice(index, 1)
}

function validateCubeForm(): string | null {
  if (draftDimensions.value.length === 0 && draftMeasures.value.length === 0) {
    return '至少配置一个维度或指标'
  }
  const names = new Set<string>()
  for (let index = 0; index < draftDimensions.value.length; index += 1) {
    const item = draftDimensions.value[index]
    const name = item.name.trim()
    if (!name) {
      return `第 ${index + 1} 个维度缺少名称`
    }
    const nameError = aliasByteLimitError(name, `维度名称「${name}」`)
    if (nameError) {
      return nameError
    }
    if (!item.fieldId) {
      return `维度「${name}」缺少来源字段`
    }
    if (names.has(name)) {
      return `维度/指标名称重复：${name}`
    }
    names.add(name)
  }
  for (let index = 0; index < draftMeasures.value.length; index += 1) {
    const item = draftMeasures.value[index]
    const name = item.name.trim()
    if (!name) {
      return `第 ${index + 1} 个指标缺少名称`
    }
    const nameError = aliasByteLimitError(name, `指标名称「${name}」`)
    if (nameError) {
      return nameError
    }
    if (!item.fieldId) {
      return `指标「${name}」缺少来源字段`
    }
    if (!item.aggregation) {
      return `指标「${name}」缺少聚合方式`
    }
    if (names.has(name)) {
      return `维度/指标名称重复：${name}`
    }
    names.add(name)
  }
  return null
}

function cleanId<T extends { id?: string }>(item: T): T {
  if (item.id) {
    return item
  }
  const copy: T = { ...item }
  delete copy.id
  return copy
}

async function submitForm(): Promise<void> {
  const instance = formRef.value
  if (!instance || saving.value || formLoading.value) {
    return
  }
  const valid = await instance.validate().catch(() => false)
  if (!valid) {
    return
  }
  const validationError = validateCubeForm()
  if (validationError) {
    ElMessage.error(validationError)
    return
  }
  const dimensions: CubeDimensionInput[] = draftDimensions.value.map((item) =>
    cleanId({
      ...(item.id ? { id: item.id } : {}),
      name: item.name.trim(),
      fieldId: item.fieldId,
      description: item.description.trim(),
    }),
  )
  const measures: CubeMeasureInput[] = draftMeasures.value.map((item) =>
    cleanId({
      ...(item.id ? { id: item.id } : {}),
      name: item.name.trim(),
      fieldId: item.fieldId,
      aggregation: item.aggregation,
      description: item.description.trim(),
    }),
  )
  saving.value = true
  try {
    if (formMode.value === 'create') {
      const payload: CubeCreatePayload = {
        code: form.code.trim(),
        name: form.name.trim(),
        description: form.description.trim(),
        datasetId: form.datasetId,
        enabled: form.enabled,
        dimensions,
        measures,
      }
      await createCube(payload)
      ElMessage.success('Cube 已创建')
    } else if (editingId.value) {
      const payload: CubeUpdatePayload = {
        name: form.name.trim(),
        description: form.description.trim(),
        enabled: form.enabled,
        dimensions,
        measures,
      }
      await updateCube(editingId.value, payload)
      ElMessage.success('Cube 已更新')
    }
    formVisible.value = false
    await loadCubes()
  } catch (error) {
    showErrorMessage(error, '保存 Cube 失败')
    if (error instanceof HttpError && (error.status === 409 || error.status === 404)) {
      await loadCubes()
    }
  } finally {
    saving.value = false
  }
}

async function handleDelete(rawRow: unknown): Promise<void> {
  const row = rawRow as CubeView
  if (cubeDeletingId.value !== null) {
    return
  }
  // 确认框前先占用删除锁，避免确认期间重复点击并发删除。
  cubeDeletingId.value = row.id
  try {
    try {
      await ElMessageBox.confirm(
        `删除 Cube「${row.name || row.code}」会同时删除其维度与指标；被仪表盘组件引用时会被拒绝（409）。确认删除？`,
        '删除 Cube',
        { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    await deleteCube(row.id)
    ElMessage.success('Cube 已删除')
    if (items.value.length === 1 && page.value > 1) {
      page.value -= 1
    }
    await loadCubes()
  } catch (error) {
    showErrorMessage(error, '删除 Cube 失败')
    if (error instanceof HttpError && (error.status === 409 || error.status === 404)) {
      await loadCubes()
    }
  } finally {
    cubeDeletingId.value = null
  }
}

/* ---------------- 查询预览抽屉 ---------------- */

const previewVisible = ref(false)
const previewCube = ref<CubeDetailView | null>(null)
const previewLoading = ref(false)
const previewError = ref('')
const previewDatasetFields = ref<DatasetFieldView[]>([])
const previewDimensionIds = ref<string[]>([])
const previewMeasureIds = ref<string[]>([])
const previewFilters = ref<AnalyticsFilter[]>([])
const previewPage = ref(1)
const previewSize = ref(50)
const previewResult = ref<QueryResultView | null>(null)
const previewQueryLoading = ref(false)
const previewQueryError = ref('')
let previewSeq = 0
let previewQuerySeq = 0

const previewSizeOptions = [20, 50, 100, 200]

const previewDimensionOptions = computed(() => previewCube.value?.dimensions ?? [])
const previewMeasureOptions = computed(() => previewCube.value?.measures ?? [])

const previewFilterFieldOptions = computed<FilterFieldOption[]>(() => {
  const options: FilterFieldOption[] = []
  const known = new Set<string>()
  if (previewDatasetFields.value.length > 0) {
    for (const field of previewDatasetFields.value) {
      known.add(field.id)
      options.push({
        value: field.id,
        label: fieldOptionLabel(field),
        dataType: field.dataType,
      })
    }
  } else if (previewCube.value) {
    const add = (fieldId: string, label: string): void => {
      if (fieldId && !known.has(fieldId)) {
        known.add(fieldId)
        options.push({ value: fieldId, label })
      }
    }
    for (const dim of previewCube.value.dimensions) {
      add(dim.fieldId, `${dim.name}（${dim.fieldName || shortId(dim.fieldId)}）`)
    }
    for (const measure of previewCube.value.measures) {
      add(measure.fieldId, `${measure.name}（${measure.fieldName || shortId(measure.fieldId)}）`)
    }
  }
  for (const filter of previewFilters.value) {
    if (filter.fieldId && !known.has(filter.fieldId)) {
      known.add(filter.fieldId)
      options.push({ value: filter.fieldId, label: `不可见字段（${shortId(filter.fieldId)}）` })
    }
  }
  return options
})

const previewFieldTypeSources = computed<Array<{ id: string; dataType?: string | null }>>(() => {
  if (previewDatasetFields.value.length > 0) {
    return previewDatasetFields.value.map((field) => ({
      id: field.id,
      dataType: field.dataType,
    }))
  }
  const map = new Map<string, { id: string; dataType?: string | null }>()
  for (const item of [...previewDimensionOptions.value, ...previewMeasureOptions.value]) {
    if (!map.has(item.fieldId)) {
      map.set(item.fieldId, { id: item.fieldId, dataType: null })
    }
  }
  return Array.from(map.values())
})

const previewTableColumns = computed(() =>
  (previewResult.value?.columns ?? []).map((column, index) => ({
    ...column,
    prop: `c${index}`,
  })),
)
const previewTableRows = computed(() => buildTableRows(previewResult.value?.rows ?? []))
const previewHasResult = computed(() => previewResult.value !== null)
const previewCanGoNext = computed(
  () =>
    previewHasResult.value &&
    previewResult.value?.truncated === true &&
    (previewResult.value?.rows?.length ?? 0) > 0 &&
    !previewQueryLoading.value,
)

function resetPreviewQueryState(): void {
  previewQuerySeq += 1
  previewQueryLoading.value = false
  previewResult.value = null
  previewQueryError.value = ''
  previewPage.value = 1
  previewFilters.value = []
}

async function runPreviewQuery(targetPage = 1): Promise<void> {
  const cube = previewCube.value
  if (!cube || !canQuery.value) {
    return
  }
  if (previewDimensionIds.value.length === 0 && previewMeasureIds.value.length === 0) {
    ElMessage.error('查询预览至少选择一个维度或指标')
    return
  }
  const filterError = validateFilterRows(previewFilters.value)
  if (filterError) {
    ElMessage.error(filterError)
    return
  }
  const seq = ++previewQuerySeq
  const cubeId = cube.id
  previewQueryLoading.value = true
  previewQueryError.value = ''
  try {
    const response = await queryCube(cubeId, {
      dimensions: [...previewDimensionIds.value],
      measures: [...previewMeasureIds.value],
      filters: buildApiFilters(previewFilters.value, previewFieldTypeSources.value),
      page: targetPage,
      size: previewSize.value,
    })
    if (seq !== previewQuerySeq || previewCube.value?.id !== cubeId) {
      return
    }
    const normalized = normalizeQueryResult(response)
    previewResult.value = normalized
    previewPage.value = normalized.page || targetPage
    if (normalized.size > 0) {
      previewSize.value = normalized.size
    }
  } catch (error) {
    if (seq !== previewQuerySeq || previewCube.value?.id !== cubeId) {
      return
    }
    previewResult.value = null
    previewQueryError.value = errorText(error, 'Cube 查询失败')
  } finally {
    if (seq === previewQuerySeq) {
      previewQueryLoading.value = false
    }
  }
}

async function openPreview(rawRow: unknown): Promise<void> {
  const row = rawRow as CubeView
  if (!canQuery.value) {
    ElMessage.warning('缺少 analytics:cube:query 权限')
    return
  }
  const seq = ++previewSeq
  previewCube.value = null
  previewDatasetFields.value = []
  previewLoading.value = true
  previewError.value = ''
  previewDimensionIds.value = []
  previewMeasureIds.value = []
  resetPreviewQueryState()
  previewVisible.value = true
  try {
    const detail = await getCube(row.id)
    if (seq !== previewSeq) {
      return
    }
    previewCube.value = detail
    previewDimensionIds.value = (detail.dimensions ?? []).map((item) => item.id)
    previewMeasureIds.value = (detail.measures ?? []).map((item) => item.id)
    if (canDatasetRead.value) {
      try {
        previewDatasetFields.value = await fetchDatasetFields(detail.datasetId)
      } catch {
        previewDatasetFields.value = []
      }
    }
    if (seq !== previewSeq) {
      return
    }
    previewLoading.value = false
    await runPreviewQuery(1)
  } catch (error) {
    if (seq !== previewSeq) {
      return
    }
    previewError.value = errorText(error, '加载 Cube 详情失败')
  } finally {
    if (seq === previewSeq) {
      previewLoading.value = false
    }
  }
}

function handlePreviewDrawerClosed(): void {
  previewSeq += 1
  previewQuerySeq += 1
  previewCube.value = null
  previewDatasetFields.value = []
  previewLoading.value = false
  previewError.value = ''
  previewResult.value = null
  previewQueryError.value = ''
  previewQueryLoading.value = false
  previewFilters.value = []
  previewDimensionIds.value = []
  previewMeasureIds.value = []
}

function previewPrev(): void {
  if (previewPage.value <= 1 || previewQueryLoading.value) {
    return
  }
  void runPreviewQuery(previewPage.value - 1)
}

function previewNext(): void {
  if (!previewCanGoNext.value) {
    return
  }
  void runPreviewQuery(previewPage.value + 1)
}

function handlePreviewSizeChange(): void {
  previewPage.value = 1
  if (previewHasResult.value) {
    void runPreviewQuery(1)
  }
}

onMounted(() => {
  if (canRead.value) {
    void loadCubes()
  }
  if (canRead.value && canDatasetRead.value) {
    void loadDatasetOptions()
  }
})

// 刷新认证信息后若获得读取权限，自动加载 Cube 列表与数据集选项。
watch(canRead, (allowed) => {
  if (allowed) {
    void loadCubes()
    if (canDatasetRead.value) {
      void loadDatasetOptions()
    }
  }
})
watch(canDatasetRead, (allowed) => {
  if (allowed && canRead.value) {
    void loadDatasetOptions()
  }
})
</script>

<template>
  <div class="page">
    <el-card shadow="never" class="page-card">
      <el-alert
        v-if="!canRead"
        title="缺少 analytics:cube:read 权限"
        type="warning"
        :closable="false"
        show-icon
      />
      <p v-if="!canRead" class="no-permission-hint">
        当前账号没有查看多维模型（Cube）的权限，页面不会请求 Cube 列表。请联系管理员分配
        analytics:cube:read 权限，然后刷新认证信息或重新进入本页。
      </p>

      <div v-if="canRead" class="page-toolbar">
        <div class="page-toolbar-left">
          <el-input
            v-model="keyword"
            placeholder="搜索编码或名称"
            clearable
            :prefix-icon="Search"
            class="page-search"
            @keyup.enter="handleSearch"
            @clear="handleSearch"
          />
          <el-select
            v-model="enabledFilter"
            placeholder="全部状态"
            clearable
            class="filter-select"
            @change="handleSearch"
          >
            <el-option label="启用" value="true" />
            <el-option label="停用" value="false" />
          </el-select>
          <el-button type="primary" :icon="Search" @click="handleSearch">查询</el-button>
          <el-button @click="handleReset">重置</el-button>
          <span class="muted-text">Cube 绑定数据集，配置维度/指标聚合；查询预览走引擎权限与脱敏</span>
        </div>
        <div class="page-toolbar-right">
          <el-button :icon="Refresh" :loading="loading" @click="loadCubes">刷新</el-button>
          <el-button
            v-if="canCreate"
            type="primary"
            :icon="Plus"
            :disabled="!canDatasetRead"
            :title="canDatasetRead ? '' : '缺少 analytics:dataset:read 权限，无法加载数据集与字段'"
            @click="openCreate"
          >
            新建 Cube
          </el-button>
        </div>
      </div>

      <el-alert
        v-if="canRead && canCreate && !canDatasetRead"
        title="缺少 analytics:dataset:read 权限，无法加载数据集及其字段，因此不能新建 Cube。"
        type="info"
        :closable="false"
        show-icon
        class="load-alert"
      />
      <el-alert
        v-if="canRead && loadError"
        :title="loadError"
        type="error"
        :closable="false"
        show-icon
        class="load-alert"
      />

      <el-table
        v-if="canRead"
        v-loading="loading"
        :data="items"
        row-key="id"
        empty-text="暂无 Cube"
      >
        <el-table-column type="index" label="#" width="60" :index="rowIndex" />
        <el-table-column label="编码" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="code-text">{{ row.code }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="name" label="名称" min-width="140" show-overflow-tooltip />
        <el-table-column label="数据集" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">{{ row.datasetName || shortId(row.datasetId) }}</template>
        </el-table-column>
        <el-table-column label="维度" width="80" align="center">
          <template #default="{ row }">{{ row.dimensionCount ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="指标" width="80" align="center">
          <template #default="{ row }">{{ row.measureCount ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="启用" width="80" align="center">
          <template #default="{ row }">
            <el-tag size="small" effect="plain" :type="row.enabled ? 'success' : 'info'">
              {{ row.enabled ? '启用' : '停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="描述" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">{{ row.description || '—' }}</template>
        </el-table-column>
        <el-table-column label="更新时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="220" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button
                v-if="canQuery"
                link
                type="primary"
                :icon="View"
                @click="openPreview(row)"
              >
                查询预览
              </el-button>
              <el-button
                v-if="canUpdate"
                link
                type="primary"
                :icon="Edit"
                @click="openEdit(row)"
              >
                编辑
              </el-button>
              <el-button
                v-if="canDelete"
                link
                type="danger"
                :icon="Delete"
                @click="handleDelete(row)"
              >
                删除
              </el-button>
            </div>
          </template>
        </el-table-column>
      </el-table>

      <div v-if="canRead" class="page-pager">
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
    </el-card>

    <!-- 新建 / 编辑 Cube -->
    <el-dialog
      v-model="formVisible"
      :title="isEdit ? '编辑 Cube' : '新建 Cube'"
      width="920px"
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
        class="cube-form"
        @submit.prevent
      >
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="Cube 编码" prop="code">
              <el-input
                v-model="form.code"
                :disabled="isEdit"
                placeholder="唯一标识，如 orders_cube"
                maxlength="128"
                autocomplete="off"
              />
              <div class="form-hint">
                {{ isEdit ? 'Cube 编码创建后不可修改' : '全局唯一，创建后不可修改' }}
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="Cube 名称" prop="name">
              <el-input v-model="form.name" placeholder="如：订单分析" maxlength="256" />
            </el-form-item>
          </el-col>
        </el-row>

        <el-row :gutter="16">
          <el-col :span="16">
            <el-form-item label="绑定数据集" prop="datasetId">
              <el-select
                v-model="form.datasetId"
                class="full-width"
                filterable
                :disabled="isEdit"
                :loading="datasetOptionsLoading"
                placeholder="选择数据集"
                @change="handleFormDatasetChange"
              >
                <el-option
                  v-for="dataset in datasetOptions"
                  :key="dataset.id"
                  :label="`${dataset.name}（${dataset.code}）${dataset.enabled ? '' : ' · 停用'}`"
                  :value="dataset.id"
                />
              </el-select>
              <div class="form-hint">
                <template v-if="isEdit">
                  {{ isEdit ? 'Cube 绑定的数据集创建后不可修改' : '' }}
                  <template v-if="cubeFormDetail?.datasetName">
                    当前数据集：{{ cubeFormDetail.datasetName }}
                  </template>
                </template>
                <template v-else>
                  维度/指标字段必须属于绑定的数据集；字段来自数据集详情（受当前账号数据权限过滤）
                </template>
              </div>
              <el-alert
                v-if="datasetOptionsError"
                :title="datasetOptionsError"
                type="error"
                :closable="false"
                show-icon
                class="dialog-alert"
              />
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="启用">
              <el-switch v-model="form.enabled" />
              <div class="form-hint">停用后仪表盘不可查询</div>
            </el-form-item>
          </el-col>
        </el-row>

        <el-form-item label="描述">
          <el-input
            v-model="form.description"
            type="textarea"
            :rows="2"
            maxlength="1024"
            show-word-limit
            placeholder="可选，说明 Cube 用途"
          />
        </el-form-item>

        <el-alert
          v-if="datasetFieldsError"
          :title="datasetFieldsError"
          type="warning"
          :closable="false"
          show-icon
          class="dialog-alert"
        />

        <div class="section-head">
          <span class="section-title">维度（dimensions）</span>
          <el-button
            size="small"
            :icon="Plus"
            :disabled="cubeFormFieldOptions.length === 0"
            @click="addDimension"
          >
            添加维度
          </el-button>
        </div>
        <div v-if="draftDimensions.length === 0" class="muted-text draft-empty">
          暂无维度；维度用于 GROUP BY 分组。
        </div>
        <div v-for="(item, index) in draftDimensions" :key="item.key" class="draft-row">
          <el-row :gutter="10">
            <el-col :span="6">
              <el-input v-model="item.name" placeholder="维度名称（输出名，≤63 字节）" maxlength="63" />
            </el-col>
            <el-col :span="10">
              <el-select
                v-model="item.fieldId"
                class="full-width"
                filterable
                :loading="datasetFieldsLoading"
                placeholder="来源字段"
              >
                <el-option
                  v-for="option in cubeFormFieldOptions"
                  :key="option.value"
                  :label="option.label"
                  :value="option.value"
                />
              </el-select>
            </el-col>
            <el-col :span="6">
              <el-input v-model="item.description" placeholder="说明（可选）" maxlength="1024" />
            </el-col>
            <el-col :span="2" class="draft-op">
              <el-button link type="danger" :icon="Delete" @click="removeDimension(index)">
                移除
              </el-button>
            </el-col>
          </el-row>
          <div v-if="item.id" class="form-hint">维度 ID：<span class="code-text">{{ item.id }}</span></div>
        </div>

        <div class="section-head measure-head">
          <span class="section-title">指标（measures）</span>
          <el-button
            size="small"
            :icon="Plus"
            :disabled="cubeFormFieldOptions.length === 0"
            @click="addMeasure"
          >
            添加指标
          </el-button>
        </div>
        <div v-if="draftMeasures.length === 0" class="muted-text draft-empty">
          暂无指标；指标按聚合方式计算（SUM/COUNT/AVG/MIN/MAX）。
        </div>
        <div v-for="(item, index) in draftMeasures" :key="item.key" class="draft-row">
          <el-row :gutter="10">
            <el-col :span="5">
              <el-input v-model="item.name" placeholder="指标名称（输出名，≤63 字节）" maxlength="63" />
            </el-col>
            <el-col :span="8">
              <el-select
                v-model="item.fieldId"
                class="full-width"
                filterable
                :loading="datasetFieldsLoading"
                placeholder="来源字段"
              >
                <el-option
                  v-for="option in cubeFormFieldOptions"
                  :key="option.value"
                  :label="option.label"
                  :value="option.value"
                />
              </el-select>
            </el-col>
            <el-col :span="5">
              <el-select v-model="item.aggregation" class="full-width" placeholder="聚合方式">
                <el-option
                  v-for="option in CUBE_AGGREGATION_OPTIONS"
                  :key="option.value"
                  :label="option.label"
                  :value="option.value"
                />
              </el-select>
            </el-col>
            <el-col :span="4">
              <el-input v-model="item.description" placeholder="说明（可选）" maxlength="1024" />
            </el-col>
            <el-col :span="2" class="draft-op">
              <el-button link type="danger" :icon="Delete" @click="removeMeasure(index)">
                移除
              </el-button>
            </el-col>
          </el-row>
          <div v-if="item.id" class="form-hint">指标 ID：<span class="code-text">{{ item.id }}</span></div>
        </div>
        <div class="form-hint">
          名称在同一 Cube 内需唯一，且不超过 63 个 UTF-8 字节（中文约 21 字）；更新时带 ID
          的行保留/更新，未提交的旧维度/指标会被删除。
          维度或指标至少配置一个；聚合方式可选项：{{ CUBE_AGGREGATION_OPTIONS.map((item) => item.value).join(' / ') }}。
        </div>
      </el-form>
      <template #footer>
        <el-button @click="formVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="saving"
          :disabled="formLoading || (!isEdit && !canDatasetRead)"
          @click="submitForm"
        >
          {{ isEdit ? '保存' : '创建' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 查询预览抽屉 -->
    <el-drawer
      v-model="previewVisible"
      :title="previewCube ? `查询预览 · ${previewCube.name}` : '查询预览'"
      size="82%"
      destroy-on-close
      @closed="handlePreviewDrawerClosed"
    >
      <el-alert
        v-if="previewError"
        :title="previewError"
        type="error"
        :closable="false"
        show-icon
        class="load-alert"
      />
      <div v-if="previewLoading" v-loading="true" class="preview-loading">正在加载 Cube 定义…</div>
      <template v-else-if="previewCube">
        <div class="preview-meta">
          <el-tag size="small" effect="plain" :type="previewCube.enabled ? 'success' : 'info'">
            {{ previewCube.enabled ? '启用' : '停用' }}
          </el-tag>
          <span class="muted-text">
            数据集：{{ previewCube.datasetName || previewCube.datasetId }} · 编码：
            <span class="code-text">{{ previewCube.code }}</span>
          </span>
        </div>
        <el-alert
          v-if="!previewCube.enabled"
          title="Cube 已停用，查询可能被后端拒绝。"
          type="warning"
          :closable="false"
          show-icon
          class="load-alert"
        />

        <div class="preview-builder">
          <div class="builder-row">
            <span class="builder-label">维度</span>
            <el-select
              v-model="previewDimensionIds"
              class="builder-select"
              multiple
              filterable
              collapse-tags
              collapse-tags-tooltip
              placeholder="选择维度（可空）"
            >
              <el-option
                v-for="dim in previewDimensionOptions"
                :key="dim.id"
                :label="`${dim.name}（${dim.fieldName || shortId(dim.fieldId)}）`"
                :value="dim.id"
              />
            </el-select>
          </div>
          <div class="builder-row">
            <span class="builder-label">指标</span>
            <el-select
              v-model="previewMeasureIds"
              class="builder-select"
              multiple
              filterable
              collapse-tags
              collapse-tags-tooltip
              placeholder="选择指标（可空）"
            >
              <el-option
                v-for="measure in previewMeasureOptions"
                :key="measure.id"
                :label="`${measure.name}（${aggregationLabel(measure.aggregation)}）`"
                :value="measure.id"
              />
            </el-select>
          </div>
          <div class="builder-row builder-row-top">
            <span class="builder-label">筛选</span>
            <div class="builder-filters">
              <FilterEditor v-model="previewFilters" :fields="previewFilterFieldOptions" />
              <div
                v-if="!canDatasetRead && previewDatasetFields.length === 0"
                class="form-hint"
              >
                缺少 analytics:dataset:read 权限，筛选字段仅限 Cube 已配置的维度/指标字段。
              </div>
            </div>
          </div>
          <div class="builder-actions">
            <el-button type="primary" :icon="Search" :loading="previewQueryLoading" @click="runPreviewQuery(1)">
              查询
            </el-button>
            <span class="muted-text">
              维度 GROUP BY + 指标聚合；查询经 QueryService 执行，权限/脱敏/审计由引擎统一处理。
            </span>
          </div>
        </div>

        <div class="result-head">
          <div class="result-head-left">
            <span class="section-title">预览结果</span>
            <span v-if="previewHasResult" class="muted-text">
              第 {{ previewPage }} 页 · 本页 {{ previewResult?.rows.length ?? 0 }} 行 · 每页
              {{ previewSize }} 条
            </span>
          </div>
          <div v-if="previewHasResult" class="result-head-right">
            <el-select
              v-model="previewSize"
              class="size-select"
              :disabled="previewQueryLoading"
              @change="handlePreviewSizeChange"
            >
              <el-option
                v-for="option in previewSizeOptions"
                :key="option"
                :label="`每页 ${option} 条`"
                :value="option"
              />
            </el-select>
            <el-button :icon="ArrowLeft" :disabled="previewPage <= 1 || previewQueryLoading" @click="previewPrev">
              上一页
            </el-button>
            <el-button :disabled="!previewCanGoNext" @click="previewNext">
              下一页
              <el-icon class="el-icon--right"><ArrowRight /></el-icon>
            </el-button>
          </div>
        </div>

        <el-alert
          v-if="previewQueryError"
          :title="previewQueryError"
          type="error"
          :closable="false"
          show-icon
          class="load-alert"
        />
        <el-alert
          v-if="previewResult?.truncated"
          title="结果已截断：当前仅返回本页数据，可通过下一页继续查看或缩小筛选范围。"
          type="warning"
          :closable="false"
          show-icon
          class="load-alert"
        />

        <el-table
          v-if="previewHasResult"
          v-loading="previewQueryLoading"
          :data="previewTableRows"
          border
          stripe
          max-height="460"
          empty-text="查询结果为空"
        >
          <el-table-column type="index" label="#" width="60" />
          <el-table-column
            v-for="column in previewTableColumns"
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
              <span :class="{ 'masked-cell': column.masked }">{{ formatCellValue(row[column.prop]) }}</span>
            </template>
          </el-table-column>
        </el-table>
        <el-empty
          v-else-if="!previewQueryError && !previewQueryLoading"
          description="选择维度/指标后点击“查询”查看聚合结果"
          :image-size="72"
        />
        <div v-if="previewQueryLoading && !previewHasResult" class="preview-loading">
          正在查询…
        </div>
      </template>
    </el-drawer>
  </div>
</template>

<style scoped>
.load-alert {
  margin-bottom: 12px;
}

.dialog-alert {
  margin-bottom: 8px;
}

.no-permission-hint {
  margin: 12px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  line-height: 1.7;
}

.filter-select {
  width: 140px;
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 2px;
}

.cube-form :deep(.el-form-item) {
  margin-bottom: 20px;
}

.section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
}

.section-title {
  font-size: 14px;
  font-weight: 600;
}

.measure-head {
  margin-top: 14px;
}

.draft-empty {
  margin-bottom: 10px;
}

.draft-row {
  margin-bottom: 10px;
  padding: 10px 12px;
  border: 1px dashed var(--el-border-color);
  border-radius: 8px;
}

.draft-op {
  display: flex;
  align-items: center;
  justify-content: flex-end;
}

.preview-loading {
  min-height: 120px;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  text-align: center;
}

.preview-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 10px;
}

.preview-builder {
  margin-bottom: 14px;
  padding: 12px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
}

.builder-row {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}

.builder-row-top {
  align-items: flex-start;
}

.builder-label {
  flex-shrink: 0;
  width: 44px;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.builder-select {
  flex: 1;
}

.builder-filters {
  flex: 1;
  min-width: 0;
}

.builder-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.result-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 12px;
}

.result-head-left,
.result-head-right {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.size-select {
  width: 130px;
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
