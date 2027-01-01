<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import {
  Delete,
  Edit,
  Plus,
  Refresh,
  Search,
  View,
  VideoPlay,
} from '@element-plus/icons-vue'

import {
  createQualityRule,
  deleteQualityRule,
  getAsset,
  getQualityRule,
  listAssets,
  listQualityCheckRuns,
  listQualityResults,
  listQualityRules,
  runQualityRule,
  updateQualityRule,
  type QualityResultQuery,
  type QualityRuleQuery,
} from '@/api/governance'
import { HttpError } from '@/api/http'
import { useAuth } from '@/stores/auth'
import type {
  AssetView,
  ColumnView,
  QualityCheckRunView,
  QualityResultView,
  QualityRulePayload,
  QualityRuleType,
  QualityRuleView,
  QualitySeverity,
} from '@/types/governance'
import { errorText, showErrorMessage } from '@/utils/feedback'
import { formatDateTime } from '@/utils/format'
import { createLatestRequest, runLatest } from '@/utils/latestRequest'
import {
  QUALITY_RESULT_STATUS_OPTIONS,
  QUALITY_RULE_TYPE_OPTIONS,
  QUALITY_SEVERITY_OPTIONS,
  isUuid,
  jsonPrettyText,
  jsonText,
  isActiveOperationRun,
  normalizeJsonObject,
  operationRunStatusLabel,
  operationRunStatusTag,
  qualityResultStatusLabel,
  qualityResultStatusTag,
  qualityRuleTypeLabel,
  qualityRuleTypeTag,
  qualitySeverityTag,
  ruleParamsExample,
  shortId,
} from '@/utils/governance'

const auth = useAuth()

const canRead = computed(() => auth.hasPermission('governance:quality:read'))
const canManage = computed(() => auth.hasPermission('governance:quality:manage'))
const canRun = computed(() => auth.hasPermission('governance:quality:run'))
const canAssetRead = computed(() => auth.hasPermission('governance:asset:read'))

type TabName = 'rules' | 'results' | 'checks'
const activeTab = ref<TabName>('rules')

/* ---------------- 资产与列选项 ---------------- */

const assets = ref<AssetView[]>([])
const assetsLoading = ref(false)
const assetsError = ref('')
const assetsRequest = createLatestRequest()

async function loadAssets(): Promise<void> {
  if (!canAssetRead.value) {
    return
  }
  await runLatest(
    assetsRequest,
    {
      onStart: () => {
        assetsLoading.value = true
        assetsError.value = ''
      },
      onSuccess: (result) => {
        assets.value = Array.isArray(result.items) ? result.items : []
      },
      onError: (error) => {
        assetsError.value = errorText(error, '加载资产列表失败')
      },
      onSettled: () => {
        assetsLoading.value = false
      },
    },
    () => listAssets({ page: 1, size: 200 }),
  )
}

const columnLabelCache = reactive<Record<string, string>>({})

function assetDisplay(assetId: string | null | undefined): string {
  if (!assetId) {
    return '—'
  }
  const matched = assets.value.find((item) => item.id === assetId)
  return matched ? `${matched.name}（${matched.code}）` : shortId(assetId)
}

function columnDisplay(columnId: string | null | undefined): string {
  if (!columnId) {
    return '—'
  }
  return columnLabelCache[columnId] || shortId(columnId)
}

/* ---------------- 规则列表 ---------------- */

const assetIdFilter = ref('')
const columnIdFilter = ref('')
const ruleTypeFilter = ref('')
const enabledFilter = ref('')
const page = ref(1)
const size = ref(20)
const total = ref(0)
const items = ref<QualityRuleView[]>([])
const loading = ref(false)
const loadError = ref('')

const filterColumns = ref<ColumnView[]>([])
const filterColumnsLoading = ref(false)
const filterColumnsError = ref('')
const filterColumnsRequest = createLatestRequest()

function rowIndex(index: number): number {
  return (page.value - 1) * size.value + index + 1
}

async function loadFilterColumns(assetId: string): Promise<void> {
  const token = filterColumnsRequest.begin()
  if (!canAssetRead.value) {
    return
  }
  filterColumns.value = []
  filterColumnsError.value = ''
  filterColumnsLoading.value = false
  if (!assetId || !isUuid(assetId)) {
    return
  }
  filterColumnsLoading.value = true
  try {
    const detail = await getAsset(assetId)
    if (!filterColumnsRequest.isCurrent(token)) {
      return
    }
    const columns = Array.isArray(detail.columns) ? detail.columns : []
    filterColumns.value = columns
    for (const column of columns) {
      columnLabelCache[column.id] = column.name
    }
  } catch (error) {
    if (!filterColumnsRequest.isCurrent(token)) {
      return
    }
    filterColumnsError.value = errorText(error, '加载资产列失败')
  } finally {
    if (filterColumnsRequest.isCurrent(token)) {
      filterColumnsLoading.value = false
    }
  }
}

function handleFilterAssetChange(value: string | undefined): void {
  const next = typeof value === 'string' ? value.trim() : ''
  assetIdFilter.value = next
  columnIdFilter.value = ''
  if (canAssetRead.value && next && isUuid(next)) {
    void loadFilterColumns(next)
  } else {
    filterColumns.value = []
    filterColumnsRequest.invalidate()
    filterColumnsLoading.value = false
  }
  handleRuleSearch()
}

const rulesRequest = createLatestRequest()

async function loadRules(): Promise<void> {
  if (!canRead.value) {
    return
  }
  // el-select 清空后可能给出 undefined，这里统一归一化为字符串再校验。
  const assetFilterText = String(assetIdFilter.value ?? '').trim()
  const columnFilterText = String(columnIdFilter.value ?? '').trim()
  if (
    (assetFilterText && !isUuid(assetFilterText)) ||
    (columnFilterText && !isUuid(columnFilterText))
  ) {
    // 本地校验失败也要作废在途列表请求，避免旧响应覆盖错误提示。
    rulesRequest.invalidate()
    loading.value = false
    items.value = []
    total.value = 0
    loadError.value = '资产/列筛选条件必须是合法 UUID'
    return
  }
  await runLatest(
    rulesRequest,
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
        loadError.value = errorText(error, '加载质量规则失败')
      },
      onSettled: () => {
        loading.value = false
      },
    },
    () => {
      const query: QualityRuleQuery = {
        page: page.value,
        size: size.value,
        assetId: assetFilterText || undefined,
        columnId: columnFilterText || undefined,
        ruleType: ruleTypeFilter.value || undefined,
        enabled:
          enabledFilter.value === 'true'
            ? true
            : enabledFilter.value === 'false'
              ? false
              : undefined,
      }
      return listQualityRules(query)
    },
  )
}

function handleRuleSearch(): void {
  page.value = 1
  void loadRules()
}

function handleRuleReset(): void {
  assetIdFilter.value = ''
  columnIdFilter.value = ''
  ruleTypeFilter.value = ''
  enabledFilter.value = ''
  filterColumns.value = []
  filterColumnsError.value = ''
  filterColumnsRequest.invalidate()
  filterColumnsLoading.value = false
  page.value = 1
  void loadRules()
}

function handleRuleSizeChange(): void {
  page.value = 1
  void loadRules()
}

function handleRuleCurrentChange(): void {
  void loadRules()
}

/* ---------------- 规则选项（结果筛选 & 名称解析） ---------------- */

const ruleOptions = ref<QualityRuleView[]>([])
const ruleOptionsLoading = ref(false)
const ruleOptionsError = ref('')
const ruleOptionsLoaded = ref(false)

async function loadRuleOptions(force = false): Promise<void> {
  if (!canRead.value || ruleOptionsLoading.value) {
    return
  }
  if (ruleOptionsLoaded.value && !force) {
    return
  }
  ruleOptionsLoading.value = true
  ruleOptionsError.value = ''
  try {
    const result = await listQualityRules({ page: 1, size: 200 })
    ruleOptions.value = Array.isArray(result.items) ? result.items : []
    ruleOptionsLoaded.value = true
  } catch (error) {
    ruleOptionsError.value = errorText(error, '加载质量规则选项失败')
  } finally {
    ruleOptionsLoading.value = false
  }
}

function ruleDisplay(ruleId: number): string {
  const matched =
    ruleOptions.value.find((item) => item.id === ruleId) ??
    items.value.find((item) => item.id === ruleId)
  return matched ? `#${ruleId} ${matched.name}` : `#${ruleId}`
}

/* ---------------- 规则新增/编辑 ---------------- */

interface RuleForm {
  assetId: string
  columnId: string
  name: string
  ruleType: QualityRuleType
  paramsText: string
  severity: QualitySeverity
  enabled: boolean
  description: string
}

const ruleDialogVisible = ref(false)
const ruleDialogMode = ref<'create' | 'edit'>('create')
const ruleEditingId = ref<number | null>(null)
const ruleFormRef = ref<FormInstance>()
const ruleFormLoading = ref(false)
const ruleSaving = ref(false)
const ruleDialogError = ref('')
const ruleIsEdit = computed(() => ruleDialogMode.value === 'edit')
let ruleEditSeq = 0

const ruleForm = reactive<RuleForm>({
  assetId: '',
  columnId: '',
  name: '',
  ruleType: 'NOT_NULL',
  paramsText: '{}',
  severity: 'ERROR',
  enabled: true,
  description: '',
})

const ruleColumns = ref<ColumnView[]>([])
const ruleColumnsLoading = ref(false)
const ruleColumnsError = ref('')
const ruleColumnsRequest = createLatestRequest()

const RULE_TYPE_HINTS: Record<string, string> = {
  NOT_NULL: '要求列值非空；params 通常为 {}',
  UNIQUE: '要求列值唯一；params 通常为 {}',
  REGEX: '要求列值匹配正则；params 例如 {"pattern":"^[0-9]+$"}',
  RANGE: '要求列值在数值范围内；params 例如 {"min":0,"max":100}',
  ROW_COUNT: '表级规则，columnId 必须为空；params 例如 {"min":1}',
}

function ruleTypeHint(ruleType: string): string {
  return RULE_TYPE_HINTS[ruleType] ?? ''
}

function validateRuleParams(
  _rule: unknown,
  value: unknown,
  callback: (error?: string | Error) => void,
): void {
  const text = typeof value === 'string' ? value.trim() : ''
  if (!text) {
    callback(new Error('params 必须是 JSON 对象，例如 {}'))
    return
  }
  try {
    const parsed: unknown = JSON.parse(text)
    if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) {
      callback(new Error('params 必须为 JSON 对象（例如 {"min":1}），不能是数组、字符串或 null'))
      return
    }
    callback()
  } catch (error) {
    callback(
      new Error(`params 不是合法 JSON：${error instanceof Error ? error.message : '解析失败'}`),
    )
  }
}

function validateRuleAsset(
  _rule: unknown,
  value: unknown,
  callback: (error?: string | Error) => void,
): void {
  const text = typeof value === 'string' ? value.trim() : ''
  if (!text) {
    callback(new Error('请选择或输入资产 UUID'))
    return
  }
  if (!isUuid(text)) {
    callback(new Error('资产 ID 必须是合法 UUID'))
    return
  }
  callback()
}

function validateRuleColumn(
  _rule: unknown,
  value: unknown,
  callback: (error?: string | Error) => void,
): void {
  if (ruleForm.ruleType === 'ROW_COUNT') {
    callback()
    return
  }
  const text = typeof value === 'string' ? value.trim() : ''
  if (!text) {
    callback(new Error('请选择或输入列 UUID'))
    return
  }
  if (!isUuid(text)) {
    callback(new Error('列 ID 必须是合法 UUID'))
    return
  }
  callback()
}

const ruleRules = computed<FormRules>(() => ({
  assetId: [{ validator: validateRuleAsset, trigger: 'change' }],
  columnId: [{ validator: validateRuleColumn, trigger: 'change' }],
  name: [
    { required: true, message: '请输入规则名称', trigger: 'blur' },
    { max: 256, message: '规则名称不超过 256 个字符', trigger: 'blur' },
  ],
  ruleType: [{ required: true, message: '请选择规则类型', trigger: 'change' }],
  severity: [{ required: true, message: '请选择严重级别', trigger: 'change' }],
  paramsText: [{ validator: validateRuleParams, trigger: 'blur' }],
}))

watch(
  () => ruleForm.ruleType,
  (value) => {
    if (value === 'ROW_COUNT') {
      ruleForm.columnId = ''
    }
  },
)

async function loadRuleAssetColumns(assetId: string, clearColumn: boolean): Promise<void> {
  const token = ruleColumnsRequest.begin()
  ruleColumns.value = []
  ruleColumnsError.value = ''
  ruleColumnsLoading.value = false
  if (clearColumn) {
    ruleForm.columnId = ''
  }
  if (!canAssetRead.value || !isUuid(assetId)) {
    return
  }
  ruleColumnsLoading.value = true
  try {
    const detail = await getAsset(assetId)
    if (!ruleColumnsRequest.isCurrent(token)) {
      return
    }
    const columns = Array.isArray(detail.columns) ? detail.columns : []
    ruleColumns.value = columns
    for (const column of columns) {
      columnLabelCache[column.id] = column.name
    }
  } catch (error) {
    if (!ruleColumnsRequest.isCurrent(token)) {
      return
    }
    ruleColumnsError.value = errorText(error, '加载资产列失败')
  } finally {
    if (ruleColumnsRequest.isCurrent(token)) {
      ruleColumnsLoading.value = false
    }
  }
}

function handleRuleAssetChange(value: string | undefined): void {
  const next = typeof value === 'string' ? value.trim() : ''
  void loadRuleAssetColumns(next, true)
}

function openRuleCreate(): void {
  ruleEditSeq += 1
  ruleColumnsRequest.invalidate()
  ruleColumnsLoading.value = false
  ruleDialogMode.value = 'create'
  ruleEditingId.value = null
  const filterAsset = String(assetIdFilter.value ?? '').trim()
  ruleForm.assetId = isUuid(filterAsset) ? filterAsset : ''
  ruleForm.columnId = ''
  ruleForm.name = ''
  ruleForm.ruleType = 'NOT_NULL'
  ruleForm.paramsText = '{}'
  ruleForm.severity = 'ERROR'
  ruleForm.enabled = true
  ruleForm.description = ''
  ruleDialogError.value = ''
  ruleFormLoading.value = false
  ruleColumns.value = []
  ruleColumnsError.value = ''
  ruleDialogVisible.value = true
  if (ruleForm.assetId) {
    void loadRuleAssetColumns(ruleForm.assetId, false)
  }
  void nextTick(() => ruleFormRef.value?.clearValidate())
}

async function openRuleEdit(rawRow: unknown): Promise<void> {
  const row = rawRow as QualityRuleView
  const seq = ++ruleEditSeq
  ruleColumnsRequest.invalidate()
  ruleColumnsLoading.value = false
  ruleDialogMode.value = 'edit'
  ruleEditingId.value = row.id
  ruleForm.assetId = row.assetId
  ruleForm.columnId = row.ruleType === 'ROW_COUNT' ? '' : row.columnId ?? ''
  ruleForm.name = row.name
  ruleForm.ruleType = (row.ruleType as QualityRuleType) || 'NOT_NULL'
  ruleForm.paramsText = jsonPrettyText(row.params)
  ruleForm.severity = (row.severity as QualitySeverity) || 'ERROR'
  ruleForm.enabled = row.enabled !== false
  ruleForm.description = row.description ?? ''
  ruleDialogError.value = ''
  ruleDialogVisible.value = true
  ruleColumns.value = []
  ruleColumnsError.value = ''
  void loadRuleAssetColumns(ruleForm.assetId, false)
  ruleFormLoading.value = true
  try {
    if (!canRead.value) {
      return
    }
    // 以最新规则详情回填，避免用列表快照覆盖并发修改。
    const latest = await getQualityRule(row.id)
    if (seq !== ruleEditSeq || ruleDialogMode.value !== 'edit' || ruleEditingId.value !== row.id) {
      return
    }
    ruleForm.assetId = latest.assetId
    ruleForm.columnId = latest.ruleType === 'ROW_COUNT' ? '' : latest.columnId ?? ''
    ruleForm.name = latest.name
    ruleForm.ruleType = (latest.ruleType as QualityRuleType) || 'NOT_NULL'
    ruleForm.paramsText = jsonPrettyText(latest.params)
    ruleForm.severity = (latest.severity as QualitySeverity) || 'ERROR'
    ruleForm.enabled = latest.enabled !== false
    ruleForm.description = latest.description ?? ''
    if (latest.assetId !== row.assetId) {
      void loadRuleAssetColumns(latest.assetId, false)
    }
    void nextTick(() => ruleFormRef.value?.clearValidate())
  } catch (error) {
    if (seq !== ruleEditSeq) {
      return
    }
    showErrorMessage(error, '加载质量规则详情失败')
    ruleDialogVisible.value = false
    await loadRules()
  } finally {
    if (seq === ruleEditSeq) {
      ruleFormLoading.value = false
    }
  }
}

async function submitRuleForm(): Promise<void> {
  const instance = ruleFormRef.value
  if (!instance || ruleSaving.value || ruleFormLoading.value) {
    return
  }
  const valid = await instance.validate().catch(() => false)
  if (!valid) {
    return
  }
  let params: Record<string, unknown>
  try {
    params = normalizeJsonObject(JSON.parse(ruleForm.paramsText.trim() || '{}'))
  } catch (error) {
    ElMessage.error(errorText(error, 'params JSON 解析失败'))
    return
  }
  const assetId = String(ruleForm.assetId ?? '').trim()
  const columnId =
    ruleForm.ruleType === 'ROW_COUNT' ? null : String(ruleForm.columnId ?? '').trim()
  if (!isUuid(assetId)) {
    ElMessage.error('资产 ID 必须是合法 UUID')
    return
  }
  if (columnId !== null && !isUuid(columnId)) {
    ElMessage.error('列 ID 必须是合法 UUID；ROW_COUNT 为表级规则，columnId 必须为空')
    return
  }
  const payload: QualityRulePayload = {
    assetId,
    columnId,
    name: ruleForm.name.trim(),
    ruleType: ruleForm.ruleType,
    params,
    severity: ruleForm.severity,
    enabled: ruleForm.enabled,
    description: ruleForm.description.trim(),
  }
  ruleSaving.value = true
  ruleDialogError.value = ''
  try {
    if (ruleDialogMode.value === 'create') {
      await createQualityRule(payload)
      ElMessage.success('质量规则已创建')
    } else if (ruleEditingId.value !== null) {
      await updateQualityRule(ruleEditingId.value, payload)
      ElMessage.success('质量规则已更新')
    }
    ruleDialogVisible.value = false
    ruleOptionsLoaded.value = false
    await loadRules()
  } catch (error) {
    ruleDialogError.value = errorText(error, '保存质量规则失败')
    showErrorMessage(error, '保存质量规则失败')
    if (error instanceof HttpError && (error.status === 409 || error.status === 404)) {
      await loadRules()
    }
  } finally {
    ruleSaving.value = false
  }
}

async function handleRuleDelete(rawRow: unknown): Promise<void> {
  const row = rawRow as QualityRuleView
  if (ruleDeletingId.value !== null) {
    return
  }
  // 确认框前先占用删除锁，避免确认期间重复点击并发删除。
  ruleDeletingId.value = row.id
  try {
    try {
      await ElMessageBox.confirm(
        `删除质量规则「${row.name}」将同时删除其检查结果，且不可恢复；确认删除？`,
        '删除质量规则',
        { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    await deleteQualityRule(row.id)
    ElMessage.success('质量规则已删除')
    ruleOptionsLoaded.value = false
    if (items.value.length === 1 && page.value > 1) {
      page.value -= 1
    }
    await loadRules()
    if (resultsRuleId.value === row.id) {
      resultsRuleId.value = ''
    }
  } catch (error) {
    showErrorMessage(error, '删除质量规则失败')
    if (error instanceof HttpError && (error.status === 409 || error.status === 404)) {
      await loadRules()
    }
  } finally {
    ruleDeletingId.value = null
  }
}

/* ---------------- 检查结果 ---------------- */

const resultsRuleId = ref<number | ''>('')
const resultsStatus = ref('')
const resultsPage = ref(1)
const resultsSize = ref(20)
const resultsTotal = ref(0)
const results = ref<QualityResultView[]>([])
const resultsLoading = ref(false)
const resultsError = ref('')
const resultsRequest = createLatestRequest()

function resultsRowIndex(index: number): number {
  return (resultsPage.value - 1) * resultsSize.value + index + 1
}

async function loadResults(): Promise<void> {
  if (!canRead.value) {
    return
  }
  await runLatest(
    resultsRequest,
    {
      onStart: () => {
        resultsLoading.value = true
        resultsError.value = ''
      },
      onSuccess: (result) => {
        results.value = Array.isArray(result.items) ? result.items : []
        resultsTotal.value = typeof result.total === 'number' ? result.total : results.value.length
        if (typeof result.page === 'number' && result.page > 0) {
          resultsPage.value = result.page
        }
        if (typeof result.size === 'number' && result.size > 0) {
          resultsSize.value = result.size
        }
      },
      onError: (error) => {
        resultsError.value = errorText(error, '加载质量检查结果失败')
      },
      onSettled: () => {
        resultsLoading.value = false
      },
    },
    () => {
      const query: QualityResultQuery = {
        page: resultsPage.value,
        size: resultsSize.value,
        ruleId: typeof resultsRuleId.value === 'number' ? resultsRuleId.value : undefined,
        status: resultsStatus.value || undefined,
      }
      return listQualityResults(query)
    },
  )
}

function handleResultSearch(): void {
  resultsPage.value = 1
  void loadResults()
}

function handleResultReset(): void {
  resultsRuleId.value = ''
  resultsStatus.value = ''
  resultsPage.value = 1
  void loadResults()
}

function handleResultSizeChange(): void {
  resultsPage.value = 1
  void loadResults()
}

function handleResultCurrentChange(): void {
  void loadResults()
}

function openRuleResults(rawRow: unknown): void {
  const row = rawRow as QualityRuleView
  resultsRuleId.value = row.id
  resultsStatus.value = ''
  resultsPage.value = 1
  activeTab.value = 'results'
}

/* ---------------- 立即运行 / 检查批次 ---------------- */

const runBusyKey = ref('')
const ruleDeletingId = ref<number | null>(null)

async function handleRuleRun(rawRow: unknown): Promise<void> {
  const row = rawRow as QualityRuleView
  if (!canRun.value || runBusyKey.value) {
    return
  }
  if (row.enabled === false) {
    ElMessage.warning('规则已停用，启用后才能运行')
    return
  }
  // 确认框前先占用运行锁，避免确认期间重复点击并发触发多次检查。
  runBusyKey.value = `run-${row.id}`
  try {
    try {
      await ElMessageBox.confirm(
        `将立即运行质量规则「${row.name}」（系统执行身份、只读聚合 SQL，不返回被检查数据值）；结果写入质量结果并记录批次。确认运行？`,
        '立即运行',
        { type: 'info', confirmButtonText: '运行', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    const run = await runQualityRule(row.id)
    ElMessage.success(run?.runId ? `已触发，运行 ID：${run.runId}` : '已触发质量检查')
    ruleOptionsLoaded.value = false
    checkPage.value = 1
    // 切换页签会触发 watch(activeTab) 加载检查批次。
    activeTab.value = 'checks'
  } catch (error) {
    showErrorMessage(error, '运行质量规则失败')
    if (error instanceof HttpError && (error.status === 409 || error.status === 400 || error.status === 404)) {
      await loadRules()
    }
  } finally {
    runBusyKey.value = ''
  }
}

const checkPage = ref(1)
const checkSize = ref(20)
const checkTotal = ref(0)
const checkRuns = ref<QualityCheckRunView[]>([])
const checksLoading = ref(false)
const checksError = ref('')
let checkSeq = 0
let checkPollTimer: ReturnType<typeof setInterval> | null = null

function stopCheckPolling(): void {
  if (checkPollTimer !== null) {
    clearInterval(checkPollTimer)
    checkPollTimer = null
  }
}

function ensureCheckPolling(): void {
  if (activeTab.value === 'checks' && checkRuns.value.some((run) => isActiveOperationRun(run.status))) {
    if (checkPollTimer === null) {
      checkPollTimer = setInterval(() => {
        void loadCheckRuns(true)
      }, 3000)
    }
  } else {
    stopCheckPolling()
  }
}

async function loadCheckRuns(silent = false): Promise<void> {
  if (!canRead.value) {
    return
  }
  const seq = ++checkSeq
  if (!silent) {
    checksLoading.value = true
    checksError.value = ''
  }
  try {
    const result = await listQualityCheckRuns({ page: checkPage.value, size: checkSize.value })
    if (seq !== checkSeq) {
      return
    }
    checkRuns.value = Array.isArray(result.items) ? result.items : []
    checkTotal.value = typeof result.total === 'number' ? result.total : checkRuns.value.length
    if (typeof result.page === 'number' && result.page > 0) {
      checkPage.value = result.page
    }
    if (typeof result.size === 'number' && result.size > 0) {
      checkSize.value = result.size
    }
    ensureCheckPolling()
  } catch (error) {
    if (seq === checkSeq) {
      stopCheckPolling()
      if (!silent) {
        checksError.value = errorText(error, '加载质量检查批次失败')
      }
    }
  } finally {
    if (seq === checkSeq) {
      checksLoading.value = false
    }
  }
}

function handleCheckSizeChange(): void {
  checkPage.value = 1
  void loadCheckRuns()
}

function handleCheckCurrentChange(): void {
  void loadCheckRuns()
}

/* ---------------- 页签切换 ---------------- */

watch(activeTab, (tab) => {
  stopCheckPolling()
  if (tab === 'rules') {
    void loadRules()
  } else if (tab === 'results') {
    void loadRuleOptions()
    void loadResults()
  } else {
    void loadCheckRuns()
  }
})

onMounted(() => {
  if (canRead.value) {
    void loadRules()
  }
  if (canAssetRead.value) {
    void loadAssets()
  }
})

// 刷新认证信息后若获得读取权限，自动加载规则与资产选项。
watch(canRead, (allowed) => {
  if (allowed) {
    void loadRules()
  }
})
watch(canAssetRead, (allowed) => {
  if (allowed) {
    void loadAssets()
  }
})

onBeforeUnmount(() => {
  stopCheckPolling()
})
</script>

<template>
  <div class="page">
    <el-card shadow="never" class="page-card">
      <el-alert
        v-if="!canRead"
        title="缺少 governance:quality:read 权限"
        type="warning"
        :closable="false"
        show-icon
      />
      <p v-if="!canRead" class="no-permission-hint">
        当前账号没有查看质量规则与结果的权限，页面不会请求规则列表或结果列表。请联系管理员分配
        governance:quality:read 权限，然后刷新认证信息或重新进入本页。
      </p>

      <el-tabs v-else v-model="activeTab">
        <el-tab-pane label="质量规则" name="rules">
          <el-alert
            v-if="canAssetRead && assetsError"
            :title="`加载资产列表失败：${assetsError}`"
            type="warning"
            :closable="false"
            show-icon
            class="load-alert"
          />
          <div class="page-toolbar">
            <div class="page-toolbar-left">
              <el-select
                v-if="canAssetRead"
                v-model="assetIdFilter"
                placeholder="全部资产（可输入 UUID）"
                clearable
                filterable
                allow-create
                default-first-option
                class="filter-select-wide"
                :loading="assetsLoading"
                @change="handleFilterAssetChange"
              >
                <el-option
                  v-for="asset in assets"
                  :key="asset.id"
                  :label="`${asset.name}（${asset.code}）`"
                  :value="asset.id"
                />
              </el-select>
              <el-input
                v-else
                v-model="assetIdFilter"
                placeholder="按资产 UUID 筛选"
                clearable
                class="filter-select-wide"
                @keyup.enter="handleRuleSearch"
                @clear="handleRuleSearch"
              />
              <el-select
                v-if="canAssetRead"
                v-model="columnIdFilter"
                placeholder="全部列（可输入 UUID）"
                clearable
                filterable
                allow-create
                default-first-option
                class="filter-select-wide"
                :loading="filterColumnsLoading"
                @change="handleRuleSearch"
              >
                <el-option
                  v-for="column in filterColumns"
                  :key="column.id"
                  :label="`${column.name}${column.active === false ? '（失效）' : ''}`"
                  :value="column.id"
                />
              </el-select>
              <el-input
                v-else
                v-model="columnIdFilter"
                placeholder="按列 UUID 筛选"
                clearable
                class="filter-select-wide"
                @keyup.enter="handleRuleSearch"
                @clear="handleRuleSearch"
              />
              <el-select
                v-model="ruleTypeFilter"
                placeholder="全部规则类型"
                clearable
                class="filter-select"
                @change="handleRuleSearch"
              >
                <el-option
                  v-for="option in QUALITY_RULE_TYPE_OPTIONS"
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
                @change="handleRuleSearch"
              >
                <el-option label="启用" value="true" />
                <el-option label="停用" value="false" />
              </el-select>
              <el-button type="primary" :icon="Search" @click="handleRuleSearch">查询</el-button>
              <el-button @click="handleRuleReset">重置</el-button>
            </div>
            <div class="page-toolbar-right">
              <el-button :icon="Refresh" :loading="loading" @click="loadRules">刷新</el-button>
              <el-button v-if="canManage" type="primary" :icon="Plus" @click="openRuleCreate">
                新建规则
              </el-button>
            </div>
          </div>

          <el-alert
            v-if="filterColumnsError"
            :title="`加载所选资产的列失败：${filterColumnsError}`"
            type="warning"
            :closable="false"
            show-icon
            class="load-alert"
          />

          <el-alert
            v-if="loadError"
            :title="loadError"
            type="error"
            :closable="false"
            show-icon
            class="load-alert"
          />

          <div class="status-strip">
            <el-tag size="small" effect="plain" type="info">
              Phase 7：规则可“立即运行”（系统执行身份、只读聚合 SQL），结果写入 gov_quality_result，
              运行记录见“检查批次”；不返回被检查数据值。
            </el-tag>
          </div>

          <el-table
            v-loading="loading"
            :data="items"
            row-key="id"
            empty-text="暂无质量规则"
          >
            <el-table-column type="index" label="#" width="60" :index="rowIndex" />
            <el-table-column label="规则名称" min-width="160" show-overflow-tooltip>
              <template #default="{ row }">
                <span>{{ row.name }}</span>
                <span class="muted-text"> #{{ row.id }}</span>
              </template>
            </el-table-column>
            <el-table-column label="资产" min-width="190" show-overflow-tooltip>
              <template #default="{ row }">
                <el-tooltip :content="row.assetId" placement="top">
                  <span>{{ assetDisplay(row.assetId) }}</span>
                </el-tooltip>
              </template>
            </el-table-column>
            <el-table-column label="列" min-width="140" show-overflow-tooltip>
              <template #default="{ row }">
                <span v-if="!row.columnId" class="muted-text">表级</span>
                <el-tooltip v-else :content="row.columnId" placement="top">
                  <span>{{ columnDisplay(row.columnId) }}</span>
                </el-tooltip>
              </template>
            </el-table-column>
            <el-table-column label="规则类型" width="150">
              <template #default="{ row }">
                <el-tag size="small" effect="plain" :type="qualityRuleTypeTag(row.ruleType)">
                  {{ qualityRuleTypeLabel(row.ruleType) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="参数（params）" min-width="170" show-overflow-tooltip>
              <template #default="{ row }">
                <span class="code-text">{{ jsonText(row.params) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="严重级别" width="100">
              <template #default="{ row }">
                <el-tag size="small" effect="plain" :type="qualitySeverityTag(row.severity)">
                  {{ row.severity }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="启用" width="80" align="center">
              <template #default="{ row }">
                <el-tag size="small" effect="plain" :type="row.enabled ? 'success' : 'info'">
                  {{ row.enabled ? '启用' : '停用' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="描述" min-width="160" show-overflow-tooltip>
              <template #default="{ row }">{{ row.description || '—' }}</template>
            </el-table-column>
            <el-table-column label="操作" width="300" fixed="right">
              <template #default="{ row }">
                <div class="row-actions">
                  <el-button
                    v-if="canRun"
                    link
                    type="primary"
                    :icon="VideoPlay"
                    :loading="runBusyKey === 'run-' + row.id"
                    :disabled="runBusyKey !== '' || row.enabled === false"
                    :title="row.enabled === false ? '规则已停用，启用后才能运行' : '立即创建一次质量检查运行'"
                    @click="handleRuleRun(row)"
                  >
                    立即运行
                  </el-button>
                  <el-button
                    v-if="canRead"
                    link
                    type="primary"
                    :icon="View"
                    @click="openRuleResults(row)"
                  >
                    查看结果
                  </el-button>
                  <el-button
                    v-if="canManage"
                    link
                    type="primary"
                    :icon="Edit"
                    @click="openRuleEdit(row)"
                  >
                    编辑
                  </el-button>
                  <el-button
                    v-if="canManage"
                    link
                    type="danger"
                    :icon="Delete"
                    @click="handleRuleDelete(row)"
                  >
                    删除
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
              @size-change="handleRuleSizeChange"
              @current-change="handleRuleCurrentChange"
            />
          </div>
        </el-tab-pane>

        <el-tab-pane label="检查结果" name="results">
          <div class="page-toolbar">
            <div class="page-toolbar-left">
              <el-select
                v-model="resultsRuleId"
                placeholder="全部规则"
                clearable
                filterable
                class="filter-select-wide"
                :loading="ruleOptionsLoading"
                @change="handleResultSearch"
              >
                <el-option
                  v-for="rule in ruleOptions"
                  :key="rule.id"
                  :label="`#${rule.id} ${rule.name}`"
                  :value="rule.id"
                />
              </el-select>
              <el-select
                v-model="resultsStatus"
                placeholder="全部状态"
                clearable
                class="filter-select"
                @change="handleResultSearch"
              >
                <el-option
                  v-for="option in QUALITY_RESULT_STATUS_OPTIONS"
                  :key="option.value"
                  :label="option.label"
                  :value="option.value"
                />
              </el-select>
              <el-button type="primary" :icon="Search" @click="handleResultSearch">查询</el-button>
              <el-button @click="handleResultReset">重置</el-button>
            </div>
            <div class="page-toolbar-right">
              <el-button :icon="Refresh" :loading="resultsLoading" @click="loadResults">
                刷新
              </el-button>
            </div>
          </div>

          <el-alert
            v-if="ruleOptionsError"
            :title="`加载规则选项失败：${ruleOptionsError}`"
            type="warning"
            :closable="false"
            show-icon
            class="load-alert"
          />

          <el-alert
            v-if="resultsError"
            :title="resultsError"
            type="error"
            :closable="false"
            show-icon
            class="load-alert"
          />

          <div class="status-strip">
            <el-tag size="small" effect="plain" type="info">
              结果表只读；在“质量规则”页点击“立即运行”后，结果会写入本列表并记录检查批次。
            </el-tag>
          </div>

          <el-table
            v-loading="resultsLoading"
            :data="results"
            row-key="id"
            empty-text="暂无检查结果（Phase 5/7 执行质量规则后写入）"
          >
            <el-table-column type="expand">
              <template #default="{ row }">
                <div class="result-detail">
                  <div class="result-detail-label">metrics</div>
                  <pre class="result-json">{{ jsonPrettyText(row.metrics) }}</pre>
                  <div class="result-detail-label">message</div>
                  <div class="result-message">{{ row.message || '—' }}</div>
                  <div class="result-detail-label">runId</div>
                  <div class="code-text">{{ row.runId }}</div>
                </div>
              </template>
            </el-table-column>
            <el-table-column type="index" label="#" width="60" :index="resultsRowIndex" />
            <el-table-column prop="id" label="结果 ID" width="90" />
            <el-table-column label="规则" min-width="180" show-overflow-tooltip>
              <template #default="{ row }">{{ ruleDisplay(row.ruleId) }}</template>
            </el-table-column>
            <el-table-column label="运行 ID" width="140">
              <template #default="{ row }">
                <el-tooltip :content="row.runId" placement="top">
                  <span class="code-text">{{ shortId(row.runId) }}</span>
                </el-tooltip>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="110">
              <template #default="{ row }">
                <el-tag size="small" effect="plain" :type="qualityResultStatusTag(row.status)">
                  {{ qualityResultStatusLabel(row.status) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="是否通过" width="100" align="center">
              <template #default="{ row }">
                <el-tag size="small" effect="plain" :type="row.passed ? 'success' : 'danger'">
                  {{ row.passed ? '通过' : '未通过' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="指标（metrics）" min-width="180" show-overflow-tooltip>
              <template #default="{ row }">
                <span class="code-text">{{ jsonText(row.metrics) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="消息" min-width="200" show-overflow-tooltip>
              <template #default="{ row }">{{ row.message || '—' }}</template>
            </el-table-column>
            <el-table-column label="检查时间" width="170">
              <template #default="{ row }">{{ formatDateTime(row.checkedAt) }}</template>
            </el-table-column>
          </el-table>

          <div class="page-pager">
            <el-pagination
              v-model:current-page="resultsPage"
              v-model:page-size="resultsSize"
              :total="resultsTotal"
              :page-sizes="[10, 20, 50]"
              background
              layout="total, sizes, prev, pager, next, jumper"
              @size-change="handleResultSizeChange"
              @current-change="handleResultCurrentChange"
            />
          </div>
        </el-tab-pane>

        <el-tab-pane label="检查批次" name="checks">
          <div class="page-toolbar">
            <div class="page-toolbar-left">
              <el-tag size="small" effect="plain" type="info">
                批次 runId 与调度运行 UUID 一致；排队/运行中的记录每 3 秒自动刷新
              </el-tag>
            </div>
            <div class="page-toolbar-right">
              <el-button :icon="Refresh" :loading="checksLoading" @click="loadCheckRuns()">
                刷新
              </el-button>
            </div>
          </div>

          <el-alert
            v-if="checksError"
            :title="checksError"
            type="error"
            :closable="false"
            show-icon
            class="load-alert"
          />

          <el-table
            v-loading="checksLoading"
            :data="checkRuns"
            row-key="runId"
            empty-text="暂无检查批次；在“质量规则”页点击“立即运行”触发一次检查"
          >
            <el-table-column label="运行 ID" width="130">
              <template #default="{ row }">
                <el-tooltip :content="row.runId" placement="top">
                  <span class="code-text">{{ shortId(row.runId) }}</span>
                </el-tooltip>
              </template>
            </el-table-column>
            <el-table-column label="调度任务" min-width="140" show-overflow-tooltip>
              <template #default="{ row }">
                <span class="code-text">{{ row.taskCode || '—' }}</span>
              </template>
            </el-table-column>
            <el-table-column label="资产" min-width="160" show-overflow-tooltip>
              <template #default="{ row }">
                <el-tooltip v-if="row.assetId" :content="row.assetId" placement="top">
                  <span>{{ assetDisplay(row.assetId) }}</span>
                </el-tooltip>
                <span v-else class="muted-text">按规则运行（—）</span>
              </template>
            </el-table-column>
            <el-table-column prop="ruleCount" label="规则数" width="80" align="right" />
            <el-table-column prop="passedCount" label="通过" width="70" align="right" />
            <el-table-column prop="failedCount" label="未通过" width="80" align="right" />
            <el-table-column prop="errorCount" label="错误" width="70" align="right" />
            <el-table-column label="状态" width="100">
              <template #default="{ row }">
                <el-tag size="small" effect="plain" :type="operationRunStatusTag(row.status)">
                  {{ operationRunStatusLabel(row.status) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="摘要" min-width="200" show-overflow-tooltip>
              <template #default="{ row }">{{ row.message || '—' }}</template>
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
              v-model:current-page="checkPage"
              v-model:page-size="checkSize"
              :total="checkTotal"
              :page-sizes="[10, 20, 50]"
              background
              layout="total, sizes, prev, pager, next, jumper"
              @size-change="handleCheckSizeChange"
              @current-change="handleCheckCurrentChange"
            />
          </div>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- 新建 / 编辑质量规则 -->
    <el-dialog
      v-model="ruleDialogVisible"
      :title="ruleIsEdit ? '编辑质量规则' : '新建质量规则'"
      width="760px"
      top="6vh"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <el-alert
        v-if="ruleDialogError"
        :title="ruleDialogError"
        type="error"
        :closable="false"
        show-icon
        class="load-alert"
      />
      <el-form
        ref="ruleFormRef"
        v-loading="ruleFormLoading"
        :model="ruleForm"
        :rules="ruleRules"
        label-position="top"
        class="rule-form"
        @submit.prevent
      >
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="目标资产" prop="assetId">
              <el-select
                v-if="canAssetRead"
                v-model="ruleForm.assetId"
                class="full-width"
                filterable
                allow-create
                default-first-option
                placeholder="选择资产，或输入资产 UUID 后回车"
                :loading="assetsLoading"
                @change="handleRuleAssetChange"
              >
                <el-option
                  v-for="asset in assets"
                  :key="asset.id"
                  :label="`${asset.name}（${asset.code}）`"
                  :value="asset.id"
                />
              </el-select>
              <el-input
                v-else
                v-model="ruleForm.assetId"
                placeholder="输入资产 UUID（无 governance:asset:read 权限）"
                autocomplete="off"
                @change="handleRuleAssetChange"
              />
              <div class="form-hint">规则必须挂在已有资产上。</div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="规则名称" prop="name">
              <el-input
                v-model="ruleForm.name"
                placeholder="如：订单号非空"
                maxlength="256"
                autocomplete="off"
              />
            </el-form-item>
          </el-col>
        </el-row>

        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="规则类型" prop="ruleType">
              <el-select
                v-model="ruleForm.ruleType"
                class="full-width"
                placeholder="请选择规则类型"
              >
                <el-option
                  v-for="option in QUALITY_RULE_TYPE_OPTIONS"
                  :key="option.value"
                  :label="option.label"
                  :value="option.value"
                />
              </el-select>
              <div class="form-hint">{{ ruleTypeHint(ruleForm.ruleType) }}</div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="严重级别" prop="severity">
              <el-select
                v-model="ruleForm.severity"
                class="full-width"
                placeholder="请选择严重级别"
              >
                <el-option
                  v-for="option in QUALITY_SEVERITY_OPTIONS"
                  :key="option.value"
                  :label="option.label"
                  :value="option.value"
                />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>

        <el-form-item label="目标列" prop="columnId">
          <template v-if="ruleForm.ruleType === 'ROW_COUNT'">
            <el-input
              model-value=""
              disabled
              placeholder="ROW_COUNT 是表级规则，columnId 必须为空"
            />
            <div class="form-hint">表级规则不绑定具体列。</div>
          </template>
          <template v-else>
            <el-select
              v-if="canAssetRead"
              v-model="ruleForm.columnId"
              class="full-width"
              filterable
              allow-create
              default-first-option
              :loading="ruleColumnsLoading"
              placeholder="选择所选资产的列，或输入列 UUID 后回车"
            >
              <el-option
                v-for="column in ruleColumns"
                :key="column.id"
                :label="`${column.name}${column.active === false ? '（失效）' : ''} · ${shortId(column.id)}`"
                :value="column.id"
              />
            </el-select>
            <el-input
              v-else
              v-model="ruleForm.columnId"
              placeholder="输入列 UUID（无 governance:asset:read 权限）"
              autocomplete="off"
            />
            <el-alert
              v-if="ruleColumnsError"
              :title="ruleColumnsError"
              type="warning"
              :closable="false"
              show-icon
              class="inline-alert"
            />
            <div class="form-hint">
              {{ ruleForm.columnId ? `列 ID：${ruleForm.columnId}` : '列必须属于所选资产；先选择资产可加载列列表。' }}
            </div>
          </template>
        </el-form-item>

        <el-form-item label="规则参数（params，JSON 对象）" prop="paramsText">
          <el-input
            v-model="ruleForm.paramsText"
            type="textarea"
            :rows="3"
            class="code-textarea"
            :placeholder="`JSON 对象，例如 ${ruleParamsExample(ruleForm.ruleType)}`"
            spellcheck="false"
          />
          <div class="form-hint">
            参数示例：<span class="code-text">{{ ruleParamsExample(ruleForm.ruleType) }}</span>
          </div>
        </el-form-item>

        <el-form-item label="描述">
          <el-input
            v-model="ruleForm.description"
            type="textarea"
            :rows="2"
            maxlength="1024"
            show-word-limit
            placeholder="可选，说明规则目的"
          />
        </el-form-item>

        <el-form-item label="启用">
          <el-switch v-model="ruleForm.enabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="ruleDialogVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="ruleSaving"
          :disabled="ruleFormLoading"
          @click="submitRuleForm"
        >
          {{ ruleIsEdit ? '保存' : '创建' }}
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

.filter-select {
  width: 150px;
}

.filter-select-wide {
  width: 230px;
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 2px;
}

.status-strip {
  margin-bottom: 10px;
}

.rule-form :deep(.el-form-item) {
  margin-bottom: 22px;
}

.inline-alert {
  margin-top: 6px;
}

.code-textarea :deep(textarea) {
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  font-size: 12px;
}

.result-detail {
  padding: 4px 12px 10px 48px;
}

.result-detail-label {
  margin: 8px 0 4px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  font-weight: 600;
}

.result-json {
  max-height: 220px;
  margin: 0;
  padding: 8px 10px;
  overflow: auto;
  border-radius: 6px;
  background-color: var(--el-fill-color-light);
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  font-size: 12px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-word;
}

.result-message {
  color: var(--el-text-color-regular);
  font-size: 13px;
  line-height: 1.7;
  white-space: pre-wrap;
  word-break: break-word;
}
</style>
