<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import {
  ElMessage,
  ElMessageBox,
  type FormInstance,
  type FormRules,
} from 'element-plus'
import { Delete, Edit, Plus, Refresh, Search } from '@element-plus/icons-vue'

import { listDatasets } from '@/api/analytics'
import {
  createDataPolicy,
  deleteDataPolicy,
  listDataPolicies,
  updateDataPolicy,
} from '@/api/dataPolicies'
import { getAsset, listAssets } from '@/api/governance'
import { HttpError } from '@/api/http'
import { listRoles } from '@/api/roles'
import { listUsers } from '@/api/users'
import { useAuth } from '@/stores/auth'
import type {
  DataPolicyPayload,
  DataPolicyView,
  RoleView,
  UserView,
} from '@/types/api'
import type { DatasetView } from '@/types/analytics'
import type { AssetView, ColumnView } from '@/types/governance'
import { errorText, showErrorMessage } from '@/utils/feedback'
import { formatDateTime } from '@/utils/format'
import { assetTypeLabel, shortId } from '@/utils/governance'
import { createLatestRequest, runLatest } from '@/utils/latestRequest'
import {
  DATA_POLICY_ACTION_OPTIONS,
  DATA_POLICY_EFFECT_OPTIONS,
  DATA_POLICY_MASK_TYPE_OPTIONS,
  DATA_POLICY_RESOURCE_TYPE_OPTIONS,
  DATA_POLICY_SUBJECT_TYPE_OPTIONS,
  buildDataPolicyPayload,
  createDataPolicyForm,
  dataPolicyEffectText,
  dataPolicyOptionLabel,
  evaluatePolicyRowSupport,
  formatDataPolicyResource,
  formatDataPolicySubject,
  isPolicyRowSupported,
  normalizeDataPolicyView,
  normalizePolicyFilters,
  policyToForm,
  syncPolicyFormConstraints,
  validatePolicyForm,
  type DataPolicyFormModel,
  type PolicyRowSupport,
} from '@/utils/policy'

const auth = useAuth()

const canRead = computed(() => auth.hasPermission('system:policy:read'))
const canCreate = computed(() => auth.hasPermission('system:policy:create'))
const canUpdate = computed(() => auth.hasPermission('system:policy:update'))
const canDelete = computed(() => auth.hasPermission('system:policy:delete'))
// 关联读权限仅用于加载选择器候选与列表标签；缺失时允许手工输入 ID（见表单提示）。
const canReadUsers = computed(() => auth.hasPermission('system:user:read'))
const canReadRoles = computed(() => auth.hasPermission('system:role:read'))
const canReadDatasets = computed(() => auth.hasPermission('analytics:dataset:read'))
const canReadAssets = computed(() => auth.hasPermission('governance:asset:read'))

const POLICY_HELP_TEXT =
  '主体：USER 使用 sys_user.id（数字），ROLE 使用 sys_role.id（数字）；资源：DATASET=数据集 UUID、TABLE=资产 UUID、COLUMN=治理列 UUID（sourceColumnId）；动作仅 QUERY / EXPORT 会被后端实际匹配。' +
  '效果优先级 DENY > MASK > ALLOW；MASK 仅支持 COLUMN（NULL 强于 PARTIAL，同强度按更深资源优先），且只对列值脱敏、不隐藏字段。' +
  '组织节点（ORG_NODE）主体与 PREVIEW 动作当前无默认实现，本页不提供；遗留不支持行只读展示并提示原因（后端拒绝重写含不支持枚举/格式的遗留行，本页不提供删除）。' +
  '后端会校验枚举与引用：主体类型仅允许 USER/ROLE/ORG_NODE（本页仅提供 USER/ROLE），其中 USER/ROLE 的主体 ID 必须为已存在的数字 ID；资源类型仅允许 DATASET/TABLE/COLUMN，资源 ID 必须为 UUID 且对应记录已存在（DATASET→ana_dataset 数据集、TABLE→gov_asset 资产、COLUMN→gov_column 治理列）；动作仅 QUERY/EXPORT，效果仅 DENY/MASK；不符合时表单内显示后端错误。' +
  '后端不拦截重复策略（重复/重叠策略按上述优先级叠加）；删除数据集/资产/列后对应策略将不再命中；新增/修改/删除立即生效（下一次请求）。'

/* ---------------- 列表与筛选 ---------------- */

const subjectTypeFilter = ref('')
const subjectIdFilter = ref('')
const resourceTypeFilter = ref('')
const resourceIdFilter = ref('')

const page = ref(1)
const size = ref(20)
const total = ref(0)
const items = ref<DataPolicyView[]>([])
const loading = ref(false)
const loadError = ref('')
const listRequest = createLatestRequest()
const deletingId = ref<number | null>(null)

async function loadPolicies(): Promise<void> {
  // 没有 system:policy:read 权限时不发起请求，由模板展示缺少权限说明。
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
        items.value = (Array.isArray(result.items) ? result.items : [])
          .map((item) => normalizeDataPolicyView(item))
          .filter((item): item is DataPolicyView => item !== null)
        total.value = typeof result.total === 'number' ? result.total : items.value.length
        if (typeof result.page === 'number' && result.page > 0) {
          page.value = result.page
        }
        if (typeof result.size === 'number' && result.size > 0) {
          size.value = result.size
        }
      },
      onError: (error) => {
        loadError.value = errorText(error, '加载数据策略失败')
      },
      onSettled: () => {
        loading.value = false
      },
    },
    () => {
      const filters = normalizePolicyFilters({
        subjectType: subjectTypeFilter.value,
        subjectId: subjectIdFilter.value,
        resourceType: resourceTypeFilter.value,
        resourceId: resourceIdFilter.value,
      })
      return listDataPolicies({ ...filters, page: page.value, size: size.value })
    },
  )
}

function handleSearch(): void {
  page.value = 1
  void loadPolicies()
}

function handleReset(): void {
  subjectTypeFilter.value = ''
  subjectIdFilter.value = ''
  resourceTypeFilter.value = ''
  resourceIdFilter.value = ''
  page.value = 1
  void loadPolicies()
}

function handleSizeChange(): void {
  page.value = 1
  void loadPolicies()
}

function handleCurrentChange(): void {
  void loadPolicies()
}

/* ---------------- 关联选项（缺读权限时仅影响选择器，不影响手工输入） ---------------- */

const userOptions = ref<UserView[]>([])
const userOptionsLoading = ref(false)
const userOptionsError = ref('')
const userOptionsLoaded = ref(false)
const userOptionsRequest = createLatestRequest()

const roleOptions = ref<RoleView[]>([])
const roleOptionsLoading = ref(false)
const roleOptionsError = ref('')
const roleOptionsLoaded = ref(false)
const roleOptionsRequest = createLatestRequest()

const datasetOptions = ref<DatasetView[]>([])
const datasetOptionsLoading = ref(false)
const datasetOptionsError = ref('')
const datasetOptionsLoaded = ref(false)
const datasetOptionsRequest = createLatestRequest()

const assetOptions = ref<AssetView[]>([])
const assetOptionsLoading = ref(false)
const assetOptionsError = ref('')
const assetOptionsLoaded = ref(false)
const assetOptionsRequest = createLatestRequest()

async function loadUserOptions(force = false): Promise<void> {
  if (!canRead.value || !canReadUsers.value) {
    return
  }
  if (userOptionsLoaded.value && !force) {
    return
  }
  await runLatest(
    userOptionsRequest,
    {
      onStart: () => {
        userOptionsLoading.value = true
        userOptionsError.value = ''
      },
      onSuccess: (users) => {
        userOptions.value = users
        userOptionsLoaded.value = true
      },
      onError: (error) => {
        userOptionsError.value = errorText(error, '加载用户列表失败')
      },
      onSettled: () => {
        userOptionsLoading.value = false
      },
    },
    () => listUsers({ page: 1, size: 200 }).then((result) => (Array.isArray(result.items) ? result.items : [])),
  )
}

async function loadRoleOptions(force = false): Promise<void> {
  if (!canRead.value || !canReadRoles.value) {
    return
  }
  if (roleOptionsLoaded.value && !force) {
    return
  }
  await runLatest(
    roleOptionsRequest,
    {
      onStart: () => {
        roleOptionsLoading.value = true
        roleOptionsError.value = ''
      },
      onSuccess: (roles) => {
        roleOptions.value = roles
        roleOptionsLoaded.value = true
      },
      onError: (error) => {
        roleOptionsError.value = errorText(error, '加载角色列表失败')
      },
      onSettled: () => {
        roleOptionsLoading.value = false
      },
    },
    () => listRoles().then((result) => (Array.isArray(result.items) ? result.items : [])),
  )
}

async function loadDatasetOptions(force = false): Promise<void> {
  if (!canRead.value || !canReadDatasets.value) {
    return
  }
  if (datasetOptionsLoaded.value && !force) {
    return
  }
  await runLatest(
    datasetOptionsRequest,
    {
      onStart: () => {
        datasetOptionsLoading.value = true
        datasetOptionsError.value = ''
      },
      onSuccess: (datasets) => {
        datasetOptions.value = datasets
        datasetOptionsLoaded.value = true
      },
      onError: (error) => {
        datasetOptionsError.value = errorText(error, '加载数据集列表失败')
      },
      onSettled: () => {
        datasetOptionsLoading.value = false
      },
    },
    () =>
      listDatasets({ page: 1, size: 200 }).then((result) =>
        Array.isArray(result.items) ? result.items : [],
      ),
  )
}

async function loadAssetOptions(force = false): Promise<void> {
  if (!canRead.value || !canReadAssets.value) {
    return
  }
  if (assetOptionsLoaded.value && !force) {
    return
  }
  await runLatest(
    assetOptionsRequest,
    {
      onStart: () => {
        assetOptionsLoading.value = true
        assetOptionsError.value = ''
      },
      onSuccess: (assets) => {
        assetOptions.value = assets
        assetOptionsLoaded.value = true
      },
      onError: (error) => {
        assetOptionsError.value = errorText(error, '加载资产列表失败')
      },
      onSettled: () => {
        assetOptionsLoading.value = false
      },
    },
    () =>
      listAssets({ page: 1, size: 200 }).then((result) =>
        Array.isArray(result.items) ? result.items : [],
      ),
  )
}

function ensureOptionsForForm(): void {
  void loadUserOptions()
  void loadRoleOptions()
  void loadDatasetOptions()
  void loadAssetOptions()
}

/* ---------------- 标签解析（解析失败回退 #ID / 短 UUID） ---------------- */

const userLabelById = computed(() => {
  const map = new Map<string, string>()
  for (const user of userOptions.value) {
    map.set(String(user.id), `${user.displayName || user.username}（${user.username}）`)
  }
  return map
})

const roleLabelById = computed(() => {
  const map = new Map<string, string>()
  for (const role of roleOptions.value) {
    map.set(String(role.id), `${role.name || role.code}（${role.code}）`)
  }
  return map
})

const datasetLabelById = computed(() => {
  const map = new Map<string, string>()
  for (const dataset of datasetOptions.value) {
    map.set(dataset.id, `${dataset.name}（${dataset.code}）`)
  }
  return map
})

const assetLabelById = computed(() => {
  const map = new Map<string, string>()
  for (const asset of assetOptions.value) {
    map.set(asset.id, `${asset.name}（${asset.code}）· ${assetTypeLabel(asset.assetType)}`)
  }
  return map
})

const columnLabelCache = reactive<Record<string, string>>({})

function subjectDisplay(rawPolicy: unknown): string {
  const policy = rawPolicy as DataPolicyView
  let label: string | null = null
  if (policy.subjectType === 'USER') {
    label = userLabelById.value.get(policy.subjectId) ?? null
  } else if (policy.subjectType === 'ROLE') {
    label = roleLabelById.value.get(policy.subjectId) ?? null
  }
  return formatDataPolicySubject(policy.subjectType, policy.subjectId, label)
}

function resourceDisplay(rawPolicy: unknown): string {
  const policy = rawPolicy as DataPolicyView
  let label: string | null = null
  if (policy.resourceType === 'DATASET') {
    label = datasetLabelById.value.get(policy.resourceId) ?? null
  } else if (policy.resourceType === 'TABLE') {
    label = assetLabelById.value.get(policy.resourceId) ?? null
  } else if (policy.resourceType === 'COLUMN') {
    label = columnLabelCache[policy.resourceId] ?? null
  }
  return formatDataPolicyResource(policy.resourceType, policy.resourceId, label)
}

function rowSupport(rawRow: unknown): PolicyRowSupport {
  return evaluatePolicyRowSupport(rawRow as DataPolicyView)
}

function legacyReason(rawRow: unknown): string {
  return rowSupport(rawRow).reasons.join('；')
}

function rowIsSupported(rawRow: unknown): boolean {
  return isPolicyRowSupported(rawRow as DataPolicyView)
}

function effectText(rawRow: unknown): string {
  return dataPolicyEffectText(rawRow as Pick<DataPolicyView, 'effect' | 'maskType'>)
}

function effectTagType(effect: string): 'danger' | 'warning' | 'info' {
  if (effect === 'DENY') {
    return 'danger'
  }
  if (effect === 'MASK') {
    return 'warning'
  }
  return 'info'
}

/* ---------------- 新建 / 编辑 ---------------- */

type FormMode = 'create' | 'edit'

const formVisible = ref(false)
const formMode = ref<FormMode>('create')
const editingId = ref<number | null>(null)
const formRef = ref<FormInstance>()
const saving = ref(false)
const formError = ref('')
const form = reactive<DataPolicyFormModel>(createDataPolicyForm())
const isEdit = computed(() => formMode.value === 'edit')

// 列资源选择的父资产（仅用于加载列选项；策略本身只保存列 UUID）。
const columnAssetId = ref('')
const columnOptions = ref<ColumnView[]>([])
const columnOptionsLoading = ref(false)
const columnOptionsError = ref('')
const columnOptionsRequest = createLatestRequest()

const rules = computed<FormRules>(() => ({
  subjectType: [{ required: true, message: '请选择主体类型', trigger: 'change' }],
  subjectId: [
    { required: true, message: '请选择或输入主体 ID', trigger: 'change' },
    { max: 128, message: '主体 ID 不超过 128 个字符', trigger: 'blur' },
  ],
  resourceType: [{ required: true, message: '请选择资源类型', trigger: 'change' }],
  resourceId: [
    { required: true, message: '请选择或输入资源 ID', trigger: 'change' },
    { max: 256, message: '资源 ID 不超过 256 个字符', trigger: 'blur' },
  ],
  action: [{ required: true, message: '请选择动作', trigger: 'change' }],
  effect: [{ required: true, message: '请选择效果', trigger: 'change' }],
  maskType: [
    {
      validator: (_rule: unknown, value: unknown, callback: (error?: string | Error) => void) => {
        if (form.effect === 'MASK' && form.resourceType === 'COLUMN' && !value) {
          callback(new Error('MASK 需要选择脱敏方式'))
          return
        }
        callback()
      },
      trigger: 'change',
    },
  ],
}))

function applyFormConstraints(): void {
  const next = syncPolicyFormConstraints(form)
  form.effect = next.effect
  form.maskType = next.maskType
}

function resetColumnPicker(): void {
  columnOptionsRequest.invalidate()
  columnAssetId.value = ''
  columnOptions.value = []
  columnOptionsError.value = ''
  columnOptionsLoading.value = false
}

async function loadColumnOptions(assetId: string): Promise<void> {
  const token = columnOptionsRequest.begin()
  columnOptions.value = []
  columnOptionsError.value = ''
  columnOptionsLoading.value = false
  if (!assetId || !canRead.value || !canReadAssets.value) {
    return
  }
  columnOptionsLoading.value = true
  try {
    const detail = await getAsset(assetId)
    if (!columnOptionsRequest.isCurrent(token)) {
      return
    }
    const columns = Array.isArray(detail.columns) ? detail.columns : []
    columnOptions.value = columns
    for (const column of columns) {
      columnLabelCache[column.id] = `${column.name}（${shortId(column.id)}）`
    }
  } catch (error) {
    if (!columnOptionsRequest.isCurrent(token)) {
      return
    }
    columnOptionsError.value = errorText(error, '加载资产列失败')
  } finally {
    if (columnOptionsRequest.isCurrent(token)) {
      columnOptionsLoading.value = false
    }
  }
}

function handleColumnAssetChange(value: string | undefined): void {
  const assetId = typeof value === 'string' ? value : ''
  // 更换父资产后旧列不再属于新资产，必须重新选择列（不静默沿用旧 UUID）。
  form.resourceId = ''
  void loadColumnOptions(assetId)
}

function handleSubjectTypeChange(): void {
  // 主体类型切换后旧主体 ID 不再适用，清空并要求重新选择/输入。
  form.subjectId = ''
  void nextTick(() => formRef.value?.clearValidate('subjectId'))
}

function handleResourceTypeChange(): void {
  form.resourceId = ''
  resetColumnPicker()
  applyFormConstraints()
  void nextTick(() => formRef.value?.clearValidate(['resourceId', 'maskType']))
}

function handleEffectChange(): void {
  applyFormConstraints()
  void nextTick(() => formRef.value?.clearValidate('maskType'))
}

function handleFormClosed(): void {
  formError.value = ''
  resetColumnPicker()
}

function openCreate(): void {
  if (!canCreate.value || !canRead.value) {
    return
  }
  formMode.value = 'create'
  editingId.value = null
  formError.value = ''
  Object.assign(form, createDataPolicyForm())
  resetColumnPicker()
  formVisible.value = true
  ensureOptionsForForm()
  void nextTick(() => formRef.value?.clearValidate())
}

function openEdit(rawRow: unknown): void {
  if (!canUpdate.value) {
    return
  }
  const row = rawRow as DataPolicyView
  if (!isPolicyRowSupported(row)) {
    return
  }
  const model = policyToForm(row)
  if (!model) {
    return
  }
  formMode.value = 'edit'
  editingId.value = row.id
  formError.value = ''
  Object.assign(form, model)
  resetColumnPicker()
  formVisible.value = true
  ensureOptionsForForm()
  void nextTick(() => formRef.value?.clearValidate())
}

async function submitForm(): Promise<void> {
  const instance = formRef.value
  // 保存锁必须在任何 await 之前占用：instance.validate() 是异步的，快速双击/连续回车会在校验
  // 期间再次进入，导致重复 POST/PUT。saving 同时驱动按钮 loading/禁用与表单控件禁用。
  if (!instance || saving.value) {
    return
  }
  if (formMode.value === 'create' ? !canCreate.value : !canUpdate.value) {
    return
  }
  saving.value = true
  formError.value = ''
  try {
    const valid = await instance.validate().catch(() => false)
    if (!valid) {
      return
    }
    const validationError = validatePolicyForm(form)
    if (validationError) {
      formError.value = validationError
      return
    }
    const payload: DataPolicyPayload = buildDataPolicyPayload(form)
    if (formMode.value === 'create') {
      await createDataPolicy(payload)
      ElMessage.success('数据策略已创建')
    } else if (editingId.value !== null) {
      await updateDataPolicy(editingId.value, payload)
      ElMessage.success('数据策略已更新')
    }
    formVisible.value = false
    await loadPolicies()
  } catch (error) {
    if (error instanceof HttpError && error.status === 404) {
      formVisible.value = false
      ElMessage.warning('数据策略不存在或已被删除，已刷新列表')
      void loadPolicies()
    } else {
      // 400 校验失败/403 权限变化都在表单内展示后端 message；保留表单内容供修正。
      formError.value = errorText(error, '保存数据策略失败')
    }
  } finally {
    saving.value = false
  }
}

/* ---------------- 删除 ---------------- */

async function handleDelete(rawRow: unknown): Promise<void> {
  if (!canDelete.value) {
    return
  }
  const row = rawRow as DataPolicyView
  if (!isPolicyRowSupported(row) || deletingId.value !== null) {
    return
  }
  // 确认框前先占用删除锁，避免确认期间重复点击并发删除。
  deletingId.value = row.id
  try {
    try {
      await ElMessageBox.confirm(
        `删除数据策略 #${row.id}（${subjectDisplay(row)} → ${resourceDisplay(row)}，${dataPolicyOptionLabel(
          DATA_POLICY_ACTION_OPTIONS,
          row.action,
        )}，${dataPolicyEffectText(row)}）后不可恢复；审计日志保留。确认删除？`,
        '删除数据策略',
        { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    await deleteDataPolicy(row.id)
    ElMessage.success('数据策略已删除')
    if (items.value.length === 1 && page.value > 1) {
      page.value -= 1
    }
    await loadPolicies()
  } catch (error) {
    showErrorMessage(error, '删除数据策略失败')
    if (error instanceof HttpError && error.status === 404) {
      await loadPolicies()
    }
  } finally {
    deletingId.value = null
  }
}

/* ---------------- 选择器选项（含当前值回退，避免编辑时只显示裸 ID） ---------------- */

interface SelectOption {
  value: string
  label: string
}

function withCurrentOption(
  options: SelectOption[],
  current: string,
  currentLabel: (value: string) => string,
): SelectOption[] {
  if (!current || options.some((option) => option.value === current)) {
    return options
  }
  return [{ value: current, label: currentLabel(current) }, ...options]
}

const userSelectOptions = computed<SelectOption[]>(() => {
  const options = userOptions.value.map((user) => ({
    value: String(user.id),
    label: `${user.displayName || user.username}（${user.username}）· #${user.id}`,
  }))
  return withCurrentOption(options, form.subjectId, (value) => `当前用户（#${value}）`)
})

const roleSelectOptions = computed<SelectOption[]>(() => {
  const options = roleOptions.value.map((role) => ({
    value: String(role.id),
    label: `${role.name || role.code}（${role.code}）· #${role.id}`,
  }))
  return withCurrentOption(options, form.subjectId, (value) => `当前角色（#${value}）`)
})

const datasetSelectOptions = computed<SelectOption[]>(() => {
  const options = datasetOptions.value.map((dataset) => ({
    value: dataset.id,
    label: `${dataset.name}（${dataset.code}）· ${shortId(dataset.id)}`,
  }))
  return withCurrentOption(
    options,
    form.resourceId,
    (value) => `当前数据集（${shortId(value)}）`,
  )
})

const assetSelectOptions = computed<SelectOption[]>(() => {
  const options = assetOptions.value.map((asset) => ({
    value: asset.id,
    label: `${asset.name}（${asset.code}）· ${assetTypeLabel(asset.assetType)} · ${shortId(asset.id)}`,
  }))
  return withCurrentOption(
    options,
    form.resourceId,
    (value) => `当前资产（${shortId(value)}）`,
  )
})

const columnAssetSelectOptions = computed<SelectOption[]>(() =>
  assetOptions.value.map((asset) => ({
    value: asset.id,
    label: `${asset.name}（${asset.code}）· ${assetTypeLabel(asset.assetType)} · ${shortId(asset.id)}`,
  })),
)

const columnSelectOptions = computed<SelectOption[]>(() => {
  const options = columnOptions.value.map((column) => ({
    value: column.id,
    label: `${column.name}（${shortId(column.id)}）${column.dataType ? ` · ${column.dataType}` : ''}${
      column.active === false ? ' · 已失效' : ''
    }`,
  }))
  return withCurrentOption(
    options,
    form.resourceId,
    (value) => columnLabelCache[value] ?? `当前列（${shortId(value)}）`,
  )
})

const subjectManualPlaceholder = computed(() =>
  form.subjectType === 'USER'
    ? '请输入数字用户 ID（sys_user.id）'
    : '请输入数字角色 ID（sys_role.id）',
)

const subjectManualHint = computed(() => {
  if (form.subjectType === 'USER') {
    return '缺少 system:user:read 权限，无法加载用户列表；请手工输入已存在的数字用户 ID（sys_user.id），保存前会校验格式与存在性。'
  }
  return '缺少 system:role:read 权限，无法加载角色列表；请手工输入已存在的数字角色 ID（sys_role.id），保存前会校验格式与存在性。'
})

/* ---------------- 初始化与权限变化 ---------------- */

onMounted(() => {
  if (canRead.value) {
    void loadPolicies()
    ensureOptionsForForm()
  }
})

// 刷新认证信息后：获得读权限自动加载列表与选项；失去读权限时关闭表单。
watch(canRead, (allowed) => {
  if (allowed) {
    void loadPolicies()
    ensureOptionsForForm()
  } else {
    formVisible.value = false
    deletingId.value = null
  }
})

watch(canReadUsers, (allowed) => {
  if (allowed) {
    void loadUserOptions()
  }
})
watch(canReadRoles, (allowed) => {
  if (allowed) {
    void loadRoleOptions()
  }
})
watch(canReadDatasets, (allowed) => {
  if (allowed) {
    void loadDatasetOptions()
  }
})
watch(canReadAssets, (allowed) => {
  if (allowed) {
    void loadAssetOptions()
  }
})
</script>

<template>
  <div class="page">
    <el-card shadow="never" class="page-card">
      <el-alert
        v-if="!canRead"
        title="缺少 system:policy:read 权限"
        type="warning"
        :closable="false"
        show-icon
      />
      <p v-if="!canRead" class="no-permission-hint">
        当前账号没有查看数据策略的权限，页面不会请求策略或关联的用户/角色/资产/数据集选项。请联系管理员分配
        system:policy:read 权限，然后刷新认证信息或重新进入本页。
      </p>

      <template v-if="canRead">
        <div class="page-toolbar">
          <div class="page-toolbar-left">
            <el-select
              v-model="subjectTypeFilter"
              placeholder="主体类型"
              clearable
              class="filter-select"
              @change="handleSearch"
            >
              <el-option
                v-for="option in DATA_POLICY_SUBJECT_TYPE_OPTIONS"
                :key="option.value"
                :label="option.label"
                :value="option.value"
              />
            </el-select>
            <el-input
              v-model="subjectIdFilter"
              placeholder="主体 ID（数字）"
              clearable
              maxlength="128"
              class="filter-input"
              @keyup.enter="handleSearch"
              @clear="handleSearch"
            />
            <el-select
              v-model="resourceTypeFilter"
              placeholder="资源类型"
              clearable
              class="filter-select"
              @change="handleSearch"
            >
              <el-option
                v-for="option in DATA_POLICY_RESOURCE_TYPE_OPTIONS"
                :key="option.value"
                :label="option.label"
                :value="option.value"
              />
            </el-select>
            <el-input
              v-model="resourceIdFilter"
              placeholder="资源 ID（UUID）"
              clearable
              maxlength="256"
              class="filter-input wide"
              @keyup.enter="handleSearch"
              @clear="handleSearch"
            />
            <el-button type="primary" :icon="Search" @click="handleSearch">查询</el-button>
            <el-button @click="handleReset">重置</el-button>
          </div>
          <div class="page-toolbar-right">
            <el-button :icon="Refresh" :loading="loading" @click="loadPolicies">刷新</el-button>
            <el-button v-if="canCreate" type="primary" :icon="Plus" @click="openCreate">
              新建数据策略
            </el-button>
          </div>
        </div>

        <el-alert
          title="数据策略说明"
          type="info"
          :closable="false"
          show-icon
          class="help-alert"
          :description="POLICY_HELP_TEXT"
        />

        <el-alert
          v-if="loadError"
          :title="loadError"
          type="error"
          :closable="false"
          show-icon
          class="load-alert"
        />

        <el-table v-loading="loading" :data="items" row-key="id" empty-text="暂无数据策略">
          <el-table-column label="ID" width="76">
            <template #default="{ row }">
              <span class="code-text">#{{ row.id }}</span>
            </template>
          </el-table-column>
          <el-table-column label="主体" min-width="210" show-overflow-tooltip>
            <template #default="{ row }">{{ subjectDisplay(row) }}</template>
          </el-table-column>
          <el-table-column label="资源" min-width="250" show-overflow-tooltip>
            <template #default="{ row }">{{ resourceDisplay(row) }}</template>
          </el-table-column>
          <el-table-column label="动作" width="140">
            <template #default="{ row }">
              {{ dataPolicyOptionLabel(DATA_POLICY_ACTION_OPTIONS, row.action) }}
            </template>
          </el-table-column>
          <el-table-column label="效果" width="210">
            <template #default="{ row }">
              <el-tag size="small" effect="plain" :type="effectTagType(row.effect)">
                {{ effectText(row) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="启用" width="80" align="center">
            <template #default="{ row }">
              <el-tag :type="row.enabled ? 'success' : 'info'" size="small" effect="plain">
                {{ row.enabled ? '启用' : '停用' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="更新时间" width="176">
            <template #default="{ row }">
              <div>{{ formatDateTime(row.updatedAt) }}</div>
              <div v-if="row.updatedBy" class="muted-text cell-sub">{{ row.updatedBy }}</div>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="170" fixed="right">
            <template #default="{ row }">
              <div class="row-actions">
                <el-tooltip
                  v-if="!rowIsSupported(row)"
                  :content="legacyReason(row)"
                  placement="top"
                >
                  <span class="legacy-readonly">
                    <el-tag type="warning" size="small" effect="plain">遗留只读</el-tag>
                  </span>
                </el-tooltip>
                <template v-else>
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
                    :loading="deletingId === row.id"
                    :disabled="deletingId !== null"
                    @click="handleDelete(row)"
                  >
                    删除
                  </el-button>
                  <span v-if="!canUpdate && !canDelete" class="muted-text">—</span>
                </template>
              </div>
            </template>
          </el-table-column>
        </el-table>

        <div class="page-pager">
          <el-pagination
            v-model:current-page="page"
            v-model:page-size="size"
            :total="total"
            :page-sizes="[10, 20, 50, 100]"
            background
            layout="total, sizes, prev, pager, next, jumper"
            @size-change="handleSizeChange"
            @current-change="handleCurrentChange"
          />
        </div>
      </template>
    </el-card>

    <!-- 新建 / 编辑 -->
    <el-dialog
      v-model="formVisible"
      :title="isEdit ? '编辑数据策略' : '新建数据策略'"
      width="700px"
      :close-on-click-modal="false"
      destroy-on-close
      @closed="handleFormClosed"
    >
      <el-alert
        v-if="formError"
        :title="formError"
        type="error"
        :closable="false"
        show-icon
        class="form-alert"
      />
      <el-alert
        v-if="isEdit"
        title="编辑使用 PUT 全量字段覆盖；后端未提供单条详情接口，当前表单基于列表行快照，保存后将刷新列表。"
        type="info"
        :closable="false"
        show-icon
        class="form-alert"
      />

      <el-form ref="formRef" :model="form" :rules="rules" label-width="96px" @submit.prevent>
        <el-form-item label="主体类型" prop="subjectType">
          <el-select
            v-model="form.subjectType"
            class="full-width"
            :disabled="saving"
            @change="handleSubjectTypeChange"
          >
            <el-option
              v-for="option in DATA_POLICY_SUBJECT_TYPE_OPTIONS"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
          <div class="form-hint">仅支持 USER / ROLE（ORG_NODE 当前无默认解析器，不提供）；所选主体必须为已存在的数字 ID。</div>
        </el-form-item>

        <el-form-item label="主体 ID" prop="subjectId">
          <template v-if="form.subjectType === 'USER' && canReadUsers">
            <el-select
              v-model="form.subjectId"
              class="full-width"
              filterable
              allow-create
              default-first-option
              clearable
              :loading="userOptionsLoading"
              :disabled="saving"
              placeholder="选择用户，或直接输入数字用户 ID"
            >
              <el-option
                v-for="option in userSelectOptions"
                :key="option.value"
                :label="option.label"
                :value="option.value"
              />
            </el-select>
            <div class="form-hint" :class="{ 'error-text': !!userOptionsError }">
              {{
                userOptionsError
                  ? '加载用户列表失败：' + userOptionsError + '；仍可直接输入已存在的数字 ID。'
                  : 'USER 对应 sys_user.id（数字）；可选择或直接输入已存在的数字 ID。'
              }}
            </div>
          </template>
          <template v-else-if="form.subjectType === 'ROLE' && canReadRoles">
            <el-select
              v-model="form.subjectId"
              class="full-width"
              filterable
              allow-create
              default-first-option
              clearable
              :loading="roleOptionsLoading"
              :disabled="saving"
              placeholder="选择角色，或直接输入数字角色 ID"
            >
              <el-option
                v-for="option in roleSelectOptions"
                :key="option.value"
                :label="option.label"
                :value="option.value"
              />
            </el-select>
            <div class="form-hint" :class="{ 'error-text': !!roleOptionsError }">
              {{
                roleOptionsError
                  ? '加载角色列表失败：' + roleOptionsError + '；仍可直接输入已存在的数字 ID。'
                  : 'ROLE 对应 sys_role.id（数字）；可选择或直接输入已存在的数字 ID。'
              }}
            </div>
          </template>
          <template v-else>
            <el-input
              v-model="form.subjectId"
              maxlength="128"
              clearable
              :disabled="saving"
              :placeholder="subjectManualPlaceholder"
            />
            <div class="form-hint">{{ subjectManualHint }}</div>
          </template>
        </el-form-item>

        <el-form-item label="资源类型" prop="resourceType">
          <el-select
            v-model="form.resourceType"
            class="full-width"
            :disabled="saving"
            @change="handleResourceTypeChange"
          >
            <el-option
              v-for="option in DATA_POLICY_RESOURCE_TYPE_OPTIONS"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
          <div class="form-hint">
            DATASET=数据集 UUID；TABLE=资产 UUID；COLUMN=治理列 UUID（sourceColumnId）；所选资源必须为 UUID，且对应数据集/资产/治理列必须已存在。
          </div>
        </el-form-item>

        <el-form-item label="资源 ID" prop="resourceId">
          <template v-if="form.resourceType === 'DATASET'">
            <template v-if="canReadDatasets">
              <el-select
                v-model="form.resourceId"
                class="full-width"
                filterable
                allow-create
                default-first-option
                clearable
                :loading="datasetOptionsLoading"
                :disabled="saving"
                placeholder="选择数据集，或直接输入数据集 UUID"
              >
                <el-option
                  v-for="option in datasetSelectOptions"
                  :key="option.value"
                  :label="option.label"
                  :value="option.value"
                />
              </el-select>
              <div class="form-hint" :class="{ 'error-text': !!datasetOptionsError }">
                {{
                  datasetOptionsError
                    ? '加载数据集列表失败：' + datasetOptionsError + '；仍可直接输入已存在的 UUID。'
                    : 'DATASET 对应数据集 UUID（查询路径最上层）；必须为已存在的数据集 UUID。'
                }}
              </div>
            </template>
            <template v-else>
              <el-input
                v-model="form.resourceId"
                maxlength="256"
                clearable
                :disabled="saving"
                placeholder="请输入数据集 UUID"
              />
              <div class="form-hint">
                缺少 analytics:dataset:read 权限，无法加载数据集列表；请手工输入已存在的数据集 UUID。
              </div>
            </template>
          </template>

          <template v-else-if="form.resourceType === 'TABLE'">
            <template v-if="canReadAssets">
              <el-select
                v-model="form.resourceId"
                class="full-width"
                filterable
                allow-create
                default-first-option
                clearable
                :loading="assetOptionsLoading"
                :disabled="saving"
                placeholder="选择资产，或直接输入资产 UUID"
              >
                <el-option
                  v-for="option in assetSelectOptions"
                  :key="option.value"
                  :label="option.label"
                  :value="option.value"
                />
              </el-select>
              <div class="form-hint" :class="{ 'error-text': !!assetOptionsError }">
                {{
                  assetOptionsError
                    ? '加载资产列表失败：' + assetOptionsError + '；仍可直接输入已存在的 UUID。'
                    : 'TABLE 对应资产 UUID（数据集基座资产及模型/宽表物理来源资产均可命中）；必须为已存在的资产 UUID。'
                }}
              </div>
            </template>
            <template v-else>
              <el-input
                v-model="form.resourceId"
                maxlength="256"
                clearable
                :disabled="saving"
                placeholder="请输入资产 UUID"
              />
              <div class="form-hint">
                缺少 governance:asset:read 权限，无法加载资产列表；请手工输入已存在的资产 UUID。
              </div>
            </template>
          </template>

          <template v-else>
            <template v-if="canReadAssets">
              <el-select
                v-model="columnAssetId"
                class="full-width"
                filterable
                clearable
                :loading="assetOptionsLoading"
                :disabled="saving"
                placeholder="选择列所属资产（用于加载列；可留空直接输入列 UUID）"
                @change="handleColumnAssetChange"
              >
                <el-option
                  v-for="option in columnAssetSelectOptions"
                  :key="option.value"
                  :label="option.label"
                  :value="option.value"
                />
              </el-select>
              <el-select
                v-model="form.resourceId"
                class="full-width column-select"
                filterable
                allow-create
                default-first-option
                clearable
                :loading="columnOptionsLoading"
                :disabled="saving"
                placeholder="选择列，或直接输入列 UUID"
              >
                <el-option
                  v-for="option in columnSelectOptions"
                  :key="option.value"
                  :label="option.label"
                  :value="option.value"
                />
              </el-select>
              <div class="form-hint" :class="{ 'error-text': !!columnOptionsError }">
                {{
                  columnOptionsError
                    ? '加载资产列失败：' + columnOptionsError + '；仍可直接输入已存在的列 UUID。'
                    : 'COLUMN 对应治理列稳定 UUID（sourceColumnId）；先选资产可加载列；编辑已有列策略时保留原列 UUID，可直接改选或输入；必须为已存在的治理列 UUID。'
                }}
              </div>
            </template>
            <template v-else>
              <el-input
                v-model="form.resourceId"
                maxlength="256"
                clearable
                :disabled="saving"
                placeholder="请输入治理列 UUID（sourceColumnId）"
              />
              <div class="form-hint">
                缺少 governance:asset:read 权限，无法加载资产与列；请手工输入已存在的列 UUID（sourceColumnId）。
              </div>
            </template>
          </template>
        </el-form-item>

        <el-form-item label="动作" prop="action">
          <el-select v-model="form.action" class="full-width" :disabled="saving">
            <el-option
              v-for="option in DATA_POLICY_ACTION_OPTIONS"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
          <div class="form-hint">
            仅 QUERY / EXPORT 会被后端 PermissionEvaluator 实际匹配；PREVIEW 当前无执行路径，不提供。
          </div>
        </el-form-item>

        <el-form-item label="效果" prop="effect">
          <el-select
            v-model="form.effect"
            class="full-width"
            :disabled="saving"
            @change="handleEffectChange"
          >
            <el-option
              v-for="option in DATA_POLICY_EFFECT_OPTIONS"
              :key="option.value"
              :label="option.label"
              :value="option.value"
              :disabled="option.value === 'MASK' && form.resourceType !== 'COLUMN'"
            />
          </el-select>
          <div class="form-hint">
            DENY 优先于 MASK；MASK 仅支持 COLUMN，且只对列值脱敏、不隐藏字段；DENY 不携带 maskType。
          </div>
        </el-form-item>

        <el-form-item v-if="form.effect === 'MASK'" label="脱敏方式" prop="maskType">
          <el-select
            v-model="form.maskType"
            class="full-width"
            :disabled="saving || form.resourceType !== 'COLUMN'"
            placeholder="请选择 NULL 或 PARTIAL"
          >
            <el-option
              v-for="option in DATA_POLICY_MASK_TYPE_OPTIONS"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
          <div class="form-hint">NULL 强于 PARTIAL；同强度按更深的资源优先。</div>
        </el-form-item>

        <el-form-item label="启用">
          <el-switch
            v-model="form.enabled"
            :disabled="saving"
            active-text="启用"
            inactive-text="停用"
          />
          <div class="form-hint">停用后策略不参与评估，可稍后重新启用。</div>
        </el-form-item>
      </el-form>

      <template #footer>
        <el-button :disabled="saving" @click="formVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitForm">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.load-alert,
.help-alert {
  margin-bottom: 12px;
}

.no-permission-hint {
  margin: 12px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  line-height: 1.7;
}

.filter-input {
  width: 200px;
}

.filter-input.wide {
  width: 300px;
}

.filter-select {
  width: 170px;
}

.cell-sub {
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.4;
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 2px;
}

.legacy-readonly {
  display: inline-flex;
  align-items: center;
}

.form-alert {
  margin-bottom: 12px;
}

.column-select {
  margin-top: 8px;
}
</style>
