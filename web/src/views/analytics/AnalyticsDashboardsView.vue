<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref, shallowRef, triggerRef, watch } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { Delete, Edit, Plus, Refresh, Search, View } from '@element-plus/icons-vue'
import type { EChartsOption } from 'echarts'

import {
  createDashboard,
  deleteDashboard,
  getCube,
  getDashboard,
  listCubes,
  listDashboards,
  queryCube,
  updateDashboard,
} from '@/api/analytics'
import { HttpError } from '@/api/http'
import AnalyticsChart from '@/components/AnalyticsChart.vue'
import { useAuth } from '@/stores/auth'
import type {
  ChartType,
  CubeDetailView,
  CubeView,
  DashboardCreatePayload,
  DashboardDetailView,
  DashboardUpdatePayload,
  DashboardView,
  DashboardWidgetInput,
  DashboardWidgetView,
  QueryColumnMeta,
} from '@/types/analytics'
import {
  CHART_TYPE_OPTIONS,
  aggregationLabel,
  buildCategoryChartOption,
  buildTableRows,
  chartTypeLabel,
  chartTypeTag,
  clampWidgetLayout,
  formatCellValue,
  normalizeQueryResult,
  resolveChartColumns,
  shortId,
} from '@/utils/analytics'
import { errorText, showErrorMessage } from '@/utils/feedback'
import { formatDateTime } from '@/utils/format'
import { createLatestRequest, runLatest } from '@/utils/latestRequest'

const auth = useAuth()

const canRead = computed(() => auth.hasPermission('analytics:dashboard:read'))
const canCreate = computed(() => auth.hasPermission('analytics:dashboard:create'))
const canUpdate = computed(() => auth.hasPermission('analytics:dashboard:update'))
const canDelete = computed(() => auth.hasPermission('analytics:dashboard:delete'))
const canCubeRead = computed(() => auth.hasPermission('analytics:cube:read'))
const canCubeQuery = computed(() => auth.hasPermission('analytics:cube:query'))

/* ---------------- 仪表盘列表 ---------------- */

const keyword = ref('')
const enabledFilter = ref('')
const page = ref(1)
const size = ref(20)
const total = ref(0)
const items = ref<DashboardView[]>([])
const loading = ref(false)
const loadError = ref('')
const listRequest = createLatestRequest()
const dashboardDeletingId = ref<string | null>(null)

function rowIndex(index: number): number {
  return (page.value - 1) * size.value + index + 1
}

async function loadDashboards(): Promise<void> {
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
        loadError.value = errorText(error, '加载仪表盘列表失败')
      },
      onSettled: () => {
        loading.value = false
      },
    },
    () =>
      listDashboards({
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
  void loadDashboards()
}

function handleReset(): void {
  keyword.value = ''
  enabledFilter.value = ''
  page.value = 1
  void loadDashboards()
}

function handleSizeChange(): void {
  page.value = 1
  void loadDashboards()
}

function handleCurrentChange(): void {
  void loadDashboards()
}

/* ---------------- Cube 列表与详情缓存 ---------------- */

const cubeOptions = ref<CubeView[]>([])
const cubeOptionsLoading = ref(false)
const cubeOptionsError = ref('')
const cubeOptionsRequest = createLatestRequest()

const cubeDetailCache = reactive<Record<string, CubeDetailView>>({})
const cubeDetailLoadingMap = reactive<Record<string, boolean>>({})
const cubeDetailErrorMap = reactive<Record<string, string>>({})
const cubeDetailPromises = new Map<string, Promise<CubeDetailView>>()

async function loadCubeOptions(): Promise<void> {
  if (!canCubeRead.value) {
    return
  }
  await runLatest(
    cubeOptionsRequest,
    {
      onStart: () => {
        cubeOptionsLoading.value = true
        cubeOptionsError.value = ''
      },
      onSuccess: (result) => {
        cubeOptions.value = Array.isArray(result.items) ? result.items : []
      },
      onError: (error) => {
        cubeOptionsError.value = errorText(error, '加载 Cube 列表失败')
        cubeOptions.value = []
      },
      onSettled: () => {
        cubeOptionsLoading.value = false
      },
    },
    () => listCubes({ page: 1, size: 200 }),
  )
}

async function ensureCubeDetail(cubeId: string): Promise<CubeDetailView> {
  if (cubeDetailCache[cubeId]) {
    return cubeDetailCache[cubeId]
  }
  const pending = cubeDetailPromises.get(cubeId)
  if (pending) {
    return pending
  }
  const task = getCube(cubeId)
    .then((detail) => {
      cubeDetailCache[cubeId] = detail
      return detail
    })
    .finally(() => {
      cubeDetailPromises.delete(cubeId)
    })
  cubeDetailPromises.set(cubeId, task)
  return task
}

async function loadCubeDetailForForm(cubeId: string): Promise<void> {
  if (!cubeId || !canCubeRead.value) {
    return
  }
  cubeDetailLoadingMap[cubeId] = true
  cubeDetailErrorMap[cubeId] = ''
  try {
    await ensureCubeDetail(cubeId)
  } catch (error) {
    cubeDetailErrorMap[cubeId] = errorText(error, '加载 Cube 维度/指标失败')
  } finally {
    cubeDetailLoadingMap[cubeId] = false
  }
}

/* ---------------- 新建 / 编辑仪表盘 ---------------- */

type FormMode = 'create' | 'edit'

interface DraftWidget {
  key: number
  id?: string
  title: string
  chartType: ChartType
  cubeId: string
  dimensions: string[]
  measures: string[]
  positionX: number
  positionY: number
  width: number
  height: number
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
})
const draftWidgets = ref<DraftWidget[]>([])
const dashboardEditDetail = ref<DashboardDetailView | null>(null)
/** 打开编辑时 widgets 的规范化快照；未变化时保存不发送 widgets（保留停用 Cube 的既有组件）。 */
const originalWidgetsKey = ref('')
let editSeq = 0
let draftKey = 0

const rules = computed<FormRules>(() => ({
  code: isEdit.value
    ? []
    : [
        { required: true, message: '请输入仪表盘编码', trigger: 'blur' },
        { max: 128, message: '仪表盘编码不超过 128 个字符', trigger: 'blur' },
      ],
  name: [
    { required: true, message: '请输入仪表盘名称', trigger: 'blur' },
    { max: 256, message: '仪表盘名称不超过 256 个字符', trigger: 'blur' },
  ],
}))

function resetFormToDefaults(): void {
  form.code = ''
  form.name = ''
  form.description = ''
  form.enabled = true
  draftWidgets.value = []
  dashboardEditDetail.value = null
  originalWidgetsKey.value = ''
}

/** widgets 规范化比较键：忽略空白差异，只比较实际配置。 */
function draftWidgetsKey(widgets: DraftWidget[]): string {
  return JSON.stringify(
    widgets.map((widget) => ({
      id: widget.id ?? null,
      title: widget.title.trim(),
      chartType: widget.chartType,
      cubeId: widget.cubeId,
      dimensions: [...widget.dimensions],
      measures: [...widget.measures],
      positionX: Number.isFinite(widget.positionX) ? Math.trunc(widget.positionX) : widget.positionX,
      positionY: Number.isFinite(widget.positionY) ? Math.trunc(widget.positionY) : widget.positionY,
      width: Number.isFinite(widget.width) ? Math.trunc(widget.width) : widget.width,
      height: Number.isFinite(widget.height) ? Math.trunc(widget.height) : widget.height,
    })),
  )
}

const widgetsChanged = computed(
  () =>
    formMode.value === 'create' ||
    draftWidgetsKey(draftWidgets.value) !== originalWidgetsKey.value,
)

function widgetCubeDetail(widget: DraftWidget): CubeDetailView | null {
  return cubeDetailCache[widget.cubeId] ?? null
}

function widgetDimensionOptionsFor(widget: DraftWidget): Array<{ value: string; label: string }> {
    const detail = widgetCubeDetail(widget)
    const options: Array<{ value: string; label: string }> = (detail?.dimensions ?? []).map(
      (dimension) => ({
        value: dimension.id,
        // Cube 详情对隐藏字段可能返回空 fieldName，使用 fieldId 短码占位。
        label: `${dimension.name}（${dimension.fieldName || shortId(dimension.fieldId)}）`,
      }),
  )
  const known = new Set(options.map((option) => option.value))
  for (const dimensionId of widget.dimensions) {
    if (!known.has(dimensionId)) {
      known.add(dimensionId)
      options.push({
        value: dimensionId,
        label: `已配置维度（${shortId(dimensionId)}）`,
      })
    }
  }
  return options
}

function widgetMeasureOptionsFor(widget: DraftWidget): Array<{ value: string; label: string }> {
  const detail = widgetCubeDetail(widget)
  const options: Array<{ value: string; label: string }> = (detail?.measures ?? []).map(
    (measure) => ({
      value: measure.id,
      label: `${measure.name}（${aggregationLabel(measure.aggregation)}）`,
    }),
  )
  const known = new Set(options.map((option) => option.value))
  for (const measureId of widget.measures) {
    if (!known.has(measureId)) {
      known.add(measureId)
      options.push({
        value: measureId,
        label: `已配置指标（${shortId(measureId)}）`,
      })
    }
  }
  return options
}

function widgetCubeOptionsFor(widget: DraftWidget): Array<{ value: string; label: string }> {
  const options = cubeOptions.value.map((cube) => ({
    value: cube.id,
    label: `${cube.name}（${cube.code}）${cube.enabled ? '' : ' · 停用'}`,
  }))
  if (widget.cubeId && !options.some((option) => option.value === widget.cubeId)) {
    const original = dashboardEditDetail.value?.widgets.find(
      (item) => item.id && item.id === widget.id,
    )
    const name =
      original?.cubeName || cubeDetailCache[widget.cubeId]?.name || `Cube ${shortId(widget.cubeId)}`
    options.push({ value: widget.cubeId, label: `${name}（当前 Cube）` })
  }
  return options
}

async function handleWidgetCubeChange(widget: DraftWidget): Promise<void> {
  widget.dimensions = []
  widget.measures = []
  await loadCubeDetailForForm(widget.cubeId)
}

function addWidget(): void {
  if (!canCubeRead.value) {
    ElMessage.warning('缺少 analytics:cube:read 权限，无法加载 Cube 配置组件')
    return
  }
  const nextY = draftWidgets.value.reduce(
    (max, widget) => Math.max(max, widget.positionY + widget.height),
    0,
  )
  draftKey += 1
  draftWidgets.value.push({
    key: draftKey,
    title: '',
    chartType: 'TABLE',
    cubeId: '',
    dimensions: [],
    measures: [],
    positionX: 0,
    positionY: nextY,
    width: 6,
    height: 4,
  })
}

function removeWidget(index: number): void {
  draftWidgets.value.splice(index, 1)
}

function openCreate(): void {
  if (!canCreate.value) {
    return
  }
  editSeq += 1
  formLoading.value = false
  formMode.value = 'create'
  editingId.value = null
  resetFormToDefaults()
  formVisible.value = true
  if (canCubeRead.value && cubeOptions.value.length === 0) {
    void loadCubeOptions()
  }
  void nextTick(() => formRef.value?.clearValidate())
}

function fillDraftWidgets(widgets: DashboardWidgetView[]): void {
  draftWidgets.value = widgets.map((widget) => {
    const chartType: ChartType =
      widget.chartType === 'LINE' || widget.chartType === 'BAR' ? widget.chartType : 'TABLE'
    return {
      key: ++draftKey,
      id: widget.id,
      title: widget.title,
      chartType,
      cubeId: widget.cubeId,
      dimensions: Array.isArray(widget.dimensions) ? [...widget.dimensions] : [],
      measures: Array.isArray(widget.measures) ? [...widget.measures] : [],
      positionX: typeof widget.positionX === 'number' ? widget.positionX : 0,
      positionY: typeof widget.positionY === 'number' ? widget.positionY : 0,
      width: typeof widget.width === 'number' ? widget.width : 6,
      height: typeof widget.height === 'number' ? widget.height : 4,
    }
  })
}

async function loadCubeDetailsForWidgets(): Promise<void> {
  if (!canCubeRead.value) {
    return
  }
  if (cubeOptions.value.length === 0) {
    void loadCubeOptions()
  }
  const ids = new Set(
    draftWidgets.value.map((widget) => widget.cubeId).filter((cubeId) => cubeId.length > 0),
  )
  for (const cubeId of ids) {
    void loadCubeDetailForForm(cubeId)
  }
}

async function openEdit(rawRow: unknown): Promise<void> {
  const row = rawRow as DashboardView
  const seq = ++editSeq
  formMode.value = 'edit'
  editingId.value = row.id
  resetFormToDefaults()
  form.code = row.code
  form.name = row.name
  form.description = row.description ?? ''
  form.enabled = row.enabled !== false
  formVisible.value = true
  formLoading.value = true
  try {
    const latest = await getDashboard(row.id)
    if (seq !== editSeq || formMode.value !== 'edit' || editingId.value !== row.id) {
      return
    }
    dashboardEditDetail.value = latest
    form.code = latest.code
    form.name = latest.name
    form.description = latest.description ?? ''
    form.enabled = latest.enabled !== false
    fillDraftWidgets(Array.isArray(latest.widgets) ? latest.widgets : [])
    originalWidgetsKey.value = draftWidgetsKey(draftWidgets.value)
    await loadCubeDetailsForWidgets()
    void nextTick(() => formRef.value?.clearValidate())
  } catch (error) {
    if (seq !== editSeq) {
      return
    }
    showErrorMessage(error, '加载仪表盘详情失败')
    formVisible.value = false
    await loadDashboards()
  } finally {
    if (seq === editSeq) {
      formLoading.value = false
    }
  }
}

function validateWidgets(): string | null {
  for (let index = 0; index < draftWidgets.value.length; index += 1) {
    const widget = draftWidgets.value[index]
    const label = widget.title.trim() || `第 ${index + 1} 个组件`
    if (!widget.title.trim()) {
      return `第 ${index + 1} 个组件缺少标题`
    }
    if (widget.title.trim().length > 256) {
      return `组件「${label}」标题不超过 256 个字符`
    }
    if (!['TABLE', 'LINE', 'BAR'].includes(widget.chartType)) {
      return `组件「${label}」图表类型仅支持 TABLE / LINE / BAR`
    }
    if (!widget.cubeId) {
      return `组件「${label}」未选择 Cube`
    }
    const cubeOption = cubeOptions.value.find((cube) => cube.id === widget.cubeId)
    const detail = cubeDetailCache[widget.cubeId] ?? null
    if (cubeOption?.enabled === false || detail?.enabled === false) {
      return `组件「${label}」使用的 Cube 已停用，请更换 Cube`
    }
    if (widget.dimensions.length === 0 && widget.measures.length === 0) {
      return `组件「${label}」至少选择一个维度或指标`
    }
    if ((widget.chartType === 'LINE' || widget.chartType === 'BAR') && widget.measures.length === 0) {
      return `组件「${label}」的${chartTypeLabel(widget.chartType)}至少需要一个指标`
    }
    if (detail) {
      const dimensionIds = new Set(detail.dimensions.map((item) => item.id))
      const measureIds = new Set(detail.measures.map((item) => item.id))
      if (widget.dimensions.some((dimensionId) => !dimensionIds.has(dimensionId))) {
        return `组件「${label}」包含不属于当前 Cube 的维度，请重新选择`
      }
      if (widget.measures.some((measureId) => !measureIds.has(measureId))) {
        return `组件「${label}」包含不属于当前 Cube 的指标，请重新选择`
      }
    }
    const x = Math.trunc(widget.positionX)
    const y = Math.trunc(widget.positionY)
    const width = Math.trunc(widget.width)
    const height = Math.trunc(widget.height)
    if (!Number.isFinite(x) || x < 0 || x > 11) {
      return `组件「${label}」的网格列位置 X 需在 0..11`
    }
    if (!Number.isFinite(y) || y < 0) {
      return `组件「${label}」的网格行位置 Y 需大于等于 0`
    }
    if (!Number.isFinite(width) || width < 1 || x + width > 12) {
      return `组件「${label}」的宽度需在 1..12 且 X + 宽度不超过 12`
    }
    if (!Number.isFinite(height) || height < 1 || height > 24) {
      return `组件「${label}」的高度需在 1..24`
    }
  }
  return null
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
  const shouldSendWidgets = formMode.value === 'create' || widgetsChanged.value
  if (shouldSendWidgets) {
    const widgetError = validateWidgets()
    if (widgetError) {
      ElMessage.error(widgetError)
      return
    }
  }
  const widgets: DashboardWidgetInput[] = shouldSendWidgets
    ? draftWidgets.value.map((widget) => {
        const input: DashboardWidgetInput = {
          title: widget.title.trim(),
          chartType: widget.chartType,
          cubeId: widget.cubeId,
          dimensions: [...widget.dimensions],
          measures: [...widget.measures],
          positionX: Math.trunc(widget.positionX),
          positionY: Math.trunc(widget.positionY),
          width: Math.trunc(widget.width),
          height: Math.trunc(widget.height),
        }
        if (widget.id) {
          input.id = widget.id
        }
        return input
      })
    : []
  saving.value = true
  try {
    if (formMode.value === 'create') {
      const payload: DashboardCreatePayload = {
        code: form.code.trim(),
        name: form.name.trim(),
        description: form.description.trim(),
        enabled: form.enabled,
        widgets,
      }
      await createDashboard(payload)
      ElMessage.success('仪表盘已创建')
    } else if (editingId.value) {
      const payload: DashboardUpdatePayload = {
        name: form.name.trim(),
        description: form.description.trim(),
        enabled: form.enabled,
      }
      if (shouldSendWidgets) {
        payload.widgets = widgets
      }
      await updateDashboard(editingId.value, payload)
      ElMessage.success(shouldSendWidgets ? '仪表盘已更新' : '仪表盘信息已更新')
    }
    formVisible.value = false
    await loadDashboards()
  } catch (error) {
    showErrorMessage(error, '保存仪表盘失败')
    if (error instanceof HttpError && (error.status === 409 || error.status === 404)) {
      await loadDashboards()
    }
  } finally {
    saving.value = false
  }
}

async function handleDelete(rawRow: unknown): Promise<void> {
  const row = rawRow as DashboardView
  if (dashboardDeletingId.value !== null) {
    return
  }
  // 确认框前先占用删除锁，避免确认期间重复点击并发删除。
  dashboardDeletingId.value = row.id
  try {
    try {
      await ElMessageBox.confirm(
        `删除仪表盘「${row.name || row.code}」会同时删除其全部组件配置，且不可恢复。确认删除？`,
        '删除仪表盘',
        { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    await deleteDashboard(row.id)
    ElMessage.success('仪表盘已删除')
    if (items.value.length === 1 && page.value > 1) {
      page.value -= 1
    }
    await loadDashboards()
  } catch (error) {
    showErrorMessage(error, '删除仪表盘失败')
    if (error instanceof HttpError && (error.status === 409 || error.status === 404)) {
      await loadDashboards()
    }
  } finally {
    dashboardDeletingId.value = null
  }
}

/* ---------------- 预览 ---------------- */

interface WidgetPreviewState {
  key: string
  widget: DashboardWidgetView
  loading: boolean
  error: string
  chartError: string
  columns: QueryColumnMeta[]
  rows: unknown[][]
  tableColumns: Array<{ name: string; masked: boolean; prop: string }>
  tableRows: Array<Record<string, unknown>>
  truncated: boolean
  chartOption: EChartsOption | null
}

const previewVisible = ref(false)
const previewTarget = ref<DashboardDetailView | null>(null)
const previewDashboardId = ref('')
const previewLoading = ref(false)
const previewError = ref('')
// EChartsOption 是大型递归类型，shallowRef 避免 Vue 深度 UnwrapRef 破坏其类型；
// 每个组件的查询状态变化后通过 triggerRef 触发预览刷新。
const previewWidgets = shallowRef<WidgetPreviewState[]>([])
let previewSeq = 0

const PREVIEW_ROW_LIMIT = 100
/** 预览查询最大并发数：避免大量组件同时压向后端/Cube 查询。 */
const PREVIEW_MAX_CONCURRENCY = 3

function applyWidgetChart(state: WidgetPreviewState, detail: CubeDetailView | null): void {
  if (state.widget.chartType !== 'LINE' && state.widget.chartType !== 'BAR') {
    state.chartOption = null
    state.chartError = ''
    return
  }
  if (state.rows.length === 0) {
    state.chartOption = null
    state.chartError = ''
    return
  }
  const chartType: 'LINE' | 'BAR' = state.widget.chartType === 'BAR' ? 'BAR' : 'LINE'
  const dimensionNameById = detail
    ? new Map(detail.dimensions.map((item) => [item.id, item.name]))
    : null
  const measureNameById = detail
    ? new Map(detail.measures.map((item) => [item.id, item.name]))
    : null
  const resolved = resolveChartColumns({
    requestedDimensionIds: Array.isArray(state.widget.dimensions) ? state.widget.dimensions : [],
    requestedMeasureIds: Array.isArray(state.widget.measures) ? state.widget.measures : [],
    dimensionNameById,
    measureNameById,
    columns: state.columns,
  })
  const option = buildCategoryChartOption({
    chartType,
    columns: state.columns,
    rows: state.rows,
    dimensionNames: resolved.dimensionNames,
    measureNames: resolved.measureNames,
  })
  state.chartOption = option
  state.chartError = option
    ? ''
    : '结果中没有可用的指标列，无法绘制图表（指标可能被数据权限隐藏）'
}

async function runWidgetPreview(state: WidgetPreviewState, seq: number): Promise<void> {
  if (!canCubeQuery.value) {
    state.loading = false
    return
  }
  state.loading = true
  state.error = ''
  state.chartError = ''
  triggerRef(previewWidgets)
  try {
    const detailPromise: Promise<CubeDetailView | null> = canCubeRead.value
      ? ensureCubeDetail(state.widget.cubeId).catch(() => null)
      : Promise.resolve(null)
    const [detail, response] = await Promise.all([
      detailPromise,
      queryCube(state.widget.cubeId, {
        dimensions: Array.isArray(state.widget.dimensions) ? state.widget.dimensions : [],
        measures: Array.isArray(state.widget.measures) ? state.widget.measures : [],
        page: 1,
        size: PREVIEW_ROW_LIMIT,
      }),
    ])
    if (seq !== previewSeq) {
      return
    }
    const normalized = normalizeQueryResult(response)
    state.columns = normalized.columns
    state.rows = normalized.rows
    state.truncated = normalized.truncated
    state.tableColumns = normalized.columns.map((column, index) => ({
      name: column.name,
      masked: column.masked === true,
      prop: `c${index}`,
    }))
    state.tableRows = buildTableRows(normalized.rows)
    applyWidgetChart(state, detail)
    triggerRef(previewWidgets)
  } catch (error) {
    if (seq !== previewSeq) {
      return
    }
    state.error = errorText(error, '组件查询失败')
    triggerRef(previewWidgets)
  } finally {
    if (seq === previewSeq) {
      state.loading = false
      triggerRef(previewWidgets)
    }
  }
}

/** 以固定并发度逐个执行组件预览查询（最多 3 个并行），保持队列顺序。 */
async function runPreviewWidgets(states: WidgetPreviewState[], seq: number): Promise<void> {
  const queue = [...states]
  const workerCount = Math.min(PREVIEW_MAX_CONCURRENCY, queue.length)
  const workers = Array.from({ length: workerCount }, async () => {
    while (seq === previewSeq) {
      const state = queue.shift()
      if (!state) {
        return
      }
      await runWidgetPreview(state, seq)
    }
  })
  await Promise.all(workers)
}

async function loadPreviewDashboard(id: string): Promise<void> {
  const seq = ++previewSeq
  previewDashboardId.value = id
  previewLoading.value = true
  previewError.value = ''
  previewWidgets.value = []
  try {
    const detail = await getDashboard(id)
    if (seq !== previewSeq) {
      return
    }
    previewTarget.value = detail
    previewWidgets.value = (Array.isArray(detail.widgets) ? detail.widgets : []).map(
      (widget, index) => ({
        key: widget.id || `widget-${index}`,
        widget,
        loading: canCubeQuery.value,
        error: '',
        chartError: '',
        columns: [],
        rows: [],
        tableColumns: [],
        tableRows: [],
        truncated: false,
        chartOption: null,
      }),
    )
    if (canCubeQuery.value) {
      void runPreviewWidgets(previewWidgets.value, seq)
    }
  } catch (error) {
    if (seq !== previewSeq) {
      return
    }
    previewError.value = errorText(error, '加载仪表盘详情失败')
  } finally {
    if (seq === previewSeq) {
      previewLoading.value = false
    }
  }
}

function openPreview(rawRow: unknown): void {
  const row = rawRow as DashboardView
  previewTarget.value = null
  previewError.value = ''
  previewWidgets.value = []
  previewVisible.value = true
  void loadPreviewDashboard(row.id)
}

function refreshPreview(): void {
  if (!previewDashboardId.value) {
    return
  }
  void loadPreviewDashboard(previewDashboardId.value)
}

function handlePreviewClosed(): void {
  previewSeq += 1
  previewDashboardId.value = ''
  previewTarget.value = null
  previewLoading.value = false
  previewError.value = ''
  previewWidgets.value = []
}

function widgetGridStyle(widget: {
  positionX?: number | null
  positionY?: number | null
  width?: number | null
  height?: number | null
}): Record<string, string> {
  const layout = clampWidgetLayout(widget)
  return {
    gridColumn: `${layout.x + 1} / span ${layout.width}`,
    gridRow: `${layout.y + 1} / span ${layout.height}`,
  }
}

function previewCubeName(state: WidgetPreviewState): string {
  return (
    state.widget.cubeName ||
    cubeDetailCache[state.widget.cubeId]?.name ||
    `Cube ${shortId(state.widget.cubeId)}`
  )
}

const previewRefreshing = computed(
  () => previewLoading.value || previewWidgets.value.some((state) => state.loading),
)

onMounted(() => {
  if (canRead.value) {
    void loadDashboards()
  }
  if (canRead.value && canCubeRead.value) {
    void loadCubeOptions()
  }
})

// 刷新认证信息后若获得读取权限，自动加载仪表盘列表与 Cube 选项。
watch(canRead, (allowed) => {
  if (allowed) {
    void loadDashboards()
    if (canCubeRead.value) {
      void loadCubeOptions()
    }
  }
})
watch(canCubeRead, (allowed) => {
  if (allowed && canRead.value) {
    void loadCubeOptions()
  }
})
</script>

<template>
  <div class="page">
    <el-card shadow="never" class="page-card">
      <el-alert
        v-if="!canRead"
        title="缺少 analytics:dashboard:read 权限"
        type="warning"
        :closable="false"
        show-icon
      />
      <p v-if="!canRead" class="no-permission-hint">
        当前账号没有查看仪表盘的权限，页面不会请求仪表盘列表。请联系管理员分配
        analytics:dashboard:read 权限，然后刷新认证信息或重新进入本页。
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
          <span class="muted-text">组件支持 TABLE / LINE / BAR；预览逐个调用 Cube 查询 API</span>
        </div>
        <div class="page-toolbar-right">
          <el-button :icon="Refresh" :loading="loading" @click="loadDashboards">刷新</el-button>
          <el-button
            v-if="canCreate"
            type="primary"
            :icon="Plus"
            @click="openCreate"
          >
            新建仪表盘
          </el-button>
        </div>
      </div>

      <el-alert
        v-if="canRead && canCreate && !canCubeRead"
        title="缺少 analytics:cube:read 权限，无法加载 Cube 及其维度/指标，无法新建或编辑仪表盘组件。"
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
        empty-text="暂无仪表盘"
      >
        <el-table-column type="index" label="#" width="60" :index="rowIndex" />
        <el-table-column label="编码" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="code-text">{{ row.code }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="name" label="名称" min-width="150" show-overflow-tooltip />
        <el-table-column label="组件数" width="90" align="center">
          <template #default="{ row }">{{ row.widgetCount ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="启用" width="80" align="center">
          <template #default="{ row }">
            <el-tag size="small" effect="plain" :type="row.enabled ? 'success' : 'info'">
              {{ row.enabled ? '启用' : '停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="描述" min-width="170" show-overflow-tooltip>
          <template #default="{ row }">{{ row.description || '—' }}</template>
        </el-table-column>
        <el-table-column label="更新时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="220" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button link type="primary" :icon="View" @click="openPreview(row)">
                预览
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

    <!-- 新建 / 编辑仪表盘 -->
    <el-dialog
      v-model="formVisible"
      :title="isEdit ? '编辑仪表盘' : '新建仪表盘'"
      width="960px"
      top="4vh"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <el-form
        ref="formRef"
        v-loading="formLoading"
        :model="form"
        :rules="rules"
        label-position="top"
        class="dashboard-form"
        @submit.prevent
      >
        <el-row :gutter="16">
          <el-col :span="8">
            <el-form-item label="仪表盘编码" prop="code">
              <el-input
                v-model="form.code"
                :disabled="isEdit"
                placeholder="如：sales_overview"
                maxlength="128"
                autocomplete="off"
              />
              <div class="form-hint">
                {{ isEdit ? '编码创建后不可修改' : '全局唯一，创建后不可修改' }}
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="10">
            <el-form-item label="仪表盘名称" prop="name">
              <el-input v-model="form.name" placeholder="如：销售总览" maxlength="256" />
            </el-form-item>
          </el-col>
          <el-col :span="6">
            <el-form-item label="启用">
              <el-switch v-model="form.enabled" />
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
            placeholder="可选，说明仪表盘用途"
          />
        </el-form-item>
      </el-form>

      <div class="section-head">
        <span class="section-title">组件（{{ draftWidgets.length }}）</span>
        <el-button
          size="small"
          :icon="Plus"
          :disabled="!canCubeRead"
          @click="addWidget"
        >
          添加组件
        </el-button>
      </div>
      <div v-if="isEdit && !widgetsChanged" class="muted-text widget-unchanged-hint">
        未修改组件：保存时仅更新名称/描述/启用状态，不提交 widgets；Cube 停用等既有组件配置会原样保留。
      </div>
      <el-alert
        v-if="!canCubeRead"
        title="缺少 analytics:cube:read 权限，无法加载 Cube 列表与维度/指标；不能新增或调整组件（已有组件配置会保留）。"
        type="info"
        :closable="false"
        show-icon
        class="load-alert"
      />
      <el-alert
        v-if="cubeOptionsError"
        :title="cubeOptionsError"
        type="error"
        :closable="false"
        show-icon
        class="load-alert"
      />
      <div v-if="draftWidgets.length === 0" class="muted-text widget-empty">
        暂无组件；可先创建仪表盘，稍后再添加表格/折线/柱状组件。
      </div>

      <div v-for="(widget, index) in draftWidgets" :key="widget.key" class="widget-editor">
        <div class="widget-editor-head">
          <span class="muted-text">
            组件 {{ index + 1 }}
            <template v-if="widget.id"> · ID：<span class="code-text">{{ widget.id }}</span></template>
          </span>
          <el-button link type="danger" :icon="Delete" @click="removeWidget(index)">
            移除
          </el-button>
        </div>
        <el-row :gutter="12">
          <el-col :span="9">
            <el-input
              v-model="widget.title"
              placeholder="组件标题"
              maxlength="256"
            />
          </el-col>
          <el-col :span="5">
            <el-select v-model="widget.chartType" class="full-width" placeholder="图表类型">
              <el-option
                v-for="option in CHART_TYPE_OPTIONS"
                :key="option.value"
                :label="option.label"
                :value="option.value"
              />
            </el-select>
          </el-col>
          <el-col :span="10">
            <el-select
              v-model="widget.cubeId"
              class="full-width"
              filterable
              :loading="cubeOptionsLoading"
              :disabled="!canCubeRead"
              placeholder="选择 Cube"
              @change="handleWidgetCubeChange(widget)"
            >
              <el-option
                v-for="option in widgetCubeOptionsFor(widget)"
                :key="option.value"
                :label="option.label"
                :value="option.value"
              />
            </el-select>
          </el-col>
        </el-row>
        <el-row :gutter="12" class="widget-dim-row">
          <el-col :span="12">
            <el-select
              v-model="widget.dimensions"
              class="full-width"
              multiple
              filterable
              collapse-tags
              collapse-tags-tooltip
              :loading="!!cubeDetailLoadingMap[widget.cubeId]"
              :disabled="!canCubeRead || !widgetCubeDetail(widget)"
              placeholder="选择维度（可空）"
            >
              <el-option
                v-for="option in widgetDimensionOptionsFor(widget)"
                :key="option.value"
                :label="option.label"
                :value="option.value"
              />
            </el-select>
          </el-col>
          <el-col :span="12">
            <el-select
              v-model="widget.measures"
              class="full-width"
              multiple
              filterable
              collapse-tags
              collapse-tags-tooltip
              :loading="!!cubeDetailLoadingMap[widget.cubeId]"
              :disabled="!canCubeRead || !widgetCubeDetail(widget)"
              placeholder="选择指标（表格可空；图表至少一个）"
            >
              <el-option
                v-for="option in widgetMeasureOptionsFor(widget)"
                :key="option.value"
                :label="option.label"
                :value="option.value"
              />
            </el-select>
          </el-col>
        </el-row>
        <el-alert
          v-if="widget.cubeId && cubeDetailErrorMap[widget.cubeId]"
          :title="cubeDetailErrorMap[widget.cubeId]"
          type="warning"
          :closable="false"
          show-icon
          class="widget-alert"
        />
        <div class="widget-grid-row">
          <div class="grid-field">
            <span class="grid-label">列位置 X（0-11）</span>
            <el-input-number
              v-model="widget.positionX"
              size="small"
              :min="0"
              :max="11"
              controls-position="right"
            />
          </div>
          <div class="grid-field">
            <span class="grid-label">行位置 Y</span>
            <el-input-number
              v-model="widget.positionY"
              size="small"
              :min="0"
              :max="999"
              controls-position="right"
            />
          </div>
          <div class="grid-field">
            <span class="grid-label">宽度（1-12）</span>
            <el-input-number
              v-model="widget.width"
              size="small"
              :min="1"
              :max="12"
              controls-position="right"
            />
          </div>
          <div class="grid-field">
            <span class="grid-label">高度（1-24）</span>
            <el-input-number
              v-model="widget.height"
              size="small"
              :min="1"
              :max="24"
              controls-position="right"
            />
          </div>
        </div>
        <div class="form-hint">
          12 列网格：X + 宽度不超过 12；预览按 positionY/positionX 排序渲染；维度/指标必须属于所选 Cube。
        </div>
      </div>

      <template #footer>
        <el-button @click="formVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" :disabled="formLoading" @click="submitForm">
          {{ isEdit ? '保存' : '创建' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 预览 -->
    <el-dialog
      v-model="previewVisible"
      :title="previewTarget ? `仪表盘预览 · ${previewTarget.name}` : '仪表盘预览'"
      width="94%"
      top="3vh"
      destroy-on-close
      @closed="handlePreviewClosed"
    >
      <div class="preview-toolbar">
        <div class="preview-toolbar-left">
          <el-tag
            v-if="previewTarget"
            size="small"
            effect="plain"
            :type="previewTarget.enabled ? 'success' : 'info'"
          >
            {{ previewTarget.enabled ? '启用' : '停用' }}
          </el-tag>
          <span v-if="previewTarget" class="muted-text">
            {{ previewTarget.description || '—' }} · 组件 {{ previewWidgets.length }} 个
          </span>
        </div>
        <div class="preview-toolbar-right">
          <el-button
            v-if="canCubeQuery"
            :icon="Refresh"
            :loading="previewRefreshing"
            @click="refreshPreview"
          >
            刷新数据
          </el-button>
        </div>
      </div>
      <el-alert
        v-if="!canCubeQuery"
        title="缺少 analytics:cube:query 权限，无法加载组件数据；仪表盘配置仍可查看。"
        type="warning"
        :closable="false"
        show-icon
        class="load-alert"
      />
      <el-alert
        v-if="canCubeQuery && !canCubeRead"
        title="缺少 analytics:cube:read 权限：表格按查询结果列渲染；折线/柱状图按结果列顺序推断维度与指标（可能不准确），建议授予 Cube 读取权限。"
        type="info"
        :closable="false"
        show-icon
        class="load-alert"
      />
      <el-alert
        v-if="previewError"
        :title="previewError"
        type="error"
        :closable="false"
        show-icon
        class="load-alert"
      />
      <div v-if="previewLoading" v-loading="true" class="preview-loading">正在加载仪表盘…</div>
      <template v-else-if="previewTarget">
        <el-empty
          v-if="previewWidgets.length === 0"
          description="该仪表盘暂无组件"
          :image-size="80"
        />
        <div v-else class="preview-grid">
          <div
            v-for="state in previewWidgets"
            :key="state.key"
            class="widget-card"
            :style="widgetGridStyle(state.widget)"
          >
            <div class="widget-head">
              <div class="widget-title">
                <span>{{ state.widget.title || '未命名组件' }}</span>
                <el-tag size="small" effect="plain" :type="chartTypeTag(state.widget.chartType)">
                  {{ chartTypeLabel(state.widget.chartType) }}
                </el-tag>
              </div>
              <span class="muted-text widget-cube">{{ previewCubeName(state) }}</span>
            </div>
            <div class="widget-body">
              <div v-if="state.loading" v-loading="true" class="widget-loading">查询中…</div>
              <el-alert
                v-else-if="state.error"
                :title="state.error"
                type="error"
                :closable="false"
                show-icon
                class="widget-alert"
              />
              <template v-else>
                <el-alert
                  v-if="state.chartError"
                  :title="state.chartError"
                  type="warning"
                  :closable="false"
                  show-icon
                  class="widget-alert"
                />
                <template v-if="state.widget.chartType === 'TABLE'">
                  <div v-if="state.tableColumns.length > 0" class="widget-table">
                    <el-table
                      :data="state.tableRows"
                      size="small"
                      border
                      stripe
                      height="100%"
                      empty-text="查询结果为空"
                    >
                      <el-table-column
                        v-for="column in state.tableColumns"
                        :key="column.prop"
                        :prop="column.prop"
                        :label="column.name"
                        min-width="110"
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
                  </div>
                  <el-empty v-else description="暂无数据" :image-size="48" />
                </template>
                <template v-else>
                  <AnalyticsChart
                    v-if="state.chartOption"
                    :option="state.chartOption"
                    height="100%"
                  />
                  <el-empty v-else description="暂无可绘制的数据" :image-size="48" />
                </template>
                <div v-if="state.truncated" class="widget-truncated">
                  结果超过预览上限（{{ PREVIEW_ROW_LIMIT }} 行），已截断
                </div>
              </template>
            </div>
          </div>
        </div>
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

.filter-select {
  width: 140px;
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 2px;
}

.dashboard-form :deep(.el-form-item) {
  margin-bottom: 18px;
}

.section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin: 4px 0 8px;
}

.section-title {
  font-size: 14px;
  font-weight: 600;
}

.widget-empty {
  margin-bottom: 10px;
}

.widget-unchanged-hint {
  margin-bottom: 10px;
}

.widget-editor {
  margin-bottom: 12px;
  padding: 10px 12px;
  border: 1px dashed var(--el-border-color);
  border-radius: 8px;
}

.widget-editor-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}

.widget-dim-row {
  margin-top: 8px;
}

.widget-alert {
  margin-top: 8px;
  margin-bottom: 8px;
}

.widget-grid-row {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  margin-top: 10px;
}

.grid-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  width: 160px;
}

.grid-label {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.preview-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 10px;
}

.preview-toolbar-left,
.preview-toolbar-right {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.preview-loading {
  min-height: 140px;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  text-align: center;
}

.preview-grid {
  display: grid;
  grid-template-columns: repeat(12, minmax(0, 1fr));
  grid-auto-rows: 92px;
  gap: 12px;
}

.widget-card {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
}

.widget-head {
  display: flex;
  flex-shrink: 0;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  padding: 8px 10px;
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.widget-title {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  font-size: 13px;
  font-weight: 600;
}

.widget-title > span:first-child {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.widget-cube {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.widget-body {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-height: 0;
  padding: 8px 10px;
  overflow: hidden;
}

.widget-loading {
  flex: 1;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  text-align: center;
}

.widget-table {
  flex: 1;
  min-height: 0;
}

.widget-truncated {
  flex-shrink: 0;
  margin-top: 4px;
  color: var(--el-color-warning);
  font-size: 12px;
}

.column-header {
  display: flex;
  align-items: center;
  gap: 4px;
}

.masked-cell {
  color: var(--el-text-color-secondary);
  font-style: italic;
}
</style>
