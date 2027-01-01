<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import {
  Delete,
  Edit,
  Operation,
  Plus,
  Promotion,
  Refresh,
  Search,
  Tickets,
} from '@element-plus/icons-vue'

import {
  buildWideTable,
  createModel,
  createModelField,
  deleteModel,
  deleteModelField,
  getAsset,
  getModel,
  listAssets,
  listDataSources,
  listModels,
  listWideTableBuilds,
  updateModel,
  updateModelField,
  type ModelQuery,
} from '@/api/governance'
import { HttpError } from '@/api/http'
import { useAuth } from '@/stores/auth'
import type {
  AssetView,
  ColumnView,
  DataSourceView,
  ModelAssetType,
  ModelCreatePayload,
  ModelDetailView,
  ModelFieldPayload,
  ModelFieldView,
  ModelUpdatePayload,
  ModelView,
  WideTableBuildView,
} from '@/types/governance'
import { errorText, showErrorMessage } from '@/utils/feedback'
import { formatDateTime } from '@/utils/format'
import { createLatestRequest, runLatest } from '@/utils/latestRequest'
import {
  MODEL_ASSET_TYPE_OPTIONS,
  assetTypeLabel,
  assetTypeTag,
  isActiveOperationRun,
  isUuid,
  modelAssetTypeValue,
  operationRunStatusLabel,
  operationRunStatusTag,
  shortId,
  type OptionItem,
} from '@/utils/governance'

const auth = useAuth()

const canRead = computed(() => auth.hasPermission('governance:model:read'))
const canCreate = computed(() => auth.hasPermission('governance:model:create'))
const canUpdate = computed(() => auth.hasPermission('governance:model:update'))
const canDelete = computed(() => auth.hasPermission('governance:model:delete'))
const canBuild = computed(() => auth.hasPermission('governance:wide-table:build'))
const canBuildRead = computed(() => auth.hasPermission('governance:wide-table:read'))
const canAssetRead = computed(() => auth.hasPermission('governance:asset:read'))
const canSourceRead = computed(() => auth.hasPermission('governance:source:read'))

/* ---------------- 模型列表 ---------------- */

const keyword = ref('')
const assetTypeFilter = ref('')
const enabledFilter = ref('')
const page = ref(1)
const size = ref(20)
const total = ref(0)
const items = ref<ModelView[]>([])
const loading = ref(false)
const loadError = ref('')
const listRequest = createLatestRequest()
const modelDeletingId = ref<string | null>(null)
const fieldDeletingId = ref<string | null>(null)

function rowIndex(index: number): number {
  return (page.value - 1) * size.value + index + 1
}

async function loadModels(): Promise<void> {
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
        loadError.value = errorText(error, '加载模型与宽表失败')
      },
      onSettled: () => {
        loading.value = false
      },
    },
    () => {
      const query: ModelQuery = {
        page: page.value,
        size: size.value,
        keyword: keyword.value.trim() || undefined,
        assetType: assetTypeFilter.value || undefined,
        enabled:
          enabledFilter.value === 'true'
            ? true
            : enabledFilter.value === 'false'
              ? false
              : undefined,
      }
      return listModels(query)
    },
  )
}

function handleSearch(): void {
  page.value = 1
  void loadModels()
}

function handleReset(): void {
  keyword.value = ''
  assetTypeFilter.value = ''
  enabledFilter.value = ''
  page.value = 1
  void loadModels()
}

function handleSizeChange(): void {
  page.value = 1
  void loadModels()
}

function handleCurrentChange(): void {
  void loadModels()
}

/* ---------------- 数据源选项（宽表目标数据源） ---------------- */

const sourceOptions = ref<DataSourceView[]>([])

async function loadSourceOptions(): Promise<void> {
  if (!canSourceRead.value) {
    return
  }
  try {
    const result = await listDataSources({ page: 1, size: 200 })
    sourceOptions.value = Array.isArray(result.items) ? result.items : []
  } catch {
    sourceOptions.value = []
  }
}

function sourceDisplayName(sourceId: number | null | undefined): string {
  if (sourceId === null || sourceId === undefined) {
    return '—'
  }
  const matched = sourceOptions.value.find((source) => source.id === sourceId)
  return matched ? `${matched.name}（${matched.code}）` : `数据源 #${sourceId}`
}

/* ---------------- 新建 / 编辑模型 ---------------- */

type FormMode = 'create' | 'edit'

interface DraftField {
  key: number
  name: string
  dataType: string
  expression: string
  description: string
  sourceColumnIdsText: string
}

interface ModelForm {
  code: string
  name: string
  assetType: ModelAssetType
  description: string
  enabled: boolean
  definitionSql: string
  targetSourceId: number | null
  targetTableName: string
  targetSchemaName: string
  executionSourceId: number | null
}

const formVisible = ref(false)
const formMode = ref<FormMode>('create')
const editingId = ref<string | null>(null)
const formRef = ref<FormInstance>()
const formLoading = ref(false)
const saving = ref(false)
const isEdit = computed(() => formMode.value === 'edit')
let editSeq = 0
let draftFieldKey = 0

const form = reactive<ModelForm>({
  code: '',
  name: '',
  assetType: 'LOGICAL_MODEL',
  description: '',
  enabled: true,
  definitionSql: '',
  targetSourceId: null,
  targetTableName: '',
  targetSchemaName: '',
  executionSourceId: null,
})

const draftFields = ref<DraftField[]>([])

watch(
  () => form.assetType,
  (value) => {
    if (value !== 'WIDE_TABLE') {
      form.targetSourceId = null
      form.targetTableName = ''
      form.targetSchemaName = ''
    }
    if (value !== 'LOGICAL_MODEL') {
      form.executionSourceId = null
    }
  },
)

const rules = computed<FormRules>(() => ({
  code: isEdit.value
    ? []
    : [
        { required: true, message: '请输入模型编码', trigger: 'blur' },
        { max: 128, message: '模型编码不超过 128 个字符', trigger: 'blur' },
        {
          pattern: /^[A-Za-z0-9][A-Za-z0-9._-]*$/,
          message: '编码仅支持字母、数字、点、下划线和连字符，且以字母或数字开头',
          trigger: 'blur',
        },
      ],
  name: [
    { required: true, message: '请输入模型名称', trigger: 'blur' },
    { max: 256, message: '模型名称不超过 256 个字符', trigger: 'blur' },
  ],
  assetType: [{ required: true, message: '请选择资产类型', trigger: 'change' }],
}))

/** 解析初始字段中逗号/空白分隔的来源列 UUID 文本。 */
function splitSourceColumnIds(text: string): string[] {
  return text
    .split(/[\s,，;；]+/)
    .map((item) => item.trim())
    .filter((item) => item.length > 0)
}

function addDraftField(): void {
  draftFieldKey += 1
  draftFields.value.push({
    key: draftFieldKey,
    name: '',
    dataType: '',
    expression: '',
    description: '',
    sourceColumnIdsText: '',
  })
}

function removeDraftField(index: number): void {
  draftFields.value.splice(index, 1)
}

function resetFormToDefaults(): void {
  form.code = ''
  form.name = ''
  form.assetType = 'LOGICAL_MODEL'
  form.description = ''
  form.enabled = true
  form.definitionSql = ''
  form.targetSourceId = null
  form.targetTableName = ''
  form.targetSchemaName = ''
  form.executionSourceId = null
  draftFields.value = []
}

function openCreate(): void {
  editSeq += 1
  formLoading.value = false
  formMode.value = 'create'
  editingId.value = null
  resetFormToDefaults()
  formVisible.value = true
  void nextTick(() => formRef.value?.clearValidate())
}

function fillFormFromModel(model: ModelView): void {
  form.code = model.code
  form.name = model.name
  form.assetType = modelAssetTypeValue(model.assetType)
  form.description = model.description ?? ''
  form.enabled = model.enabled !== false
  form.definitionSql = model.definitionSql ?? ''
  form.targetSourceId = typeof model.targetSourceId === 'number' ? model.targetSourceId : null
  form.targetTableName = model.targetTableName ?? ''
  form.targetSchemaName = model.targetSchemaName ?? ''
  form.executionSourceId =
    typeof model.executionSourceId === 'number' ? model.executionSourceId : null
}

async function openEdit(rawRow: unknown): Promise<void> {
  const row = rawRow as ModelView
  const seq = ++editSeq
  formMode.value = 'edit'
  editingId.value = row.id
  resetFormToDefaults()
  fillFormFromModel(row)
  formVisible.value = true
  formLoading.value = true
  try {
    // 以最新详情回填，避免用列表快照覆盖并发修改。
    const latest = await getModel(row.id)
    if (seq !== editSeq || formMode.value !== 'edit' || editingId.value !== row.id) {
      return
    }
    fillFormFromModel(latest)
    void nextTick(() => formRef.value?.clearValidate())
  } catch (error) {
    if (seq !== editSeq) {
      return
    }
    showErrorMessage(error, '加载模型详情失败')
    formVisible.value = false
    await loadModels()
  } finally {
    if (seq === editSeq) {
      formLoading.value = false
    }
  }
}

/** 收集初始字段：校验每行字段名与来源列 UUID。返回 null 表示校验失败。 */
function collectDraftFields(): ModelFieldPayload[] | null {
  const result: ModelFieldPayload[] = []
  for (let index = 0; index < draftFields.value.length; index += 1) {
    const draft = draftFields.value[index]
    const name = draft.name.trim()
    if (!name) {
      ElMessage.error(`初始字段第 ${index + 1} 行缺少字段名；不需要的字段行请移除`)
      return null
    }
    const sourceColumnIds = splitSourceColumnIds(draft.sourceColumnIdsText)
    const invalid = sourceColumnIds.filter((item) => !isUuid(item))
    if (invalid.length > 0) {
      ElMessage.error(`字段「${name}」的 sourceColumnIds 含非法 UUID：${invalid.join('、')}`)
      return null
    }
    result.push({
      name,
      dataType: draft.dataType.trim(),
      expression: draft.expression.trim(),
      description: draft.description.trim(),
      sourceColumnIds,
    })
  }
  return result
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
  const assetType = modelAssetTypeValue(form.assetType)
  const targetSourceId =
    assetType === 'WIDE_TABLE' && typeof form.targetSourceId === 'number'
      ? form.targetSourceId
      : null
  const targetTableName = assetType === 'WIDE_TABLE' ? form.targetTableName.trim() : ''
  const targetSchemaName = assetType === 'WIDE_TABLE' ? form.targetSchemaName.trim() : ''
  const executionSourceId =
    assetType === 'LOGICAL_MODEL' && typeof form.executionSourceId === 'number'
      ? form.executionSourceId
      : null
  saving.value = true
  try {
    if (formMode.value === 'create') {
      const fields = collectDraftFields()
      if (fields === null) {
        saving.value = false
        return
      }
      const payload: ModelCreatePayload = {
        code: form.code.trim(),
        name: form.name.trim(),
        assetType,
        description: form.description.trim(),
        enabled: form.enabled,
        definitionSql: form.definitionSql.trim(),
        ...(assetType === 'WIDE_TABLE'
          ? {
              targetSourceId,
              targetTableName,
              targetSchemaName: targetSchemaName || null,
            }
          : { executionSourceId }),
        fields,
      }
      await createModel(payload)
      ElMessage.success('模型已创建')
    } else if (editingId.value !== null) {
      const payload: ModelUpdatePayload = {
        name: form.name.trim(),
        description: form.description.trim(),
        enabled: form.enabled,
        definitionSql: form.definitionSql.trim(),
        ...(assetType === 'WIDE_TABLE'
          ? {
              targetSourceId,
              // 4B/7C 约定：显式 null 表示清空目标字段；有值时按字符串提交。
              targetTableName: targetTableName || null,
              targetSchemaName: targetSchemaName || null,
            }
          : { executionSourceId }),
      }
      await updateModel(editingId.value, payload)
      ElMessage.success('模型已更新')
    }
    formVisible.value = false
    await loadModels()
  } catch (error) {
    showErrorMessage(error, '保存模型失败')
    if (error instanceof HttpError && (error.status === 409 || error.status === 404)) {
      await loadModels()
    }
  } finally {
    saving.value = false
  }
}

async function handleDelete(rawRow: unknown): Promise<void> {
  const row = rawRow as ModelView
  if (modelDeletingId.value !== null) {
    return
  }
  // 确认框前先占用删除锁，避免确认期间重复点击并发删除。
  modelDeletingId.value = row.id
  try {
    try {
      await ElMessageBox.confirm(
        `删除「${row.name || row.code}」将同时清理其字段、字段血缘与分类分配，且不可恢复；存在质量规则时会被拒绝。确认删除？`,
        '删除模型',
        { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    await deleteModel(row.id)
    ElMessage.success('模型已删除')
    if (items.value.length === 1 && page.value > 1) {
      page.value -= 1
    }
    await loadModels()
  } catch (error) {
    showErrorMessage(error, '删除模型失败')
    if (error instanceof HttpError && (error.status === 409 || error.status === 404)) {
      await loadModels()
    }
  } finally {
    modelDeletingId.value = null
  }
}

/* ---------------- 字段管理抽屉 ---------------- */

const fieldDrawerVisible = ref(false)
const fieldTarget = ref<ModelView | null>(null)
const fieldDetail = ref<ModelDetailView | null>(null)
const fieldLoading = ref(false)
const fieldError = ref('')
let fieldSeq = 0

/** 兼容后端可能返回 fields 或 columns 的详情结构，缺失时安全降级为空数组。 */
function normalizeModelDetail(raw: ModelDetailView): ModelDetailView {
  const record = raw as unknown as Record<string, unknown>
  const fieldsRaw = Array.isArray(record.fields)
    ? record.fields
    : Array.isArray(record.columns)
      ? record.columns
      : []
  return { ...raw, fields: fieldsRaw as ModelFieldView[] }
}

async function loadFieldDetail(modelId: string): Promise<void> {
  const seq = ++fieldSeq
  fieldLoading.value = true
  fieldError.value = ''
  try {
    const result = await getModel(modelId)
    if (seq !== fieldSeq) {
      return
    }
    fieldDetail.value = normalizeModelDetail(result)
  } catch (error) {
    if (seq !== fieldSeq) {
      return
    }
    fieldError.value = errorText(error, '加载模型字段失败')
  } finally {
    if (seq === fieldSeq) {
      fieldLoading.value = false
    }
  }
}

function openFields(rawRow: unknown): void {
  const row = rawRow as ModelView
  fieldTarget.value = row
  fieldDetail.value = null
  fieldError.value = ''
  fieldDrawerVisible.value = true
  void loadFieldDetail(row.id)
}

function handleFieldDrawerClosed(): void {
  fieldSeq += 1
  fieldTarget.value = null
  fieldDetail.value = null
  fieldError.value = ''
  fieldLoading.value = false
}

async function refreshFieldDetail(): Promise<void> {
  const modelId = fieldTarget.value?.id
  if (modelId) {
    await loadFieldDetail(modelId)
  }
}

/* ---------------- 新增 / 编辑字段 ---------------- */

const fieldDialogVisible = ref(false)
const fieldDialogMode = ref<'create' | 'edit'>('create')
const fieldEditingId = ref<string | null>(null)
const fieldFormRef = ref<FormInstance>()
const fieldSaving = ref(false)
const fieldIsEdit = computed(() => fieldDialogMode.value === 'edit')
const fieldForm = reactive({
  name: '',
  dataType: '',
  expression: '',
  description: '',
  sourceColumnIds: [] as string[],
})

const fieldRules: FormRules = {
  name: [
    { required: true, message: '请输入字段名', trigger: 'blur' },
    { max: 256, message: '字段名不超过 256 个字符', trigger: 'blur' },
  ],
}

/* 来源列选择器：从资产列中挑选，也支持直接输入 UUID。 */
const pickerAssets = ref<AssetView[]>([])
const pickerAssetsLoading = ref(false)
const pickerAssetsError = ref('')
const pickerAssetKeyword = ref('')
const pickerAssetId = ref('')
const pickedColumns = ref<ColumnView[]>([])
const pickedColumnsLoading = ref(false)
const columnLabelCache = reactive<Record<string, string>>({})
const pickerAssetsRequest = createLatestRequest()
const pickerColumnsRequest = createLatestRequest()

const sourceColumnOptions = computed<OptionItem[]>(() => {
  const options: OptionItem[] = []
  const seen = new Set<string>()
  for (const id of fieldForm.sourceColumnIds) {
    if (!seen.has(id)) {
      seen.add(id)
      options.push({ value: id, label: columnLabelCache[id] || id })
    }
  }
  for (const column of pickedColumns.value) {
    if (!seen.has(column.id)) {
      seen.add(column.id)
      options.push({ value: column.id, label: `${column.name}（${shortId(column.id)}）` })
    }
  }
  return options
})

async function loadPickerAssets(): Promise<void> {
  if (!canAssetRead.value) {
    return
  }
  await runLatest(
    pickerAssetsRequest,
    {
      onStart: () => {
        pickerAssetsLoading.value = true
        pickerAssetsError.value = ''
      },
      onSuccess: (result) => {
        pickerAssets.value = Array.isArray(result.items) ? result.items : []
      },
      onError: (error) => {
        pickerAssetsError.value = errorText(error, '加载资产列表失败')
      },
      onSettled: () => {
        pickerAssetsLoading.value = false
      },
    },
    () =>
      listAssets({
        page: 1,
        size: 50,
        keyword: pickerAssetKeyword.value.trim() || undefined,
      }),
  )
}

async function handlePickerAssetChange(value: string): Promise<void> {
  const token = pickerColumnsRequest.begin()
  if (!value) {
    pickedColumns.value = []
    pickedColumnsLoading.value = false
    return
  }
  pickedColumnsLoading.value = true
  try {
    const detail = await getAsset(value)
    if (!pickerColumnsRequest.isCurrent(token)) {
      return
    }
    const columns = Array.isArray(detail.columns) ? detail.columns : []
    pickedColumns.value = columns
    for (const column of columns) {
      columnLabelCache[column.id] = `${column.name}（${shortId(column.id)}）`
    }
  } catch (error) {
    if (!pickerColumnsRequest.isCurrent(token)) {
      return
    }
    pickedColumns.value = []
    showErrorMessage(error, '加载资产列失败')
  } finally {
    if (pickerColumnsRequest.isCurrent(token)) {
      pickedColumnsLoading.value = false
    }
  }
}

function openFieldCreate(): void {
  if (!fieldTarget.value) {
    return
  }
  pickerColumnsRequest.invalidate()
  pickedColumnsLoading.value = false
  fieldDialogMode.value = 'create'
  fieldEditingId.value = null
  fieldForm.name = ''
  fieldForm.dataType = ''
  fieldForm.expression = ''
  fieldForm.description = ''
  fieldForm.sourceColumnIds = []
  pickerAssetId.value = ''
  pickedColumns.value = []
  pickerAssetsError.value = ''
  fieldDialogVisible.value = true
  if (canAssetRead.value && pickerAssets.value.length === 0) {
    void loadPickerAssets()
  }
  void nextTick(() => fieldFormRef.value?.clearValidate())
}

function openFieldEdit(rawRow: unknown): void {
  const row = rawRow as ModelFieldView
  pickerColumnsRequest.invalidate()
  pickedColumnsLoading.value = false
  fieldDialogMode.value = 'edit'
  fieldEditingId.value = row.id
  fieldForm.name = row.name
  fieldForm.dataType = row.dataType ?? ''
  fieldForm.expression = row.expression ?? ''
  fieldForm.description = row.description ?? ''
  fieldForm.sourceColumnIds = Array.isArray(row.sourceColumnIds)
    ? row.sourceColumnIds.filter((item): item is string => typeof item === 'string')
    : []
  pickerAssetId.value = ''
  pickedColumns.value = []
  pickerAssetsError.value = ''
  fieldDialogVisible.value = true
  if (canAssetRead.value && pickerAssets.value.length === 0) {
    void loadPickerAssets()
  }
  void nextTick(() => fieldFormRef.value?.clearValidate())
}

async function submitFieldForm(): Promise<void> {
  const modelId = fieldTarget.value?.id
  const instance = fieldFormRef.value
  if (!modelId || !instance || fieldSaving.value) {
    return
  }
  const valid = await instance.validate().catch(() => false)
  if (!valid) {
    return
  }
  const sourceColumnIds = fieldForm.sourceColumnIds
    .map((item) => String(item).trim())
    .filter((item) => item.length > 0)
  const invalid = sourceColumnIds.filter((item) => !isUuid(item))
  if (invalid.length > 0) {
    ElMessage.error(`sourceColumnIds 含非法 UUID：${invalid.join('、')}`)
    return
  }
  const payload: ModelFieldPayload = {
    name: fieldForm.name.trim(),
    dataType: fieldForm.dataType.trim(),
    expression: fieldForm.expression.trim(),
    description: fieldForm.description.trim(),
    sourceColumnIds,
  }
  fieldSaving.value = true
  try {
    if (fieldDialogMode.value === 'create') {
      await createModelField(modelId, payload)
      ElMessage.success('字段已新增')
    } else if (fieldEditingId.value !== null) {
      await updateModelField(modelId, fieldEditingId.value, payload)
      ElMessage.success('字段已更新')
    }
    fieldDialogVisible.value = false
    await refreshFieldDetail()
  } catch (error) {
    showErrorMessage(error, '保存字段失败')
    if (error instanceof HttpError && error.status === 409) {
      await refreshFieldDetail()
    }
  } finally {
    fieldSaving.value = false
  }
}

async function handleFieldDelete(rawRow: unknown): Promise<void> {
  const modelId = fieldTarget.value?.id
  const row = rawRow as ModelFieldView
  if (!modelId || fieldDeletingId.value !== null) {
    return
  }
  // 确认框前先占用删除锁，避免确认期间重复点击并发删除。
  fieldDeletingId.value = row.id
  try {
    try {
      await ElMessageBox.confirm(
        `删除字段「${row.name}」将同时清理其来源列血缘与分类分配，且不可恢复；存在质量规则时会被拒绝。确认删除？`,
        '删除字段',
        { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    await deleteModelField(modelId, row.id)
    ElMessage.success('字段已删除')
    await refreshFieldDetail()
  } catch (error) {
    showErrorMessage(error, '删除字段失败')
    if (error instanceof HttpError && error.status === 409) {
      await refreshFieldDetail()
    }
  } finally {
    fieldDeletingId.value = null
  }
}

/* ---------------- 宽表物化 ---------------- */

/** 返回宽表物化的前端前置校验失败原因；空字符串表示可提交（后端仍会校验）。 */
function buildPrerequisiteReason(row: ModelView): string {
  if (row.assetType !== 'WIDE_TABLE') {
    return '仅宽表（WIDE_TABLE）支持物化'
  }
  if (row.enabled === false) {
    return '宽表已停用'
  }
  if (!row.definitionSql || !row.definitionSql.trim()) {
    return '缺少定义 SQL（definitionSql）'
  }
  if (row.targetSourceId === null || row.targetSourceId === undefined) {
    return '缺少目标数据源'
  }
  if (!row.targetSchemaName || !row.targetSchemaName.trim()) {
    return '缺少目标 schema（targetSchemaName）'
  }
  if (!row.targetTableName || !row.targetTableName.trim()) {
    return '缺少目标表名（targetTableName）'
  }
  return ''
}

const buildBusyId = ref('')
const buildHistoryVisible = ref(false)
const buildTarget = ref<ModelView | null>(null)
const buildHistoryTitle = computed(() =>
  buildTarget.value
    ? `构建历史 · ${buildTarget.value.name || buildTarget.value.code}`
    : '构建历史',
)
const buildPage = ref(1)
const buildSize = ref(10)
const buildTotal = ref(0)
const builds = ref<WideTableBuildView[]>([])
const buildsLoading = ref(false)
const buildsError = ref('')
let buildSeq = 0
let buildPollTimer: ReturnType<typeof setInterval> | null = null

function stopBuildPolling(): void {
  if (buildPollTimer !== null) {
    clearInterval(buildPollTimer)
    buildPollTimer = null
  }
}

function ensureBuildPolling(): void {
  if (buildHistoryVisible.value && builds.value.some((build) => isActiveOperationRun(build.status))) {
    if (buildPollTimer === null) {
      buildPollTimer = setInterval(() => {
        void loadBuilds(true)
      }, 3000)
    }
  } else {
    const wasPolling = buildPollTimer !== null
    stopBuildPolling()
    // 物化运行从排队/运行中变为终态后刷新模型列表，展示 materializedAssetId 与物化时间。
    if (wasPolling) {
      void loadModels()
    }
  }
}

async function loadBuilds(silent = false): Promise<void> {
  const target = buildTarget.value
  if (!target || !canBuildRead.value) {
    return
  }
  const seq = ++buildSeq
  if (!silent) {
    buildsLoading.value = true
    buildsError.value = ''
  }
  try {
    const result = await listWideTableBuilds(target.id, {
      page: buildPage.value,
      size: buildSize.value,
    })
    if (seq !== buildSeq || buildTarget.value?.id !== target.id) {
      return
    }
    builds.value = Array.isArray(result.items) ? result.items : []
    buildTotal.value = typeof result.total === 'number' ? result.total : builds.value.length
    if (typeof result.page === 'number' && result.page > 0) {
      buildPage.value = result.page
    }
    if (typeof result.size === 'number' && result.size > 0) {
      buildSize.value = result.size
    }
    ensureBuildPolling()
  } catch (error) {
    if (seq === buildSeq) {
      stopBuildPolling()
      if (!silent) {
        buildsError.value = errorText(error, '加载构建历史失败')
      }
    }
  } finally {
    if (seq === buildSeq) {
      buildsLoading.value = false
    }
  }
}

function openBuildHistory(rawRow: unknown): void {
  const row = rawRow as ModelView
  if (!canBuildRead.value) {
    return
  }
  stopBuildPolling()
  buildSeq += 1
  buildTarget.value = row
  buildPage.value = 1
  buildSize.value = 10
  builds.value = []
  buildTotal.value = 0
  buildsError.value = ''
  buildHistoryVisible.value = true
  void loadBuilds()
}

function handleBuildHistoryClosed(): void {
  stopBuildPolling()
  buildSeq += 1
  buildTarget.value = null
  builds.value = []
  buildsError.value = ''
  buildsLoading.value = false
}

function handleBuildSizeChange(): void {
  buildPage.value = 1
  void loadBuilds()
}

function handleBuildPageChange(): void {
  void loadBuilds()
}

async function handleBuild(rawRow: unknown): Promise<void> {
  const row = rawRow as ModelView
  if (!canBuild.value || buildBusyId.value) {
    return
  }
  // 物化前需要先读详情并弹确认框：从进入处理器起就占用 busy，避免确认期间重复触发。
  buildBusyId.value = row.id
  try {
    let latest: ModelView
    try {
      // 以最新详情校验前置条件，避免用列表快照误判或覆盖并发修改。
      latest = await getModel(row.id)
    } catch (error) {
      showErrorMessage(error, '加载宽表详情失败')
      return
    }
    const reason = buildPrerequisiteReason(latest)
    if (reason) {
      ElMessage.warning(`暂不能物化：${reason}`)
      return
    }
    try {
      await ElMessageBox.confirm(
        `将全量重建宽表「${latest.name || latest.code}」的目标表 ${latest.targetSchemaName}.${latest.targetTableName}（临时表构建后切换，失败保留旧表）；目标表已存在但未关联本宽表时后端会拒绝。成功后自动刷新目标元数据并关联物理资产。确认物化？`,
        '物化宽表',
        { type: 'warning', confirmButtonText: '物化', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    const build = await buildWideTable(row.id)
    ElMessage.success(build?.runId ? `已提交物化，运行 ID：${build.runId}` : '已提交物化')
    await loadModels()
    if (canBuildRead.value) {
      openBuildHistory(latest)
    }
  } catch (error) {
    showErrorMessage(error, '物化宽表失败')
    if (error instanceof HttpError && (error.status === 409 || error.status === 400 || error.status === 404)) {
      await loadModels()
    }
  } finally {
    buildBusyId.value = ''
  }
}

onMounted(() => {
  if (canRead.value) {
    void loadModels()
  }
  if (canSourceRead.value) {
    void loadSourceOptions()
  }
})

// 刷新认证信息后若获得读取权限，自动加载模型/宽表列表与数据源选项。
watch(canRead, (allowed) => {
  if (allowed) {
    void loadModels()
  }
})
watch(canSourceRead, (allowed) => {
  if (allowed) {
    void loadSourceOptions()
  }
})

onBeforeUnmount(() => {
  stopBuildPolling()
})
</script>

<template>
  <div class="page">
    <el-card shadow="never" class="page-card">
      <el-alert
        v-if="!canRead"
        title="缺少 governance:model:read 权限"
        type="warning"
        :closable="false"
        show-icon
      />
      <p v-if="!canRead" class="no-permission-hint">
        当前账号没有查看模型与宽表的权限，页面不会请求模型列表。请联系管理员分配
        governance:model:read 权限，然后刷新认证信息或重新进入本页。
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
            v-model="assetTypeFilter"
            placeholder="全部类型"
            clearable
            class="filter-select"
            @change="handleSearch"
          >
            <el-option
              v-for="option in MODEL_ASSET_TYPE_OPTIONS"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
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
          <span class="muted-text">
            逻辑模型：绑定执行数据源 + 定义 SQL 后可被数据集查询；宽表：配置目标 schema/表后可物化，成功后自动关联物理资产并在资产目录可见；执行源与定义 SQL 属受信任建模配置
          </span>
        </div>
        <div class="page-toolbar-right">
          <el-button :icon="Refresh" :loading="loading" @click="loadModels">刷新</el-button>
          <el-button v-if="canCreate" type="primary" :icon="Plus" @click="openCreate">
            新建模型
          </el-button>
        </div>
      </div>

      <el-alert
        v-if="canRead"
        title="受信任建模提示"
        type="info"
        :closable="false"
        show-icon
        class="load-alert"
        description="逻辑模型的执行数据源（executionSourceId）与定义 SQL（definitionSql）、宽表的来源 SQL 与目标表由具备建模权限（governance:model:create/update）的受信任用户配置；它们会影响数据集查询结果与物理来源列权限路径，不是普通用户在查询时输入的 SQL，请仅由受信任建模人员配置经审核的查询与数据源。注意：定义 SQL 可以读取执行源中未在字段 sourceColumnIds 声明的物理列，而数据权限只覆盖已声明的物理来源列；因此建模权限（governance:model:update）是信任边界，需限制授予。"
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
        empty-text="暂无模型或宽表"
      >
        <el-table-column type="index" label="#" width="60" :index="rowIndex" />
        <el-table-column label="类型" width="110">
          <template #default="{ row }">
            <el-tag size="small" effect="plain" :type="assetTypeTag(row.assetType)">
              {{ assetTypeLabel(row.assetType) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="编码" min-width="170" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="code-text">{{ row.code }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="name" label="名称" min-width="150" show-overflow-tooltip />
        <el-table-column label="启用" width="90" align="center">
          <template #default="{ row }">
            <el-tag size="small" effect="plain" :type="row.enabled ? 'success' : 'info'">
              {{ row.enabled ? '启用' : '停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="执行 / 目标" min-width="230" show-overflow-tooltip>
          <template #default="{ row }">
            <template v-if="row.assetType === 'LOGICAL_MODEL'">
              <span class="muted-text">执行数据源：</span>{{ sourceDisplayName(row.executionSourceId) }}
            </template>
            <template v-else-if="row.assetType === 'WIDE_TABLE'">
              <span class="muted-text">目标：</span>{{ sourceDisplayName(row.targetSourceId) }}
              <span class="muted-text"> / </span>{{ row.targetSchemaName || '—' }}.{{ row.targetTableName || '—' }}
            </template>
            <span v-else class="muted-text">—</span>
          </template>
        </el-table-column>
        <el-table-column label="物化状态" width="190">
          <template #default="{ row }">
            <template v-if="row.assetType === 'WIDE_TABLE'">
              <template v-if="row.materializedAssetId">
                <el-tooltip
                  :content="`物理资产 ID：${row.materializedAssetId}${row.materializedAt ? `；物化时间：${formatDateTime(row.materializedAt)}` : ''}`"
                  placement="top"
                >
                  <el-tag size="small" effect="plain" type="success">
                    已物化 · {{ shortId(row.materializedAssetId) }}
                  </el-tag>
                </el-tooltip>
              </template>
              <el-tag v-else size="small" effect="plain" type="info">未物化</el-tag>
            </template>
            <span v-else class="muted-text">—</span>
          </template>
        </el-table-column>
        <el-table-column label="描述" min-width="180" show-overflow-tooltip>
          <template #default="{ row }">{{ row.description || '—' }}</template>
        </el-table-column>
        <el-table-column label="更新时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="400" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button link type="primary" :icon="Operation" @click="openFields(row)">
                字段管理
              </el-button>
              <el-button
                v-if="row.assetType === 'WIDE_TABLE' && canBuild"
                link
                type="primary"
                :icon="Promotion"
                :loading="buildBusyId === row.id"
                :disabled="buildBusyId !== ''"
                title="全量物化到目标表（成功后关联物理资产）"
                @click="handleBuild(row)"
              >
                物化
              </el-button>
              <el-button
                v-if="row.assetType === 'WIDE_TABLE' && canBuildRead"
                link
                type="primary"
                :icon="Tickets"
                @click="openBuildHistory(row)"
              >
                构建历史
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
                :loading="modelDeletingId === row.id"
                :disabled="modelDeletingId !== null"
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

    <!-- 新建 / 编辑模型 -->
    <el-dialog
      v-model="formVisible"
      :title="isEdit ? '编辑模型' : '新建模型 / 宽表'"
      width="820px"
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
        class="model-form"
        @submit.prevent
      >
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="模型编码" prop="code">
              <el-input
                v-model="form.code"
                :disabled="isEdit"
                placeholder="唯一标识，如 orders_model"
                maxlength="128"
                autocomplete="off"
              />
              <div class="form-hint">
                {{ isEdit ? '模型编码创建后不可修改' : '全局唯一，创建后不可修改' }}
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="模型名称" prop="name">
              <el-input v-model="form.name" placeholder="如：订单模型" maxlength="256" />
            </el-form-item>
          </el-col>
        </el-row>

        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="资产类型" prop="assetType">
              <el-select
                v-model="form.assetType"
                class="full-width"
                :disabled="isEdit"
                placeholder="请选择资产类型"
              >
                <el-option
                  v-for="option in MODEL_ASSET_TYPE_OPTIONS"
                  :key="option.value"
                  :label="option.label"
                  :value="option.value"
                />
              </el-select>
              <div class="form-hint">
                {{ isEdit ? '资产类型创建后不可修改' : '仅支持逻辑模型（LOGICAL_MODEL）与宽表（WIDE_TABLE）' }}
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="启用">
              <el-switch v-model="form.enabled" />
            </el-form-item>
          </el-col>
        </el-row>

        <el-alert
          v-if="form.assetType === 'LOGICAL_MODEL' || form.assetType === 'WIDE_TABLE'"
          title="受信任建模提示"
          type="warning"
          :closable="false"
          show-icon
          class="inline-alert"
          description="执行数据源（executionSourceId）与定义 SQL（definitionSql）由具备建模权限的受信任用户配置，不是普通用户查询时输入的 SQL。逻辑模型会按执行数据源将定义 SQL 包装为子查询/视图，宽表物化会按定义 SQL 读取并写入目标表；字段的物理来源列会参与查询权限路径，请仅绑定可信数据源和经过审核的查询。注意：定义 SQL 可以读取执行源中未在字段 sourceColumnIds 声明的物理列，而数据权限只覆盖已声明的物理来源列；因此建模权限（governance:model:update）是信任边界，需限制授予。"
        />

        <template v-if="form.assetType === 'LOGICAL_MODEL'">
          <el-form-item label="执行数据源（executionSourceId）">
            <el-select
              v-if="canSourceRead && sourceOptions.length > 0"
              v-model="form.executionSourceId"
              class="full-width"
              clearable
              filterable
              placeholder="选择逻辑模型执行 definition_sql 的数据源"
            >
              <el-option
                v-for="source in sourceOptions"
                :key="source.id"
                :label="`${source.name}（${source.code}）· ${source.sourceType}${source.enabled === false ? ' · 已停用' : ''}`"
                :value="source.id"
                :disabled="source.enabled === false"
              />
            </el-select>
            <el-input-number
              v-else
              v-model="form.executionSourceId"
              class="full-width"
              :min="1"
              :controls="false"
              placeholder="可选，执行数据源 ID"
            />
            <div class="form-hint">
              逻辑模型通过“执行数据源 + 定义 SQL”执行并作为数据集基座；需绑定启用的数据源，且提供
              definition_sql。清空后保存会显式发送 null 取消绑定。当前 Phase 7 对 PostgreSQL/MySQL
              提供完整执行支持，其他类型以后端校验为准。该绑定属于受信任建模配置，会影响数据集查询与
              物理来源列权限路径，仅具备建模权限的用户可修改。
            </div>
          </el-form-item>
        </template>

        <template v-if="form.assetType === 'WIDE_TABLE'">
          <el-row :gutter="16">
            <el-col :span="12">
              <el-form-item label="目标数据源（物化目标）">
                <el-select
                  v-if="canSourceRead && sourceOptions.length > 0"
                  v-model="form.targetSourceId"
                  class="full-width"
                  clearable
                  filterable
                  placeholder="选择启用的 PostgreSQL / MySQL 目标数据源"
                >
                  <el-option
                    v-for="source in sourceOptions"
                    :key="source.id"
                    :label="`${source.name}（${source.code}）· ${source.sourceType}${source.enabled === false ? ' · 已停用' : ''}`"
                    :value="source.id"
                    :disabled="source.enabled === false"
                  />
                </el-select>
                <el-input-number
                  v-else
                  v-model="form.targetSourceId"
                  class="full-width"
                  :min="1"
                  :controls="false"
                  placeholder="可选，目标数据源 ID"
                />
                <div class="form-hint">
                  宽表物化的目标数据源，物化前必填；无数据源列表权限时可填写数据源 ID。
                  清空后保存会显式发送 null 清除已记录的目标数据源。
                </div>
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="目标表名（targetTableName）">
                <el-input
                  v-model="form.targetTableName"
                  maxlength="256"
                  placeholder="可选，如 dws_orders_wide"
                />
                <div class="form-hint">
                  宽表物化的目标表名，物化前必填；清空后保存会显式发送 null 清除已记录的目标表名。
                </div>
              </el-form-item>
            </el-col>
          </el-row>
          <el-form-item label="目标 schema / 数据库名（targetSchemaName）">
            <el-input
              v-model="form.targetSchemaName"
              maxlength="128"
              placeholder="物化必填，如 public（PostgreSQL）或数据库名（MySQL）"
              autocomplete="off"
            />
            <div class="form-hint">
              宽表物化的目标 schema；物化前必填，清空后保存会显式发送 null 清除。
              物化时会校验目标表归属：目标表已存在但未关联本宽表时会被拒绝，不会覆盖未知表。
            </div>
          </el-form-item>
        </template>

        <el-form-item label="描述">
          <el-input
            v-model="form.description"
            type="textarea"
            :rows="2"
            maxlength="1024"
            show-word-limit
            placeholder="可选，说明模型用途"
          />
        </el-form-item>

        <el-form-item label="定义 SQL">
          <el-input
            v-model="form.definitionSql"
            type="textarea"
            :rows="3"
            placeholder="如 select o.id, o.amount from public.orders o"
          />
          <div class="form-hint">
            {{
              form.assetType === 'WIDE_TABLE'
                ? '宽表物化的来源查询，物化前必须填写（全量重建，临时表构建后切换）。定义 SQL 属受信任建模配置，会影响数据查询与权限路径，请由具备建模权限的受信任用户审核后填写。定义 SQL 可读取执行源中未在 sourceColumnIds 声明的物理列；数据权限只覆盖已声明的物理来源列，建模权限（governance:model:update）是信任边界，需限制授予。'
                : '逻辑模型查询时按执行数据源包装为子查询/视图，字段名映射为子查询输出列；作为数据集基座前必须填写。定义 SQL 属受信任建模配置，会影响数据查询与字段物理来源权限路径，请由具备建模权限的受信任用户审核后填写。定义 SQL 可读取执行源中未在 sourceColumnIds 声明的物理列；数据权限只覆盖已声明的物理来源列，建模权限（governance:model:update）是信任边界，需限制授予。'
            }}
          </div>
        </el-form-item>

        <template v-if="!isEdit">
          <div class="draft-head">
            <span class="section-title">初始字段（可选）</span>
            <el-button size="small" :icon="Plus" @click="addDraftField">添加字段</el-button>
          </div>
          <div class="form-hint draft-hint">
            字段的 sourceColumnIds 用于生成 COLUMN→COLUMN 血缘（origin=MODEL_MAPPING 或
            WIDE_TABLE）；创建后也可在“字段管理”继续维护。
          </div>
          <div v-for="(field, index) in draftFields" :key="field.key" class="draft-field">
            <div class="draft-field-head">
              <span class="muted-text">字段 {{ index + 1 }}</span>
              <el-button link type="danger" :icon="Delete" @click="removeDraftField(index)">
                移除
              </el-button>
            </div>
            <el-row :gutter="12">
              <el-col :span="8">
                <el-input v-model="field.name" placeholder="字段名，如 order_id" maxlength="256" />
              </el-col>
              <el-col :span="8">
                <el-input v-model="field.dataType" placeholder="类型，如 BIGINT" maxlength="128" />
              </el-col>
              <el-col :span="8">
                <el-input v-model="field.expression" placeholder="表达式，如 o.id" />
              </el-col>
            </el-row>
            <el-row :gutter="12" class="draft-field-row">
              <el-col :span="10">
                <el-input v-model="field.description" placeholder="字段描述" maxlength="1024" />
              </el-col>
              <el-col :span="14">
                <el-input
                  v-model="field.sourceColumnIdsText"
                  placeholder="来源列 UUID，多个用逗号或空格分隔（可选）"
                />
              </el-col>
            </el-row>
          </div>
        </template>
      </el-form>
      <template #footer>
        <el-button @click="formVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" :disabled="formLoading" @click="submitForm">
          {{ isEdit ? '保存' : '创建' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 字段管理抽屉 -->
    <el-drawer
      v-model="fieldDrawerVisible"
      :title="fieldTarget ? `字段管理 · ${fieldTarget.name}` : '字段管理'"
      size="72%"
      destroy-on-close
      @closed="handleFieldDrawerClosed"
    >
      <div class="field-toolbar">
        <div class="field-toolbar-left">
          <el-tag v-if="fieldTarget" size="small" effect="plain" :type="assetTypeTag(fieldTarget.assetType)">
            {{ assetTypeLabel(fieldTarget.assetType) }}
          </el-tag>
          <span v-if="fieldTarget" class="code-text">{{ fieldTarget.code }}</span>
          <span class="muted-text">
            字段 ID 即 gov_column.id（稳定 UUID）；sourceColumnIds 会生成列级血缘。
          </span>
        </div>
        <div class="field-toolbar-right">
          <el-button :icon="Refresh" :loading="fieldLoading" @click="refreshFieldDetail">
            刷新
          </el-button>
          <el-button
            v-if="canUpdate && fieldTarget"
            type="primary"
            :icon="Plus"
            @click="openFieldCreate"
          >
            新增字段
          </el-button>
        </div>
      </div>

      <el-alert
        v-if="fieldError"
        :title="fieldError"
        type="error"
        :closable="false"
        show-icon
        class="load-alert"
      />

      <el-table
        v-loading="fieldLoading"
        :data="fieldDetail?.fields ?? []"
        row-key="id"
        empty-text="暂无字段；可点击“新增字段”维护"
      >
        <el-table-column label="序号" width="80">
          <template #default="{ row, $index }">
            {{ typeof row.ordinalPosition === 'number' ? row.ordinalPosition : $index + 1 }}
          </template>
        </el-table-column>
        <el-table-column label="字段名" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="code-text">{{ row.name }}</span>
          </template>
        </el-table-column>
        <el-table-column label="字段 ID" width="130">
          <template #default="{ row }">
            <el-tooltip :content="row.id" placement="top">
              <span class="code-text">{{ shortId(row.id) }}</span>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column label="类型" width="120" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="code-text">{{ row.dataType || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="表达式" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="code-text">{{ row.expression || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="描述" min-width="140" show-overflow-tooltip>
          <template #default="{ row }">{{ row.description || '—' }}</template>
        </el-table-column>
        <el-table-column label="来源列（sourceColumnIds）" min-width="200">
          <template #default="{ row }">
            <div v-if="(row.sourceColumnIds ?? []).length > 0" class="tag-list">
              <el-tooltip
                v-for="columnId in row.sourceColumnIds ?? []"
                :key="columnId"
                :content="columnId"
                placement="top"
              >
                <el-tag size="small" effect="plain" type="info" class="code-text">
                  {{ shortId(columnId) }}
                </el-tag>
              </el-tooltip>
            </div>
            <span v-else class="muted-text">—</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="80" align="center">
          <template #default="{ row }">
            <el-tag size="small" effect="plain" :type="row.active === false ? 'danger' : 'success'">
              {{ row.active === false ? '失效' : '有效' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="140" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button
                v-if="canUpdate"
                link
                type="primary"
                :icon="Edit"
                @click="openFieldEdit(row)"
              >
                编辑
              </el-button>
              <el-button
                v-if="canUpdate"
                link
                type="danger"
                :icon="Delete"
                :loading="fieldDeletingId === row.id"
                :disabled="fieldDeletingId !== null"
                @click="handleFieldDelete(row)"
              >
                删除
              </el-button>
              <span v-if="!canUpdate" class="muted-text">—</span>
            </div>
          </template>
        </el-table-column>
      </el-table>
    </el-drawer>

    <!-- 新增 / 编辑字段 -->
    <el-dialog
      v-model="fieldDialogVisible"
      :title="fieldIsEdit ? '编辑字段' : '新增字段'"
      width="760px"
      top="6vh"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <el-form
        ref="fieldFormRef"
        :model="fieldForm"
        :rules="fieldRules"
        label-position="top"
        class="field-form"
        @submit.prevent
      >
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="字段名" prop="name">
              <el-input
                v-model="fieldForm.name"
                placeholder="如：order_id"
                maxlength="256"
                autocomplete="off"
              />
              <div v-if="fieldIsEdit" class="form-hint">
                字段 ID（稳定 UUID）：<span class="code-text">{{ fieldEditingId || '—' }}</span>
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="数据类型">
              <el-input
                v-model="fieldForm.dataType"
                placeholder="如：BIGINT、VARCHAR(64)"
                maxlength="128"
              />
            </el-form-item>
          </el-col>
        </el-row>

        <el-form-item label="表达式">
          <el-input
            v-model="fieldForm.expression"
            placeholder="如：o.id；逻辑字段的来源表达式"
          />
        </el-form-item>

        <el-form-item label="字段描述">
          <el-input
            v-model="fieldForm.description"
            type="textarea"
            :rows="2"
            maxlength="1024"
            show-word-limit
            placeholder="可选，说明字段含义"
          />
        </el-form-item>

        <el-form-item label="来源列（sourceColumnIds）">
          <div class="source-column-panel">
            <template v-if="canAssetRead">
              <div class="picker-row">
                <el-input
                  v-model="pickerAssetKeyword"
                  placeholder="搜索资产编码或名称"
                  clearable
                  class="picker-search"
                  @keyup.enter="loadPickerAssets"
                  @clear="loadPickerAssets"
                />
                <el-button :loading="pickerAssetsLoading" @click="loadPickerAssets">
                  搜索资产
                </el-button>
                <el-select
                  v-model="pickerAssetId"
                  class="picker-asset"
                  filterable
                  clearable
                  :loading="pickerAssetsLoading || pickedColumnsLoading"
                  placeholder="选择资产以加载其列"
                  @change="handlePickerAssetChange"
                >
                  <el-option
                    v-for="asset in pickerAssets"
                    :key="asset.id"
                    :label="`${asset.name}（${asset.code}）`"
                    :value="asset.id"
                  />
                </el-select>
              </div>
              <el-alert
                v-if="pickerAssetsError"
                :title="pickerAssetsError"
                type="warning"
                :closable="false"
                show-icon
                class="picker-alert"
              />
              <div v-if="pickedColumns.length > 0" class="form-hint">
                已加载 {{ pickedColumns.length }} 个列，可在下方下拉中直接勾选。
              </div>
            </template>
            <div v-else class="form-hint">
              当前账号没有 governance:asset:read 权限，无法浏览资产列；可直接输入列 UUID。
            </div>

            <el-select
              v-model="fieldForm.sourceColumnIds"
              class="full-width source-select"
              multiple
              filterable
              allow-create
              default-first-option
              placeholder="勾选已加载资产列，或输入列 UUID 后回车"
            >
              <el-option
                v-for="option in sourceColumnOptions"
                :key="option.value"
                :label="option.label"
                :value="option.value"
              />
            </el-select>
            <div class="form-hint">
              已选 {{ fieldForm.sourceColumnIds.length }} 个来源列；提交时写入/替换 COLUMN→COLUMN
              血缘，源列必须存在（否则后端返回校验错误）。
            </div>
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="fieldDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="fieldSaving" @click="submitFieldForm">
          {{ fieldIsEdit ? '保存' : '新增' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 宽表构建历史 -->
    <el-drawer
      v-model="buildHistoryVisible"
      :title="buildHistoryTitle"
      size="64%"
      destroy-on-close
      @closed="handleBuildHistoryClosed"
    >
      <div class="build-toolbar">
        <div class="build-toolbar-left">
          <el-tag size="small" effect="plain" type="info">runId 与调度运行 UUID 一致</el-tag>
          <span class="muted-text">排队/运行中的记录每 3 秒自动刷新</span>
        </div>
        <el-button :icon="Refresh" :loading="buildsLoading" @click="loadBuilds(false)">
          刷新
        </el-button>
      </div>

      <el-alert
        v-if="buildsError"
        :title="buildsError"
        type="error"
        :closable="false"
        show-icon
        class="load-alert"
      />

      <el-table
        v-loading="buildsLoading"
        :data="builds"
        row-key="runId"
        empty-text="暂无构建记录；点击“物化”触发一次全量构建"
      >
        <el-table-column label="运行 ID" width="130">
          <template #default="{ row }">
            <el-tooltip :content="row.runId" placement="top">
              <span class="code-text">{{ shortId(row.runId) }}</span>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column label="调度任务" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="code-text">{{ row.taskCode || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag size="small" effect="plain" :type="operationRunStatusTag(row.status)">
              {{ operationRunStatusLabel(row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="目标（数据源 / schema.表）" min-width="230" show-overflow-tooltip>
          <template #default="{ row }">
            <span>{{ sourceDisplayName(row.targetSourceId) }} / {{ row.targetSchemaName || '—' }}.{{ row.targetTableName || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="rowsWritten" label="写入行数" width="100" align="right" />
        <el-table-column label="错误摘要" min-width="180" show-overflow-tooltip>
          <template #default="{ row }">{{ row.errorMessage || '—' }}</template>
        </el-table-column>
        <el-table-column label="开始时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.startedAt) }}</template>
        </el-table-column>
        <el-table-column label="结束时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.finishedAt) }}</template>
        </el-table-column>
        <el-table-column label="创建时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="触发人" width="110" show-overflow-tooltip>
          <template #default="{ row }">{{ row.createdBy || '—' }}</template>
        </el-table-column>
      </el-table>

      <div class="page-pager">
        <el-pagination
          v-model:current-page="buildPage"
          v-model:page-size="buildSize"
          :total="buildTotal"
          :page-sizes="[10, 20, 50]"
          background
          layout="total, sizes, prev, pager, next, jumper"
          @size-change="handleBuildSizeChange"
          @current-change="handleBuildPageChange"
        />
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
.load-alert {
  margin-bottom: 12px;
}

.inline-alert {
  margin-bottom: 16px;
}

.no-permission-hint {
  margin: 12px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  line-height: 1.7;
}

.filter-select {
  width: 150px;
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 2px;
}

.tag-list {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
}

.model-form :deep(.el-form-item) {
  margin-bottom: 22px;
}

.section-title {
  font-size: 14px;
  font-weight: 600;
}

.draft-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 4px;
}

.draft-hint {
  margin-bottom: 10px;
}

.draft-field {
  margin-bottom: 12px;
  padding: 10px 12px;
  border: 1px dashed var(--el-border-color);
  border-radius: 8px;
}

.draft-field-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}

.draft-field-row {
  margin-top: 8px;
}

.field-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 12px;
}

.field-toolbar-left,
.field-toolbar-right {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.field-form :deep(.el-form-item) {
  margin-bottom: 22px;
}

.source-column-panel {
  width: 100%;
  padding: 10px 12px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
}

.picker-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}

.picker-search {
  width: 220px;
}

.picker-asset {
  width: 280px;
}

.picker-alert {
  margin-bottom: 8px;
}

.source-select {
  margin-top: 6px;
}

.build-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 12px;
}

.build-toolbar-left {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
</style>
