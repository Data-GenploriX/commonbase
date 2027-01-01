<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { Delete, Edit, Plus, Refresh, Search, Tickets } from '@element-plus/icons-vue'

import { getAsset, listAssets, listModels } from '@/api/governance'
import {
  createDataset,
  createTemplate,
  deleteDataset,
  deleteTemplate,
  getDataset,
  listDatasets,
  listTemplates,
  updateDataset,
  updateTemplate,
} from '@/api/analytics'
import { HttpError } from '@/api/http'
import QueryDesigner from '@/components/QueryDesigner.vue'
import { useAuth } from '@/stores/auth'
import type {
  DatasetCreatePayload,
  DatasetDetailView,
  DatasetFieldInput,
  DatasetFieldView,
  DatasetUpdatePayload,
  DatasetView,
  QueryDefinition,
  QueryTemplateCreatePayload,
  QueryTemplateUpdatePayload,
  QueryTemplateView,
} from '@/types/analytics'
import type { AssetView, ColumnView, ModelView } from '@/types/governance'
import { errorText, showErrorMessage } from '@/utils/feedback'
import { formatDateTime } from '@/utils/format'
import { createLatestRequest, runLatest } from '@/utils/latestRequest'
import {
  aliasByteLimitError,
  hasHiddenFields,
  isSameQueryDefinition,
  maskTypeLabel,
  normalizeQueryDefinition,
  queryDefinitionSummary,
  shortId,
  validateFilterRows,
} from '@/utils/analytics'
import { assetTypeLabel, assetTypeTag, baseAssetQueryability } from '@/utils/governance'

const auth = useAuth()

const canRead = computed(() => auth.hasPermission('analytics:dataset:read'))
const canCreate = computed(() => auth.hasPermission('analytics:dataset:create'))
const canUpdate = computed(() => auth.hasPermission('analytics:dataset:update'))
const canDelete = computed(() => auth.hasPermission('analytics:dataset:delete'))
const canAssetRead = computed(() => auth.hasPermission('governance:asset:read'))
const canModelRead = computed(() => auth.hasPermission('governance:model:read'))
const canTemplateRead = computed(() => auth.hasPermission('analytics:template:read'))
const canTemplateManage = computed(() => auth.hasPermission('analytics:template:manage'))

const BASE_ASSET_TYPES = ['PHYSICAL_TABLE', 'PHYSICAL_VIEW', 'LOGICAL_MODEL', 'WIDE_TABLE']

/* ---------------- 数据集列表 ---------------- */

const keyword = ref('')
const enabledFilter = ref('')
const page = ref(1)
const size = ref(20)
const total = ref(0)
const items = ref<DatasetView[]>([])
const loading = ref(false)
const loadError = ref('')
const toggleBusy = ref('')
const listRequest = createLatestRequest()
const datasetDeletingId = ref<string | null>(null)
const templateDeletingId = ref<string | null>(null)

function rowIndex(index: number): number {
  return (page.value - 1) * size.value + index + 1
}

function normalizeDetail(raw: DatasetDetailView): DatasetDetailView {
  return { ...raw, fields: Array.isArray(raw.fields) ? raw.fields : [] }
}

async function loadDatasets(): Promise<void> {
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
        loadError.value = errorText(error, '加载数据集失败')
      },
      onSettled: () => {
        loading.value = false
      },
    },
    () =>
      listDatasets({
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
  void loadDatasets()
}

function handleReset(): void {
  keyword.value = ''
  enabledFilter.value = ''
  page.value = 1
  void loadDatasets()
}

function handleSizeChange(): void {
  page.value = 1
  void loadDatasets()
}

function handleCurrentChange(): void {
  void loadDatasets()
}

async function handleToggleEnabled(
  rawRow: unknown,
  value: string | number | boolean,
): Promise<void> {
  const row = rawRow as DatasetView
  const nextEnabled = Boolean(value)
  if (nextEnabled === row.enabled || toggleBusy.value !== '') {
    return
  }
  // 确认框弹出前先占用行级操作锁，避免确认期间重复点击并发启停。
  toggleBusy.value = row.id
  try {
    if (!nextEnabled) {
      try {
        await ElMessageBox.confirm(
          `停用后数据集「${row.name || row.code}」将不可查询和导出，已有模板与 Cube 引用会保留；确认停用？`,
          '停用数据集',
          { type: 'warning', confirmButtonText: '停用', cancelButtonText: '取消' },
        )
      } catch {
        return
      }
    }
    // 只提交 enabled，不触碰字段/名称，避免覆盖并发编辑。
    await updateDataset(row.id, { enabled: nextEnabled })
    ElMessage.success(nextEnabled ? '数据集已启用' : '数据集已停用')
    await loadDatasets()
  } catch (error) {
    showErrorMessage(error, '更新数据集状态失败')
    await loadDatasets()
  } finally {
    toggleBusy.value = ''
  }
}

/* ---------------- 基座资产（物理表/视图、可查询逻辑模型、已物化宽表） ---------------- */

interface BaseAssetOption extends AssetView {
  queryable: boolean
  queryUnknown: boolean
  reason: string
}

const assetOptions = ref<BaseAssetOption[]>([])
const assetLoading = ref(false)
const assetError = ref('')
const assetsRequest = createLatestRequest()
const assetColumns = ref<ColumnView[]>([])
const assetColumnsLoading = ref(false)
const assetColumnsError = ref('')
const assetDetail = ref<AssetView | null>(null)
let assetColumnsSeq = 0

const BASE_ASSET_TYPE_ORDER: Record<string, number> = {
  PHYSICAL_TABLE: 0,
  PHYSICAL_VIEW: 1,
  LOGICAL_MODEL: 2,
  WIDE_TABLE: 3,
}

/**
 * 把资产 + 模型信息合并为基座选项，并按 Phase 7 口径判断可查询性：
 * 物理表/视图需启用且未失效；逻辑模型需绑定执行数据源 + definition_sql；
 * 宽表需已物化。缺少 governance:model:read 且资产接口未返回绑定字段时，
 * 可查询性标记为未知（仍可选，由后端校验），并给出原因提示。
 */
function resolveBaseAssetOption(asset: AssetView, model: ModelView | undefined): BaseAssetOption {
  if (asset.assetType !== 'LOGICAL_MODEL' && asset.assetType !== 'WIDE_TABLE') {
    const probe = {
      assetType: asset.assetType,
      enabled: asset.enabled,
      active: asset.active,
      executionSourceId: asset.executionSourceId ?? null,
      definitionSql: asset.definitionSql,
      materializedAssetId: asset.materializedAssetId ?? null,
    }
    const result = baseAssetQueryability(probe)
    return { ...asset, queryable: result.queryable, queryUnknown: false, reason: result.reason }
  }
  const bindingKnown =
    model !== undefined ||
    (asset.assetType === 'LOGICAL_MODEL' && asset.executionSourceId !== undefined) ||
    (asset.assetType === 'WIDE_TABLE' && asset.materializedAssetId !== undefined)
  if (!bindingKnown) {
    return {
      ...asset,
      queryable: true,
      queryUnknown: true,
      reason:
        '缺少 governance:model:read 权限或资产接口未返回执行绑定/物化信息，可查询性以后端校验为准',
    }
  }
  const probe = {
    assetType: asset.assetType,
    enabled: model?.enabled ?? asset.enabled,
    active: asset.active,
    executionSourceId: model?.executionSourceId ?? asset.executionSourceId ?? null,
    definitionSql: model?.definitionSql ?? asset.definitionSql,
    materializedAssetId: model?.materializedAssetId ?? asset.materializedAssetId ?? null,
  }
  const result = baseAssetQueryability(probe)
  return {
    ...asset,
    executionSourceId: probe.executionSourceId,
    materializedAssetId: probe.materializedAssetId,
    queryable: result.queryable,
    queryUnknown: false,
    reason: result.reason,
  }
}

async function loadBaseAssets(): Promise<void> {
  if (!canAssetRead.value) {
    return
  }
  await runLatest(
    assetsRequest,
    {
      onStart: () => {
        assetLoading.value = true
        assetError.value = ''
      },
      onSuccess: (options) => {
        assetOptions.value = options
      },
      onError: (error) => {
        assetError.value = errorText(error, '加载可查询基座资产失败')
        assetOptions.value = []
      },
      onSettled: () => {
        assetLoading.value = false
      },
    },
    async () => {
      const [tables, views, logicalModels, wideTables] = await Promise.all([
        listAssets({ page: 1, size: 200, assetType: 'PHYSICAL_TABLE', active: true }),
        listAssets({ page: 1, size: 200, assetType: 'PHYSICAL_VIEW', active: true }),
        listAssets({ page: 1, size: 200, assetType: 'LOGICAL_MODEL' }),
        listAssets({ page: 1, size: 200, assetType: 'WIDE_TABLE' }),
      ])
      const merged = new Map<string, AssetView>()
      for (const item of [
        ...(tables.items ?? []),
        ...(views.items ?? []),
        ...(logicalModels.items ?? []),
        ...(wideTables.items ?? []),
      ]) {
        if (item && item.id && BASE_ASSET_TYPES.includes(item.assetType)) {
          merged.set(item.id, item)
        }
      }
      // 模型接口补充 executionSourceId / materializedAssetId / definitionSql 等绑定信息。
      const modelInfo = new Map<string, ModelView>()
      if (canModelRead.value) {
        try {
          const result = await listModels({ page: 1, size: 200 })
          for (const model of result.items ?? []) {
            if (model && model.id) {
              modelInfo.set(model.id, model)
            }
          }
        } catch {
          // 模型列表不可用时退回资产接口字段判断可查询性
        }
      }
      const options: BaseAssetOption[] = []
      for (const asset of merged.values()) {
        options.push(resolveBaseAssetOption(asset, modelInfo.get(asset.id)))
      }
      options.sort((left, right) => {
        if (left.queryable !== right.queryable) {
          return left.queryable ? -1 : 1
        }
        const typeDiff =
          (BASE_ASSET_TYPE_ORDER[left.assetType] ?? 9) -
          (BASE_ASSET_TYPE_ORDER[right.assetType] ?? 9)
        if (typeDiff !== 0) {
          return typeDiff
        }
        return (left.name || '').localeCompare(right.name || '')
      })
      return options
    },
  )
}

function baseAssetOptionLabel(asset: BaseAssetOption): string {
  const base = `${asset.name}（${asset.code}）· ${assetTypeLabel(asset.assetType)}`
  if (!asset.queryable) {
    return `${base} · 不可查询：${asset.reason}`
  }
  if (asset.queryUnknown) {
    return `${base} · 可查询性待后端校验`
  }
  return base
}

async function loadCreateAssetColumns(assetId: string): Promise<void> {
  const seq = ++assetColumnsSeq
  assetDetail.value = null
  assetColumns.value = []
  assetColumnsError.value = ''
  if (!assetId || !canAssetRead.value) {
    assetColumnsLoading.value = false
    return
  }
  assetColumnsLoading.value = true
  try {
    const detail = await getAsset(assetId)
    if (seq !== assetColumnsSeq) {
      return
    }
    assetDetail.value = detail
    assetColumns.value = Array.isArray(detail.columns) ? detail.columns : []
  } catch (error) {
    if (seq !== assetColumnsSeq) {
      return
    }
    assetColumnsError.value = errorText(error, '加载基座资产列失败')
  } finally {
    if (seq === assetColumnsSeq) {
      assetColumnsLoading.value = false
    }
  }
}

/* ---------------- 新建 / 编辑数据集 ---------------- */

type FormMode = 'create' | 'edit'

interface DraftField {
  key: number
  name: string
  description: string
  dataType: string
  sourceColumnId: string
}

interface DatasetForm {
  code: string
  name: string
  description: string
  enabled: boolean
  assetId: string
}

const formVisible = ref(false)
const formMode = ref<FormMode>('create')
const editingId = ref<string | null>(null)
const formRef = ref<FormInstance>()
const formLoading = ref(false)
const saving = ref(false)
const isEdit = computed(() => formMode.value === 'edit')
const draftFields = ref<DraftField[]>([])
let editSeq = 0
let draftFieldKey = 0

const form = reactive<DatasetForm>({
  code: '',
  name: '',
  description: '',
  enabled: true,
  assetId: '',
})

const selectedBaseAsset = computed(() =>
  assetOptions.value.find((asset) => asset.id === form.assetId),
)

const rules = computed<FormRules>(() => ({
  code: isEdit.value
    ? []
    : [
        { required: true, message: '请输入数据集编码', trigger: 'blur' },
        { max: 128, message: '数据集编码不超过 128 个字符', trigger: 'blur' },
      ],
  name: [
    { required: true, message: '请输入数据集名称', trigger: 'blur' },
    { max: 256, message: '数据集名称不超过 256 个字符', trigger: 'blur' },
  ],
  assetId: [
    { required: !isEdit.value, message: '请选择查询基座资产', trigger: 'change' },
  ],
}))

function resetFormToDefaults(): void {
  form.code = ''
  form.name = ''
  form.description = ''
  form.enabled = true
  form.assetId = ''
  assetColumns.value = []
  assetDetail.value = null
  assetColumnsError.value = ''
  draftFields.value = []
}

function fillFormFromDataset(dataset: DatasetView): void {
  form.code = dataset.code
  form.name = dataset.name
  form.description = dataset.description ?? ''
  form.enabled = dataset.enabled !== false
  form.assetId = dataset.assetId ?? ''
}

function openCreate(): void {
  if (!canCreate.value || !canAssetRead.value) {
    return
  }
  editSeq += 1
  formLoading.value = false
  formMode.value = 'create'
  editingId.value = null
  resetFormToDefaults()
  formVisible.value = true
  void loadBaseAssets()
  void nextTick(() => formRef.value?.clearValidate())
}

async function openEdit(rawRow: unknown): Promise<void> {
  const row = rawRow as DatasetView
  const seq = ++editSeq
  formMode.value = 'edit'
  editingId.value = row.id
  resetFormToDefaults()
  fillFormFromDataset(row)
  formVisible.value = true
  formLoading.value = true
  try {
    const latest = await getDataset(row.id)
    if (seq !== editSeq || formMode.value !== 'edit' || editingId.value !== row.id) {
      return
    }
    fillFormFromDataset(latest)
    void nextTick(() => formRef.value?.clearValidate())
  } catch (error) {
    if (seq !== editSeq) {
      return
    }
    showErrorMessage(error, '加载数据集详情失败')
    formVisible.value = false
    await loadDatasets()
  } finally {
    if (seq === editSeq) {
      formLoading.value = false
    }
  }
}

async function handleAssetChange(assetId: string): Promise<void> {
  draftFields.value = []
  await loadCreateAssetColumns(assetId)
}

function columnDisplayName(column: ColumnView): string {
  return column.name || column.physicalName || shortId(column.id)
}

function columnAlreadyAdded(columnId: string): boolean {
  return draftFields.value.some((field) => field.sourceColumnId === columnId)
}

function uniqueDraftFieldName(base: string): string {
  const existing = new Set(draftFields.value.map((field) => field.name.trim()).filter(Boolean))
  if (!existing.has(base)) {
    return base
  }
  let index = 2
  while (existing.has(`${base}_${index}`)) {
    index += 1
  }
  return `${base}_${index}`
}

function addDraftFieldFromColumn(rawColumn: unknown): void {
  const column = rawColumn as ColumnView
  if (column.active === false) {
    ElMessage.warning('该来源列已失效，不能作为数据集字段')
    return
  }
  if (columnAlreadyAdded(column.id)) {
    return
  }
  draftFieldKey += 1
  const baseName = column.physicalName || column.name || `field_${draftFieldKey}`
  draftFields.value.push({
    key: draftFieldKey,
    name: uniqueDraftFieldName(baseName),
    description: column.sourceComment || column.description || '',
    dataType: column.dataType ?? '',
    sourceColumnId: column.id,
  })
}

function removeDraftField(index: number): void {
  draftFields.value.splice(index, 1)
}

function validateDraftFields(): string | null {
  if (draftFields.value.length === 0) {
    return '请至少从基座资产列中添加一个字段'
  }
  const names = new Set<string>()
  for (let index = 0; index < draftFields.value.length; index += 1) {
    const field = draftFields.value[index]
    const name = field.name.trim()
    if (!name) {
      return `第 ${index + 1} 个字段缺少字段名`
    }
    const nameError = aliasByteLimitError(name, `字段名「${name}」`)
    if (nameError) {
      return `第 ${index + 1} 个字段：${nameError}`
    }
    if (names.has(name)) {
      return `字段名重复：${name}`
    }
    names.add(name)
    if (!field.sourceColumnId) {
      return `字段「${name}」缺少来源列`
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
  saving.value = true
  try {
    if (formMode.value === 'create') {
      if (!canAssetRead.value) {
        ElMessage.error('缺少 governance:asset:read 权限，无法选择基座资产')
        return
      }
      if (!form.assetId) {
      ElMessage.error('请选择查询基座资产')
        return
      }
      const fieldError = validateDraftFields()
      if (fieldError) {
        ElMessage.error(fieldError)
        return
      }
      const payload: DatasetCreatePayload = {
        code: form.code.trim(),
        name: form.name.trim(),
        description: form.description.trim(),
        assetId: form.assetId,
        enabled: form.enabled,
        fields: draftFields.value.map((field) => ({
          name: field.name.trim(),
          description: field.description.trim(),
          dataType: field.dataType.trim(),
          sourceColumnId: field.sourceColumnId,
        })),
      }
      await createDataset(payload)
      ElMessage.success('数据集已创建')
    } else if (editingId.value !== null) {
      const payload: DatasetUpdatePayload = {
        name: form.name.trim(),
        description: form.description.trim(),
        enabled: form.enabled,
      }
      await updateDataset(editingId.value, payload)
      ElMessage.success('数据集已更新')
    }
    formVisible.value = false
    await loadDatasets()
  } catch (error) {
    showErrorMessage(error, '保存数据集失败')
    if (error instanceof HttpError && (error.status === 409 || error.status === 404)) {
      await loadDatasets()
    }
  } finally {
    saving.value = false
  }
}

async function handleDelete(rawRow: unknown): Promise<void> {
  const row = rawRow as DatasetView
  if (datasetDeletingId.value !== null) {
    return
  }
  // 确认框前先占用删除锁，避免确认期间重复点击并发删除。
  datasetDeletingId.value = row.id
  try {
    try {
      await ElMessageBox.confirm(
        `删除数据集「${row.name || row.code}」会同时删除其字段与查询模板，且不可恢复；被 Cube 引用时会被拒绝。确认删除？`,
        '删除数据集',
        { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    await deleteDataset(row.id)
    ElMessage.success('数据集已删除')
    if (items.value.length === 1 && page.value > 1) {
      page.value -= 1
    }
    await loadDatasets()
  } catch (error) {
    showErrorMessage(error, '删除数据集失败')
    if (error instanceof HttpError && (error.status === 409 || error.status === 404)) {
      await loadDatasets()
    }
  } finally {
    datasetDeletingId.value = null
  }
}

/* ---------------- 字段管理抽屉 ---------------- */

const fieldDrawerVisible = ref(false)
const fieldTarget = ref<DatasetView | null>(null)
const fieldDetail = ref<DatasetDetailView | null>(null)
const fieldLoading = ref(false)
const fieldError = ref('')
const fieldAssetColumns = ref<ColumnView[]>([])
const fieldAssetColumnsLoading = ref(false)
const fieldAssetColumnsError = ref('')
const fieldAssetColumnsRequest = createLatestRequest()
let fieldSeq = 0

const fieldHidden = computed(() =>
  fieldDetail.value ? hasHiddenFields(fieldDetail.value) : false,
)
const canEditFields = computed(
  () => canUpdate.value && fieldDetail.value !== null && !fieldHidden.value,
)

async function loadFieldDetail(datasetId: string): Promise<void> {
  const seq = ++fieldSeq
  fieldLoading.value = true
  fieldError.value = ''
  try {
    const result = await getDataset(datasetId)
    if (seq !== fieldSeq) {
      return
    }
    fieldDetail.value = normalizeDetail(result)
  } catch (error) {
    if (seq !== fieldSeq) {
      return
    }
    fieldError.value = errorText(error, '加载数据集字段失败')
  } finally {
    if (seq === fieldSeq) {
      fieldLoading.value = false
    }
  }
}

async function loadFieldAssetColumns(assetId: string): Promise<void> {
  const token = fieldAssetColumnsRequest.begin()
  fieldAssetColumns.value = []
  fieldAssetColumnsError.value = ''
  fieldAssetColumnsLoading.value = false
  if (!assetId || !canAssetRead.value) {
    return
  }
  fieldAssetColumnsLoading.value = true
  try {
    const detail = await getAsset(assetId)
    if (!fieldAssetColumnsRequest.isCurrent(token)) {
      return
    }
    fieldAssetColumns.value = Array.isArray(detail.columns) ? detail.columns : []
  } catch (error) {
    if (!fieldAssetColumnsRequest.isCurrent(token)) {
      return
    }
    fieldAssetColumnsError.value = errorText(error, '加载基座资产列失败')
  } finally {
    if (fieldAssetColumnsRequest.isCurrent(token)) {
      fieldAssetColumnsLoading.value = false
    }
  }
}

function openFields(rawRow: unknown): void {
  const row = rawRow as DatasetView
  fieldTarget.value = row
  fieldDetail.value = null
  fieldError.value = ''
  fieldDrawerVisible.value = true
  void loadFieldDetail(row.id)
  void loadFieldAssetColumns(row.assetId)
}

function handleFieldDrawerClosed(): void {
  fieldSeq += 1
  fieldAssetColumnsRequest.invalidate()
  fieldTarget.value = null
  fieldDetail.value = null
  fieldError.value = ''
  fieldLoading.value = false
  fieldAssetColumns.value = []
  fieldAssetColumnsError.value = ''
  fieldAssetColumnsLoading.value = false
}

async function refreshFieldDetail(): Promise<void> {
  const datasetId = fieldTarget.value?.id
  if (datasetId) {
    await loadFieldDetail(datasetId)
  }
}

function fieldSourceOptions(currentField: DatasetFieldView | null): Array<{
  value: string
  label: string
  disabled?: boolean
}> {
  const options: Array<{ value: string; label: string; disabled?: boolean }> = []
  const known = new Set<string>()
  for (const column of fieldAssetColumns.value) {
    if (known.has(column.id)) {
      continue
    }
    known.add(column.id)
    options.push({
      value: column.id,
      label: `${columnDisplayName(column)}${column.dataType ? `（${column.dataType}）` : ''}${
        column.active === false ? ' · 已失效' : ''
      }`,
      disabled: column.active === false,
    })
  }
  if (currentField && !known.has(currentField.sourceColumnId)) {
    known.add(currentField.sourceColumnId)
    options.push({
      value: currentField.sourceColumnId,
      label: `${
        currentField.sourceColumnName ||
        currentField.sourceColumnPhysicalName ||
        shortId(currentField.sourceColumnId)
      }（当前来源列）`,
    })
  }
  return options
}

/* ---------------- 新增 / 编辑字段弹窗 ---------------- */

const fieldDialogVisible = ref(false)
const fieldDialogMode = ref<'create' | 'edit'>('create')
const fieldEditingId = ref<string | null>(null)
const fieldFormRef = ref<FormInstance>()
const fieldSaving = ref(false)
const fieldIsEdit = computed(() => fieldDialogMode.value === 'edit')
const fieldForm = reactive({
  name: '',
  description: '',
  dataType: '',
  sourceColumnId: '',
})

const fieldRules: FormRules = {
  name: [
    { required: true, message: '请输入字段名', trigger: 'blur' },
    { max: 63, message: '字段名不超过 63 个字符（UTF-8 字节上限见提示）', trigger: 'blur' },
    {
      validator: (_rule: unknown, value: unknown, callback: (error?: string | Error) => void) => {
        const nameError = aliasByteLimitError(
          typeof value === 'string' ? value.trim() : '',
          '字段名',
        )
        if (nameError) {
          callback(new Error(nameError))
          return
        }
        callback()
      },
      trigger: 'blur',
    },
  ],
  sourceColumnId: [{ required: true, message: '请选择来源列', trigger: 'change' }],
}

const currentFieldBeingEdited = computed<DatasetFieldView | null>(() => {
  if (!fieldIsEdit.value || !fieldEditingId.value) {
    return null
  }
  return (
    fieldDetail.value?.fields.find((field) => field.id === fieldEditingId.value) ?? null
  )
})

const fieldSourceOptionsList = computed(() =>
  fieldSourceOptions(currentFieldBeingEdited.value),
)

function openFieldCreate(): void {
  if (!canEditFields.value) {
    return
  }
  if (fieldAssetColumns.value.length === 0) {
    ElMessage.warning(
      canAssetRead.value
        ? '尚未加载到基座资产列，无法选择来源列'
        : '缺少 governance:asset:read 权限，无法加载基座资产列',
    )
    return
  }
  fieldDialogMode.value = 'create'
  fieldEditingId.value = null
  fieldForm.name = ''
  fieldForm.description = ''
  fieldForm.dataType = ''
  fieldForm.sourceColumnId = ''
  fieldDialogVisible.value = true
  void nextTick(() => fieldFormRef.value?.clearValidate())
}

function openFieldEdit(rawRow: unknown): void {
  if (!canEditFields.value) {
    return
  }
  const row = rawRow as DatasetFieldView
  fieldDialogMode.value = 'edit'
  fieldEditingId.value = row.id
  fieldForm.name = row.name
  fieldForm.description = row.description ?? ''
  fieldForm.dataType = row.dataType ?? ''
  fieldForm.sourceColumnId = row.sourceColumnId
  fieldDialogVisible.value = true
  void nextTick(() => fieldFormRef.value?.clearValidate())
}

function baseFieldInputs(): DatasetFieldInput[] {
  return (fieldDetail.value?.fields ?? []).map((field) => ({
    id: field.id,
    name: field.name,
    description: field.description ?? '',
    dataType: field.dataType ?? '',
    sourceColumnId: field.sourceColumnId,
  }))
}

async function saveFields(fields: DatasetFieldInput[], successMessage: string): Promise<boolean> {
  const datasetId = fieldTarget.value?.id
  if (!datasetId) {
    return false
  }
  try {
    const result = await updateDataset(datasetId, { fields })
    fieldDetail.value = normalizeDetail(result)
    ElMessage.success(successMessage)
    void loadDatasets()
    return true
  } catch (error) {
    showErrorMessage(error, '保存字段失败')
    if (error instanceof HttpError && error.status === 409) {
      await refreshFieldDetail()
    }
    return false
  }
}

async function submitFieldForm(): Promise<void> {
  const instance = fieldFormRef.value
  if (!instance || fieldSaving.value) {
    return
  }
  const valid = await instance.validate().catch(() => false)
  if (!valid) {
    return
  }
  const name = fieldForm.name.trim()
  if (!name) {
    ElMessage.error('请输入字段名')
    return
  }
  const duplicate = (fieldDetail.value?.fields ?? []).find(
    (field) => field.id !== fieldEditingId.value && field.name === name,
  )
  if (duplicate) {
    ElMessage.error(`字段名已存在：${name}`)
    return
  }
  if (!fieldForm.sourceColumnId) {
    ElMessage.error('请选择来源列')
    return
  }
  const fields = baseFieldInputs()
  const input: DatasetFieldInput = {
    name,
    description: fieldForm.description.trim(),
    dataType: fieldForm.dataType.trim(),
    sourceColumnId: fieldForm.sourceColumnId,
  }
  fieldSaving.value = true
  try {
    if (fieldDialogMode.value === 'create') {
      fields.push(input)
      const saved = await saveFields(fields, '字段已新增')
      if (saved) {
        fieldDialogVisible.value = false
      }
    } else if (fieldEditingId.value) {
      const index = fields.findIndex((field) => field.id === fieldEditingId.value)
      if (index < 0) {
        ElMessage.error('未找到要编辑的字段，请刷新后重试')
        await refreshFieldDetail()
        return
      }
      fields[index] = { ...input, id: fieldEditingId.value }
      const saved = await saveFields(fields, '字段已更新')
      if (saved) {
        fieldDialogVisible.value = false
      }
    }
  } finally {
    fieldSaving.value = false
  }
}

async function handleFieldDelete(rawRow: unknown): Promise<void> {
  const row = rawRow as DatasetFieldView
  if (!canEditFields.value || fieldSaving.value) {
    return
  }
  // 确认框前先占用字段保存锁，避免确认期间重复点击并发删除字段。
  fieldSaving.value = true
  try {
    try {
      await ElMessageBox.confirm(
        `删除字段「${row.name}」会从数据集方案中移除该字段；被 Cube 引用时会被拒绝（409）。确认删除？`,
        '删除字段',
        { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    const fields = baseFieldInputs().filter((field) => field.id !== row.id)
    await saveFields(fields, '字段已删除')
  } finally {
    fieldSaving.value = false
  }
}

/* ---------------- 查询模板管理抽屉 ---------------- */

const templateDrawerVisible = ref(false)
const templateTarget = ref<DatasetView | null>(null)
const templateDatasetDetail = ref<DatasetDetailView | null>(null)
const templateKeyword = ref('')
const templatePage = ref(1)
const templateSize = ref(10)
const templateTotal = ref(0)
const templateItems = ref<QueryTemplateView[]>([])
const templateLoading = ref(false)
const templateError = ref('')
const templateDatasetError = ref('')
const templateDetailRequest = createLatestRequest()
const templatesRequest = createLatestRequest()

const templateFields = computed<DatasetFieldView[]>(
  () => templateDatasetDetail.value?.fields ?? [],
)
const templateHiddenFields = computed(() =>
  templateDatasetDetail.value ? hasHiddenFields(templateDatasetDetail.value) : false,
)

async function loadTemplateDatasetDetail(datasetId: string): Promise<void> {
  const token = templateDetailRequest.begin()
  templateDatasetError.value = ''
  try {
    const result = await getDataset(datasetId)
    if (!templateDetailRequest.isCurrent(token)) {
      return
    }
    templateDatasetDetail.value = normalizeDetail(result)
  } catch (error) {
    if (!templateDetailRequest.isCurrent(token)) {
      return
    }
    templateDatasetDetail.value = null
    templateDatasetError.value = errorText(error, '加载数据集字段失败')
  }
}

async function loadTemplates(): Promise<void> {
  if (!canTemplateRead.value || !templateTarget.value) {
    return
  }
  const target = templateTarget.value
  await runLatest(
    templatesRequest,
    {
      onStart: () => {
        templateLoading.value = true
        templateError.value = ''
      },
      onSuccess: (result) => {
        if (templateTarget.value?.id !== target.id) {
          return
        }
        templateItems.value = Array.isArray(result.items) ? result.items : []
        templateTotal.value =
          typeof result.total === 'number' ? result.total : templateItems.value.length
        if (typeof result.page === 'number' && result.page > 0) {
          templatePage.value = result.page
        }
        if (typeof result.size === 'number' && result.size > 0) {
          templateSize.value = result.size
        }
      },
      onError: (error) => {
        templateError.value = errorText(error, '加载查询模板失败')
      },
      onSettled: () => {
        templateLoading.value = false
      },
    },
    () =>
      listTemplates({
        datasetId: target.id,
        keyword: templateKeyword.value.trim() || undefined,
        page: templatePage.value,
        size: templateSize.value,
      }),
  )
}

function openTemplates(rawRow: unknown): void {
  const row = rawRow as DatasetView
  if (!canTemplateRead.value) {
    ElMessage.warning('缺少 analytics:template:read 权限')
    return
  }
  templateTarget.value = row
  templateDatasetDetail.value = null
  templateDatasetError.value = ''
  templateKeyword.value = ''
  templatePage.value = 1
  templateItems.value = []
  templateTotal.value = 0
  templateError.value = ''
  templateDrawerVisible.value = true
  void loadTemplateDatasetDetail(row.id)
  void loadTemplates()
}

function handleTemplateDrawerClosed(): void {
  templateDetailRequest.invalidate()
  templatesRequest.invalidate()
  templateTarget.value = null
  templateDatasetDetail.value = null
  templateItems.value = []
  templateError.value = ''
  templateDatasetError.value = ''
  templateLoading.value = false
}

function handleTemplateSearch(): void {
  templatePage.value = 1
  void loadTemplates()
}

function handleTemplateReset(): void {
  templateKeyword.value = ''
  templatePage.value = 1
  void loadTemplates()
}

function handleTemplateCurrentChange(): void {
  void loadTemplates()
}

const templateDialogVisible = ref(false)
const templateDialogMode = ref<'create' | 'edit'>('create')
const templateEditingId = ref<string | null>(null)
const templateFormRef = ref<FormInstance>()
const templateSaving = ref(false)
const templateIsEdit = computed(() => templateDialogMode.value === 'edit')
const templateForm = reactive<{
  name: string
  description: string
  definition: QueryDefinition
}>({
  name: '',
  description: '',
  definition: { fields: [], filters: [], sort: [] },
})
const templateOriginalDefinition = ref<QueryDefinition | null>(null)
const templateDefinitionLocked = computed(
  () =>
    templateIsEdit.value &&
    (templateHiddenFields.value || templateDatasetDetail.value === null),
)

const templateRules: FormRules = {
  name: [
    { required: true, message: '请输入模板名称', trigger: 'blur' },
    { max: 256, message: '模板名称不超过 256 个字符', trigger: 'blur' },
  ],
}

function openTemplateCreate(): void {
  if (!canTemplateManage.value) {
    return
  }
  templateDialogMode.value = 'create'
  templateEditingId.value = null
  templateForm.name = ''
  templateForm.description = ''
  templateForm.definition = {
    fields: templateFields.value.map((field) => field.id),
    filters: [],
    sort: [],
  }
  templateOriginalDefinition.value = null
  templateDialogVisible.value = true
  void nextTick(() => templateFormRef.value?.clearValidate())
}

function openTemplateEdit(rawRow: unknown): void {
  if (!canTemplateManage.value) {
    return
  }
  const row = rawRow as QueryTemplateView
  templateDialogMode.value = 'edit'
  templateEditingId.value = row.id
  templateForm.name = row.name
  templateForm.description = row.description ?? ''
  const original = normalizeQueryDefinition(row.definition as unknown)
  templateOriginalDefinition.value = original
  templateForm.definition = {
    fields: [...original.fields],
    filters: original.filters.map((filter) => ({ ...filter })),
    sort: original.sort.map((sort) => ({ ...sort })),
  }
  templateDialogVisible.value = true
  void nextTick(() => templateFormRef.value?.clearValidate())
}

async function submitTemplateForm(): Promise<void> {
  const instance = templateFormRef.value
  const datasetId = templateTarget.value?.id
  if (!instance || !datasetId || templateSaving.value) {
    return
  }
  const valid = await instance.validate().catch(() => false)
  if (!valid) {
    return
  }
  const definition = normalizeQueryDefinition(templateForm.definition as unknown)
  const isEditMode = templateDialogMode.value === 'edit'
  const definitionChanged = isEditMode
    ? !isSameQueryDefinition(definition, templateOriginalDefinition.value)
    : true
  const shouldSendDefinition = !isEditMode || definitionChanged
  if (isEditMode && definitionChanged && templateDefinitionLocked.value) {
    ElMessage.error(
      '当前账号存在被隐藏的字段（或字段可见性尚未确认），模板查询方案已锁定，不能覆盖存储的定义；请仅更新名称/描述，或到“自助探索”另存为新模板。',
    )
    return
  }
  // 编辑且方案未改动时只更新名称/描述，不发送 definition，避免用按权限过滤后的方案覆盖已存储定义。
  if (shouldSendDefinition) {
    if (definition.fields.length === 0) {
      ElMessage.error('查询方案至少需要选择一个字段')
      return
    }
    const filterError = validateFilterRows(definition.filters)
    if (filterError) {
      ElMessage.error(filterError)
      return
    }
  }
  const name = templateForm.name.trim()
  const description = templateForm.description.trim()
  templateSaving.value = true
  try {
    if (templateDialogMode.value === 'create') {
      const payload: QueryTemplateCreatePayload = {
        datasetId,
        name,
        description,
        definition,
      }
      await createTemplate(payload)
      ElMessage.success('查询模板已创建')
    } else if (templateEditingId.value) {
      const payload: QueryTemplateUpdatePayload = { name, description }
      if (definitionChanged) {
        payload.definition = definition
      }
      await updateTemplate(templateEditingId.value, payload)
      ElMessage.success(definitionChanged ? '查询模板已更新' : '查询模板信息已更新')
    }
    templateDialogVisible.value = false
    await loadTemplates()
  } catch (error) {
    showErrorMessage(error, '保存查询模板失败')
    if (error instanceof HttpError && error.status === 404) {
      await loadTemplates()
    }
  } finally {
    templateSaving.value = false
  }
}

async function handleTemplateDelete(rawRow: unknown): Promise<void> {
  const row = rawRow as QueryTemplateView
  if (templateDeletingId.value !== null) {
    return
  }
  // 确认框前先占用删除锁，避免确认期间重复点击并发删除。
  templateDeletingId.value = row.id
  try {
    try {
      await ElMessageBox.confirm(`确认删除查询模板「${row.name}」？删除后不可恢复。`, '删除查询模板', {
        type: 'warning',
        confirmButtonText: '删除',
        cancelButtonText: '取消',
      })
    } catch {
      return
    }
    await deleteTemplate(row.id)
    ElMessage.success('查询模板已删除')
    if (templateItems.value.length === 1 && templatePage.value > 1) {
      templatePage.value -= 1
    }
    await loadTemplates()
  } catch (error) {
    showErrorMessage(error, '删除查询模板失败')
    if (error instanceof HttpError && error.status === 404) {
      await loadTemplates()
    }
  } finally {
    templateDeletingId.value = null
  }
}

onMounted(() => {
  if (canRead.value) {
    void loadDatasets()
  }
})

// 刷新认证信息后若获得读取权限，自动加载数据集列表。
watch(canRead, (allowed) => {
  if (allowed) {
    void loadDatasets()
  }
})
</script>

<template>
  <div class="page">
    <el-card shadow="never" class="page-card">
      <el-alert
        v-if="!canRead"
        title="缺少 analytics:dataset:read 权限"
        type="warning"
        :closable="false"
        show-icon
      />
      <p v-if="!canRead" class="no-permission-hint">
        当前账号没有查看数据集的权限，页面不会请求数据集列表。请联系管理员分配
        analytics:dataset:read 权限，然后刷新认证信息或重新进入本页。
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
          <span class="muted-text">
            基座支持物理表/视图、已绑定执行数据源的逻辑模型、已物化宽表；不可查询的资产会在下拉中置灰并提示原因
          </span>
        </div>
        <div class="page-toolbar-right">
          <el-button :icon="Refresh" :loading="loading" @click="loadDatasets">刷新</el-button>
          <el-button
            v-if="canCreate"
            type="primary"
            :icon="Plus"
            :disabled="!canAssetRead"
            :title="canAssetRead ? '' : '缺少 governance:asset:read 权限，无法选择基座资产'"
            @click="openCreate"
          >
            新建数据集
          </el-button>
        </div>
      </div>

      <el-alert
        v-if="canRead && canCreate && !canAssetRead"
                  title="缺少 governance:asset:read 权限，无法加载可选的基座资产，因此不能新建数据集。"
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
        empty-text="暂无数据集"
      >
        <el-table-column type="index" label="#" width="60" :index="rowIndex" />
        <el-table-column label="编码" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="code-text">{{ row.code }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="name" label="名称" min-width="140" show-overflow-tooltip />
        <el-table-column label="基座资产" min-width="200" show-overflow-tooltip>
          <template #default="{ row }">
            <div class="asset-cell">
              <el-tag size="small" effect="plain" :type="assetTypeTag(row.assetType)">
                {{ assetTypeLabel(row.assetType) }}
              </el-tag>
              <span>{{ row.assetName || row.assetCode || shortId(row.assetId) }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="数据源" min-width="140" show-overflow-tooltip>
          <template #default="{ row }">{{ row.sourceName || '—' }}</template>
        </el-table-column>
        <el-table-column label="字段数" width="90" align="center">
          <template #default="{ row }">{{ row.fieldCount ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="启用" width="80" align="center">
          <template #default="{ row }">
            <el-switch
              v-if="canUpdate"
              :model-value="row.enabled"
              :loading="toggleBusy === row.id"
              :disabled="toggleBusy !== ''"
              @change="(value: string | number | boolean) => handleToggleEnabled(row, value)"
            />
            <el-tag v-else size="small" effect="plain" :type="row.enabled ? 'success' : 'info'">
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
        <el-table-column label="操作" width="300" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button link type="primary" :icon="Edit" @click="openFields(row)">
                字段管理
              </el-button>
              <el-button
                v-if="canTemplateRead"
                link
                type="primary"
                :icon="Tickets"
                @click="openTemplates(row)"
              >
                查询模板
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

    <!-- 新建 / 编辑数据集 -->
    <el-dialog
      v-model="formVisible"
      :title="isEdit ? '编辑数据集' : '新建数据集'"
      width="900px"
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
        class="dataset-form"
        @submit.prevent
      >
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="数据集编码" prop="code">
              <el-input
                v-model="form.code"
                :disabled="isEdit"
                placeholder="唯一标识，如 orders_query"
                maxlength="128"
                autocomplete="off"
              />
              <div class="form-hint">
                {{ isEdit ? '数据集编码创建后不可修改' : '全局唯一，创建后不可修改' }}
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="数据集名称" prop="name">
              <el-input v-model="form.name" placeholder="如：订单明细" maxlength="256" />
            </el-form-item>
          </el-col>
        </el-row>

        <el-row :gutter="16">
          <el-col :span="16">
            <el-form-item label="查询基座资产" prop="assetId">
              <template v-if="!isEdit">
                <el-alert
                  v-if="!canAssetRead"
                  title="缺少 governance:asset:read 权限，无法加载可选的基座资产"
                  type="warning"
                  :closable="false"
                  show-icon
                  class="dialog-alert"
                />
                <el-select
                  v-else
                  v-model="form.assetId"
                  class="full-width"
                  filterable
                  clearable
                  :loading="assetLoading"
                  placeholder="搜索并选择物理表/视图、可查询逻辑模型或已物化宽表"
                  @change="handleAssetChange"
                >
                  <el-option
                    v-for="asset in assetOptions"
                    :key="asset.id"
                    :label="baseAssetOptionLabel(asset)"
                    :value="asset.id"
                    :disabled="!asset.queryable"
                  />
                </el-select>
                <div class="form-hint">
                  基座可为：启用的物理表/视图（PHYSICAL_TABLE / PHYSICAL_VIEW）、已绑定执行数据源且提供
                  definition_sql 的逻辑模型（LOGICAL_MODEL）、已物化的宽表（WIDE_TABLE）。
                  不可查询的资产在下拉中置灰并显示原因；数据源：{{ form.assetId ? assetDetail?.sourceName || '—' : '—' }}
                </div>
                <el-alert
                  v-if="selectedBaseAsset && (!selectedBaseAsset.queryable || selectedBaseAsset.queryUnknown)"
                  :title="
                    selectedBaseAsset.queryable
                      ? `可查询性提示：${selectedBaseAsset.reason}`
                      : `不可作为查询基座：${selectedBaseAsset.reason}`
                  "
                  :type="selectedBaseAsset.queryable ? 'warning' : 'error'"
                  :closable="false"
                  show-icon
                  class="dialog-alert"
                />
                <el-alert
                  v-if="assetError"
                  :title="assetError"
                  type="error"
                  :closable="false"
                  show-icon
                  class="dialog-alert"
                />
              </template>
              <template v-else>
                <div class="edit-asset">
                  <el-tag
                    v-if="items.find((item) => item.id === editingId)?.assetType"
                    size="small"
                    effect="plain"
                    :type="assetTypeTag(items.find((item) => item.id === editingId)?.assetType)"
                  >
                    {{ assetTypeLabel(items.find((item) => item.id === editingId)?.assetType) }}
                  </el-tag>
                  <span>{{ items.find((item) => item.id === editingId)?.assetName || '—' }}</span>
                </div>
                <div class="form-hint">基座资产创建后不可修改；字段来源列在“字段管理”中维护。</div>
              </template>
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="启用">
              <el-switch v-model="form.enabled" />
              <div class="form-hint">停用后不可查询和导出</div>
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
            placeholder="可选，说明数据集用途"
          />
        </el-form-item>

        <template v-if="!isEdit">
          <div class="section-head">
            <span class="section-title">数据集字段</span>
            <span class="muted-text">
              字段来源列必须属于所选基座资产；字段名即查询输出别名，最多 63 个 UTF-8 字节（中文约 21 字）
            </span>
          </div>

          <el-alert
            v-if="assetColumnsError"
            :title="assetColumnsError"
            type="error"
            :closable="false"
            show-icon
            class="dialog-alert"
          />

          <div v-if="form.assetId" class="asset-columns-panel">
            <div class="asset-columns-head">
              <span class="section-title">基座资产列（可添加为字段）</span>
              <span class="muted-text">
                {{ assetDetail?.name || '' }} · 共 {{ assetColumns.length }} 列
              </span>
            </div>
            <el-table
              v-loading="assetColumnsLoading"
              :data="assetColumns"
              size="small"
              max-height="220"
              empty-text="该资产暂无列/字段元数据：物理表/视图请先在数据治理同步元数据，模型/宽表请在“模型与宽表”维护字段"
            >
              <el-table-column prop="name" label="列名" min-width="140" show-overflow-tooltip>
                <template #default="{ row }">
                  <span class="code-text">{{ row.name }}</span>
                </template>
              </el-table-column>
              <el-table-column prop="dataType" label="类型" width="130" show-overflow-tooltip>
                <template #default="{ row }">
                  <span class="code-text">{{ row.dataType || '—' }}</span>
                </template>
              </el-table-column>
              <el-table-column label="注释/说明" min-width="180" show-overflow-tooltip>
                <template #default="{ row }">
                  {{ row.sourceComment || row.description || '—' }}
                </template>
              </el-table-column>
              <el-table-column label="状态" width="80" align="center">
                <template #default="{ row }">
                  <el-tag size="small" effect="plain" :type="row.active === false ? 'danger' : 'success'">
                    {{ row.active === false ? '失效' : '有效' }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="操作" width="100" align="center">
                <template #default="{ row }">
                  <el-button
                    link
                    type="primary"
                    :icon="Plus"
                    :disabled="row.active === false || columnAlreadyAdded(row.id)"
                    @click="addDraftFieldFromColumn(row)"
                  >
                    {{ columnAlreadyAdded(row.id) ? '已添加' : '添加' }}
                  </el-button>
                </template>
              </el-table-column>
            </el-table>
          </div>

          <div class="section-head draft-head">
            <span class="section-title">已选字段（{{ draftFields.length }}）</span>
            <span class="muted-text">至少添加一个字段；可修改字段名、类型与说明</span>
          </div>
          <div v-if="draftFields.length === 0" class="muted-text draft-empty">
            尚未添加字段，请在上方基座资产列中点击“添加”。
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
                <el-input v-model="field.name" placeholder="字段名（输出别名）" maxlength="63" />
              </el-col>
              <el-col :span="8">
                <el-input v-model="field.dataType" placeholder="类型，如 VARCHAR" maxlength="128" />
              </el-col>
              <el-col :span="8">
                <el-select v-model="field.sourceColumnId" class="full-width" placeholder="来源列">
                  <el-option
                    v-for="column in assetColumns"
                    :key="column.id"
                    :label="`${columnDisplayName(column)}${column.dataType ? `（${column.dataType}）` : ''}`"
                    :value="column.id"
                    :disabled="column.active === false"
                  />
                </el-select>
              </el-col>
            </el-row>
            <el-row :gutter="12" class="draft-field-row">
              <el-col :span="24">
                <el-input v-model="field.description" placeholder="字段说明（可选）" maxlength="1024" />
              </el-col>
            </el-row>
          </div>
        </template>
      </el-form>
      <template #footer>
        <el-button @click="formVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="saving"
          :disabled="formLoading || (!isEdit && !canAssetRead)"
          @click="submitForm"
        >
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
      <div class="drawer-toolbar">
        <div class="drawer-toolbar-left">
          <el-tag
            v-if="fieldTarget"
            size="small"
            effect="plain"
            :type="assetTypeTag(fieldTarget.assetType)"
          >
            {{ assetTypeLabel(fieldTarget.assetType) }}
          </el-tag>
          <span class="muted-text">
            字段 ID 稳定；来源列必须属于基座资产
          </span>
        </div>
        <div class="drawer-toolbar-right">
          <el-button :icon="Refresh" :loading="fieldLoading" @click="refreshFieldDetail">
            刷新
          </el-button>
          <el-button
            v-if="canUpdate"
            type="primary"
            :icon="Plus"
            :disabled="!canEditFields || fieldAssetColumns.length === 0"
            @click="openFieldCreate"
          >
            新增字段
          </el-button>
        </div>
      </div>

      <el-alert
        v-if="fieldHidden"
        title="当前账号只能看到部分字段"
        type="warning"
        :closable="false"
        show-icon
        class="load-alert"
      >
        <template #default>
          数据集共有 {{ fieldDetail?.fieldCount }} 个字段，当前仅返回
          {{ fieldDetail?.fields.length }} 个（其余字段被数据权限隐藏或拒绝）。为避免整表覆盖误删不可见字段，
          字段新增/编辑/删除已禁用；请使用具备完整字段权限的账号维护字段。数据集基础信息仍可编辑。
        </template>
      </el-alert>
      <el-alert
        v-else-if="canUpdate && !canAssetRead"
        title="缺少 governance:asset:read 权限，无法加载基座资产列；新增字段不可用，已有字段仍可编辑名称/说明/类型或保留来源列。"
        type="info"
        :closable="false"
        show-icon
        class="load-alert"
      />
      <el-alert
        v-else-if="fieldAssetColumnsError"
        :title="fieldAssetColumnsError"
        type="warning"
        :closable="false"
        show-icon
        class="load-alert"
      />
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
        empty-text="暂无可见字段"
      >
        <el-table-column label="序号" width="80">
          <template #default="{ row, $index }">
            {{ typeof row.ordinalPosition === 'number' ? row.ordinalPosition : $index + 1 }}
          </template>
        </el-table-column>
        <el-table-column label="字段名" min-width="140" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="code-text">{{ row.name }}</span>
          </template>
        </el-table-column>
        <el-table-column label="来源列" min-width="180" show-overflow-tooltip>
          <template #default="{ row }">
            <span>{{ row.sourceColumnName || row.sourceColumnPhysicalName || shortId(row.sourceColumnId) }}</span>
            <div class="form-hint">{{ shortId(row.sourceColumnId) }}</div>
          </template>
        </el-table-column>
        <el-table-column label="类型" width="120" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="code-text">{{ row.dataType || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="说明" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">{{ row.description || '—' }}</template>
        </el-table-column>
        <el-table-column label="数据权限标记" width="130">
          <template #default="{ row }">
            <el-tag v-if="row.masked" size="small" effect="plain" type="warning">
              {{ maskTypeLabel(row.maskType) }}
            </el-tag>
            <span v-else class="muted-text">正常</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button
                v-if="canEditFields"
                link
                type="primary"
                :icon="Edit"
                @click="openFieldEdit(row)"
              >
                编辑
              </el-button>
              <el-button
                v-if="canEditFields"
                link
                type="danger"
                :icon="Delete"
                @click="handleFieldDelete(row)"
              >
                删除
              </el-button>
              <span v-if="!canEditFields" class="muted-text">—</span>
            </div>
          </template>
        </el-table-column>
      </el-table>
    </el-drawer>

    <!-- 新增 / 编辑字段 -->
    <el-dialog
      v-model="fieldDialogVisible"
      :title="fieldIsEdit ? '编辑字段' : '新增字段'"
      width="680px"
      top="6vh"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <el-form
        ref="fieldFormRef"
        :model="fieldForm"
        :rules="fieldRules"
        label-position="top"
        @submit.prevent
      >
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="字段名（输出别名）" prop="name">
              <el-input
                v-model="fieldForm.name"
                placeholder="如：order_id"
                maxlength="63"
                autocomplete="off"
              />
              <div class="form-hint">字段别名最多 63 个 UTF-8 字节（中文约 21 字）</div>
              <div v-if="fieldIsEdit" class="form-hint">
                字段 ID（稳定 UUID）：<span class="code-text">{{ fieldEditingId }}</span>
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="数据类型">
              <el-input v-model="fieldForm.dataType" placeholder="如：VARCHAR(64)" maxlength="128" />
            </el-form-item>
          </el-col>
        </el-row>
        <el-form-item label="来源列（sourceColumnId）" prop="sourceColumnId">
          <el-select
            v-model="fieldForm.sourceColumnId"
            class="full-width"
            filterable
            placeholder="选择基座资产的列"
          >
            <el-option
              v-for="option in fieldSourceOptionsList"
              :key="option.value"
              :label="option.label"
              :value="option.value"
              :disabled="option.disabled === true"
            />
          </el-select>
          <div class="form-hint">
            来源列来自基座资产详情（治理资产 API），必须属于当前数据集的基座资产且有效。
            当前可选 {{ fieldSourceOptionsList.length }} 列。
          </div>
        </el-form-item>
        <el-form-item label="字段说明">
          <el-input
            v-model="fieldForm.description"
            type="textarea"
            :rows="2"
            maxlength="1024"
            show-word-limit
            placeholder="可选，说明字段含义"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="fieldDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="fieldSaving" @click="submitFieldForm">
          {{ fieldIsEdit ? '保存' : '新增' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 查询模板管理抽屉 -->
    <el-drawer
      v-model="templateDrawerVisible"
      :title="templateTarget ? `查询模板 · ${templateTarget.name}` : '查询模板'"
      size="72%"
      destroy-on-close
      @closed="handleTemplateDrawerClosed"
    >
      <div class="drawer-toolbar">
        <div class="drawer-toolbar-left">
          <el-input
            v-model="templateKeyword"
            placeholder="搜索模板名称"
            clearable
            class="template-search"
            @keyup.enter="handleTemplateSearch"
            @clear="handleTemplateSearch"
          />
          <el-button type="primary" :icon="Search" @click="handleTemplateSearch">查询</el-button>
          <el-button @click="handleTemplateReset">重置</el-button>
        </div>
        <div class="drawer-toolbar-right">
          <el-button :icon="Refresh" :loading="templateLoading" @click="loadTemplates">
            刷新
          </el-button>
          <el-button
            v-if="canTemplateManage"
            type="primary"
            :icon="Plus"
            @click="openTemplateCreate"
          >
            新建模板
          </el-button>
        </div>
      </div>

      <el-alert
        v-if="templateDatasetError"
        :title="templateDatasetError"
        type="warning"
        :closable="false"
        show-icon
        class="load-alert"
      />
      <el-alert
        v-if="templateHiddenFields"
        title="当前账号只能看到数据集的部分字段；后端返回的模板定义已按 QUERY 数据权限过滤（DENY 字段及引用它的筛选/排序被移除，MASK 字段保留）。"
        type="info"
        :closable="false"
        show-icon
        class="load-alert"
      />
      <el-alert
        v-if="templateError"
        :title="templateError"
        type="error"
        :closable="false"
        show-icon
        class="load-alert"
      />

      <el-table
        v-loading="templateLoading"
        :data="templateItems"
        row-key="id"
        empty-text="该数据集暂无查询模板"
      >
        <el-table-column prop="name" label="模板名称" min-width="160" show-overflow-tooltip />
        <el-table-column label="查询方案" min-width="200">
          <template #default="{ row }">
            <span class="code-text">{{ queryDefinitionSummary(row.definition) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="描述" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">{{ row.description || '—' }}</template>
        </el-table-column>
        <el-table-column label="更新人" width="110" show-overflow-tooltip>
          <template #default="{ row }">{{ row.updatedBy || row.createdBy || '—' }}</template>
        </el-table-column>
        <el-table-column label="更新时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <div v-if="canTemplateManage" class="row-actions">
              <el-button link type="primary" :icon="Edit" @click="openTemplateEdit(row)">
                编辑
              </el-button>
              <el-button link type="danger" :icon="Delete" @click="handleTemplateDelete(row)">
                删除
              </el-button>
            </div>
            <span v-else class="muted-text">—</span>
          </template>
        </el-table-column>
      </el-table>

      <div class="page-pager">
        <el-pagination
          v-model:current-page="templatePage"
          :page-size="templateSize"
          :total="templateTotal"
          background
          layout="total, prev, pager, next"
          @current-change="handleTemplateCurrentChange"
        />
      </div>
    </el-drawer>

    <!-- 新建 / 编辑查询模板 -->
    <el-dialog
      v-model="templateDialogVisible"
      :title="templateIsEdit ? '编辑查询模板' : '新建查询模板'"
      width="820px"
      top="5vh"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <el-form
        ref="templateFormRef"
        :model="templateForm"
        :rules="templateRules"
        label-position="top"
        @submit.prevent
      >
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="模板名称" prop="name">
              <el-input v-model="templateForm.name" placeholder="如：按地区汇总" maxlength="256" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="描述">
              <el-input v-model="templateForm.description" placeholder="可选" maxlength="1024" />
            </el-form-item>
          </el-col>
        </el-row>
        <el-alert
          v-if="templateDefinitionLocked"
          title="查询方案已锁定，仅可更新名称/描述"
          type="info"
          :closable="false"
          show-icon
          class="dialog-alert"
        >
          <template #default>
            模板返回的 definition 已按当前账号的 QUERY 数据权限过滤（DENY 字段及引用它的筛选/排序被移除，MASK
            字段保留）。当前账号无法确认完整字段（存在隐藏字段或字段信息尚未加载），为避免用过滤后的方案覆盖已存储的
            完整定义，本次编辑不修改查询方案；如需调整方案，请在“自助探索”另存为新模板，或使用具备完整字段权限的账号。
          </template>
        </el-alert>
        <el-alert
          v-else-if="!templateIsEdit && templateHiddenFields"
          title="当前账号只能看到数据集的部分字段；新建模板只能引用可见字段（DENY 字段不可用，MASK 字段保留）。"
          type="info"
          :closable="false"
          show-icon
          class="dialog-alert"
        />
        <el-form-item label="查询方案（字段 / 筛选 / 排序）">
          <QueryDesigner
            v-model="templateForm.definition"
            :fields="templateFields"
            :disabled="templateDefinitionLocked"
          />
          <div class="form-hint">
            模板只保存查询方案，不执行 SQL，也不改变数据权限；查询时仍按当前用户权限过滤/脱敏。
            编辑模板时若未修改查询方案，保存只会更新名称/描述，不会覆盖存储的完整定义。
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="templateDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="templateSaving" @click="submitTemplateForm">
          {{ templateIsEdit ? '保存' : '创建' }}
        </el-button>
      </template>
    </el-dialog>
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

.asset-cell {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.dataset-form :deep(.el-form-item) {
  margin-bottom: 20px;
}

.edit-asset {
  display: flex;
  align-items: center;
  gap: 8px;
}

.section-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 6px;
}

.section-title {
  font-size: 14px;
  font-weight: 600;
}

.asset-columns-panel {
  margin-bottom: 14px;
  padding: 10px 12px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
}

.asset-columns-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}

.draft-head {
  margin-top: 6px;
}

.draft-empty {
  margin-bottom: 10px;
}

.draft-field {
  margin-bottom: 10px;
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

.drawer-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 12px;
}

.drawer-toolbar-left,
.drawer-toolbar-right {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.template-search {
  width: 220px;
}
</style>
