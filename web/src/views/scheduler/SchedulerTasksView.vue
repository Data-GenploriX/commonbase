<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import {
  ElMessage,
  ElMessageBox,
  type FormInstance,
  type FormRules,
} from 'element-plus'
import {
  Delete,
  Edit,
  Plus,
  Promotion,
  Refresh,
  RefreshRight,
  Search,
  Tickets,
  VideoPause,
} from '@element-plus/icons-vue'

import {
  createSchedulerTask,
  deleteSchedulerTask,
  getSchedulerTask,
  listSchedulerHandlers,
  listSchedulerRuns,
  listSchedulerRunLogs,
  listSchedulerTasks,
  pauseSchedulerTask,
  resumeSchedulerTask,
  triggerSchedulerTask,
  updateSchedulerTask,
  type SchedulerTaskCreatePayload,
  type SchedulerTaskUpdatePayload,
} from '@/api/scheduler'
import { HttpError } from '@/api/http'
import { useAuth } from '@/stores/auth'
import type {
  ConcurrencyPolicy,
  MisfirePolicy,
  SchedulerHandlerView,
  SchedulerTaskView,
  TaskRunLogView,
  TaskRunStatus,
  TaskRunView,
} from '@/types/api'
import { errorText, showErrorMessage } from '@/utils/feedback'
import { formatDateTime } from '@/utils/format'
import { createLatestRequest, runLatest } from '@/utils/latestRequest'

const auth = useAuth()

const canRead = computed(() => auth.hasPermission('scheduler:task:read'))
const canCreate = computed(() => auth.hasPermission('scheduler:task:create'))
const canUpdate = computed(() => auth.hasPermission('scheduler:task:update'))
const canDelete = computed(() => auth.hasPermission('scheduler:task:delete'))
const canPause = computed(() => auth.hasPermission('scheduler:task:pause'))
const canResume = computed(() => auth.hasPermission('scheduler:task:resume'))
const canTrigger = computed(() => auth.hasPermission('scheduler:task:trigger'))

/* ---------------- 任务列表 ---------------- */

const keyword = ref('')
const page = ref(1)
const size = ref(20)
const total = ref(0)
const items = ref<SchedulerTaskView[]>([])
const loading = ref(false)
const loadError = ref('')
const listRequest = createLatestRequest()

/** 当前正在执行的行级操作标识，避免同一时间重复提交。 */
const busyKey = ref('')

function rowIndex(index: number): number {
  return (page.value - 1) * size.value + index + 1
}

async function loadTasks(): Promise<void> {
  // 没有 scheduler:task:read 权限时不发起请求，由模板展示缺少权限说明。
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
        loadError.value = errorText(error, '加载调度任务失败')
      },
      onSettled: () => {
        loading.value = false
      },
    },
    () =>
      listSchedulerTasks({
        page: page.value,
        size: size.value,
        keyword: keyword.value.trim() || undefined,
      }),
  )
}

function handleSearch(): void {
  page.value = 1
  void loadTasks()
}

function handleReset(): void {
  keyword.value = ''
  page.value = 1
  void loadTasks()
}

function handleSizeChange(): void {
  page.value = 1
  void loadTasks()
}

function handleCurrentChange(): void {
  void loadTasks()
}

/** 用后端返回的最新任务定义刷新当前行与运行历史抽屉上下文。 */
function mergeTask(updated: SchedulerTaskView | null | undefined): void {
  if (!updated || typeof updated !== 'object' || typeof updated.id !== 'number') {
    return
  }
  const index = items.value.findIndex((item) => item.id === updated.id)
  if (index >= 0) {
    items.value[index] = { ...items.value[index], ...updated }
  }
  if (historyTask.value && historyTask.value.id === updated.id) {
    historyTask.value = { ...historyTask.value, ...updated }
  }
}

/* ---------------- 枚举展示 ---------------- */

const RUN_STATUS_OPTIONS: Array<{ value: TaskRunStatus; label: string }> = [
  { value: 'QUEUED', label: '排队中' },
  { value: 'RUNNING', label: '运行中' },
  { value: 'SUCCEEDED', label: '成功' },
  { value: 'FAILED', label: '失败' },
  { value: 'CANCELED', label: '已取消' },
]

function runStatusLabel(status: string): string {
  const matched = RUN_STATUS_OPTIONS.find((option) => option.value === status)
  return matched ? matched.label : status || '—'
}

function runStatusTag(
  status: string,
): 'success' | 'danger' | 'warning' | 'info' | 'primary' {
  if (status === 'SUCCEEDED') {
    return 'success'
  }
  if (status === 'FAILED') {
    return 'danger'
  }
  if (status === 'RUNNING') {
    return 'warning'
  }
  if (status === 'QUEUED') {
    return 'primary'
  }
  return 'info'
}

function triggerTypeLabel(triggerType: string): string {
  if (triggerType === 'CRON') {
    return '定时触发'
  }
  if (triggerType === 'MANUAL') {
    return '手动触发'
  }
  return triggerType || '—'
}

function logLevelTag(level: string): 'success' | 'danger' | 'warning' | 'info' | 'primary' {
  const normalized = String(level || 'INFO').toUpperCase()
  if (normalized === 'ERROR') {
    return 'danger'
  }
  if (normalized === 'WARN' || normalized === 'WARNING') {
    return 'warning'
  }
  if (normalized === 'DEBUG' || normalized === 'TRACE') {
    return 'info'
  }
  return 'primary'
}

/* ---------------- 契约字段归一化 ---------------- */

function normalizeParamsObject(raw: unknown): Record<string, unknown> {
  if (raw && typeof raw === 'object' && !Array.isArray(raw)) {
    return raw as Record<string, unknown>
  }
  if (typeof raw === 'string' && raw.trim()) {
    try {
      const parsed: unknown = JSON.parse(raw)
      if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
        return parsed as Record<string, unknown>
      }
    } catch {
      // 非 JSON 字符串按空对象处理
    }
  }
  return {}
}

function normalizeConcurrencyPolicy(raw: unknown): ConcurrencyPolicy {
  return raw === 'ALLOW' ? 'ALLOW' : 'DISALLOW'
}

function normalizeMisfirePolicy(raw: unknown): MisfirePolicy {
  return raw === 'FIRE_ONCE_NOW' ? 'FIRE_ONCE_NOW' : 'DO_NOTHING'
}

/** Phase 7：cron 为空/空白表示仅手动触发任务（manual-only，不注册 Quartz 定时器）。 */
function isManualOnly(cronExpression: string | null | undefined): boolean {
  return !cronExpression || !cronExpression.trim()
}

/** 把已有任务定义转成 PUT 请求体（不含 code），可附带覆盖字段。 */
function toUpdatePayload(
  task: SchedulerTaskView,
  overrides: Partial<SchedulerTaskUpdatePayload> = {},
): SchedulerTaskUpdatePayload {
  return {
    name: task.name,
    handlerType: task.handlerType,
    cronExpression: task.cronExpression ?? '',
    timezone: task.timezone || 'Asia/Shanghai',
    params: normalizeParamsObject(task.params),
    enabled: task.enabled !== false,
    timeoutSeconds: typeof task.timeoutSeconds === 'number' ? task.timeoutSeconds : null,
    retryMaxAttempts: typeof task.retryMaxAttempts === 'number' ? task.retryMaxAttempts : 1,
    retryBackoffSeconds:
      typeof task.retryBackoffSeconds === 'number' ? task.retryBackoffSeconds : 60,
    concurrencyPolicy: normalizeConcurrencyPolicy(task.concurrencyPolicy),
    misfirePolicy: normalizeMisfirePolicy(task.misfirePolicy),
    ...overrides,
  }
}

/* ---------------- Handler 下拉 ---------------- */

const handlers = ref<SchedulerHandlerView[]>([])
const handlersLoaded = ref(false)
const handlersLoading = ref(false)
const handlersError = ref('')

async function ensureHandlers(force = false): Promise<void> {
  if (!canRead.value) {
    return
  }
  if (handlersLoading.value) {
    return
  }
  if (handlersLoaded.value && !force) {
    return
  }
  handlersLoading.value = true
  handlersError.value = ''
  try {
    handlers.value = await listSchedulerHandlers()
    handlersLoaded.value = true
  } catch (error) {
    handlersError.value = errorText(error, '加载 Handler 列表失败')
  } finally {
    handlersLoading.value = false
  }
}

const handlerOptions = computed(() => {
  const options = handlers.value.map((handler) => ({
    value: handler.handlerType,
    label: handler.description
      ? `${handler.handlerType} · ${handler.description}`
      : handler.handlerType,
  }))
  // 编辑时若任务的 Handler 不在当前列表中（如 Handler 已下线），仍保留原值可见。
  if (form.handlerType && !options.some((option) => option.value === form.handlerType)) {
    options.unshift({ value: form.handlerType, label: form.handlerType })
  }
  return options
})

/* ---------------- 新建 / 编辑任务 ---------------- */

type FormMode = 'create' | 'edit'

const formVisible = ref(false)
const formMode = ref<FormMode>('create')
const editingId = ref<number | null>(null)
const formRef = ref<FormInstance>()
const saving = ref(false)
/** 编辑前正在通过详情接口获取最新任务定义。 */
const formLoading = ref(false)
/** 编辑详情请求序号：关闭/切换弹窗后丢弃过期响应。 */
let editDetailSeq = 0
const isEdit = computed(() => formMode.value === 'edit')

const TIMEZONE_OPTIONS = [
  'Asia/Shanghai',
  'UTC',
  'Asia/Tokyo',
  'Asia/Singapore',
  'Europe/London',
  'Europe/Berlin',
  'America/New_York',
  'America/Los_Angeles',
]

const form = reactive({
  code: '',
  name: '',
  handlerType: '',
  cronExpression: '',
  timezone: 'Asia/Shanghai',
  paramsText: '{}',
  enabled: true,
  timeoutSeconds: null as number | null,
  retryMaxAttempts: 1,
  retryBackoffSeconds: 60,
  concurrencyPolicy: 'DISALLOW' as string,
  misfirePolicy: 'DO_NOTHING' as string,
})

/** params 必须是 JSON 对象（非数组、非 null、非字符串/数字）。 */
function validateParamsJson(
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
      callback(
        new Error('params 必须为 JSON 对象（例如 {"message":"hello"}），不能是数组、字符串或 null'),
      )
      return
    }
    callback()
  } catch (error) {
    callback(
      new Error(`params 不是合法 JSON：${error instanceof Error ? error.message : '解析失败'}`),
    )
  }
}

const rules = computed<FormRules>(() => ({
  code: isEdit.value
    ? []
    : [
        { required: true, message: '请输入任务编码', trigger: 'blur' },
        { max: 128, message: '任务编码不超过 128 个字符', trigger: 'blur' },
      ],
  name: [
    { required: true, message: '请输入任务名称', trigger: 'blur' },
    { max: 128, message: '任务名称不超过 128 个字符', trigger: 'blur' },
  ],
  handlerType: [{ required: true, message: '请选择 Handler 类型', trigger: 'change' }],
  cronExpression: [
    { max: 128, message: 'Cron 表达式不超过 128 个字符', trigger: 'blur' },
  ],
  timezone: [
    { required: true, message: '请选择或输入 IANA 时区', trigger: 'change' },
    { max: 64, message: '时区不超过 64 个字符', trigger: 'change' },
  ],
  paramsText: [{ validator: validateParamsJson, trigger: 'blur' }],
}))

function paramsToText(raw: unknown): string {
  return JSON.stringify(normalizeParamsObject(raw), null, 2)
}

function resetFormToDefaults(): void {
  form.code = ''
  form.name = ''
  form.handlerType = ''
  form.cronExpression = ''
  form.timezone = 'Asia/Shanghai'
  form.paramsText = '{}'
  form.enabled = true
  form.timeoutSeconds = null
  form.retryMaxAttempts = 1
  form.retryBackoffSeconds = 60
  form.concurrencyPolicy = 'DISALLOW'
  form.misfirePolicy = 'DO_NOTHING'
}

function openCreate(): void {
  editDetailSeq += 1
  formLoading.value = false
  formMode.value = 'create'
  editingId.value = null
  resetFormToDefaults()
  formVisible.value = true
  if (canRead.value) {
    void ensureHandlers()
  }
  void nextTick(() => formRef.value?.clearValidate())
}

/** 用任务定义填充编辑表单。 */
function fillFormFromTask(task: SchedulerTaskView): void {
  form.code = task.code
  form.name = task.name
  form.handlerType = task.handlerType
  form.cronExpression = task.cronExpression ?? ''
  form.timezone = task.timezone || 'Asia/Shanghai'
  form.paramsText = paramsToText(task.params)
  form.enabled = task.enabled !== false
  form.timeoutSeconds = typeof task.timeoutSeconds === 'number' ? task.timeoutSeconds : null
  form.retryMaxAttempts = typeof task.retryMaxAttempts === 'number' ? task.retryMaxAttempts : 1
  form.retryBackoffSeconds =
    typeof task.retryBackoffSeconds === 'number' ? task.retryBackoffSeconds : 60
  form.concurrencyPolicy = normalizeConcurrencyPolicy(task.concurrencyPolicy)
  form.misfirePolicy = normalizeMisfirePolicy(task.misfirePolicy)
}

async function openEdit(rawRow: unknown): Promise<void> {
  const row = rawRow as SchedulerTaskView
  const seq = ++editDetailSeq
  formMode.value = 'edit'
  editingId.value = row.id
  resetFormToDefaults()
  // 先用列表值占位，随后以 GET /scheduler/tasks/{id} 的最新详情为准。
  form.code = row.code
  form.name = row.name
  formVisible.value = true
  formLoading.value = true
  if (canRead.value) {
    void ensureHandlers()
  }
  try {
    // 避免基于可能过期的列表快照编辑，从而在 PUT 时覆盖其他人的并发修改。
    const latest = await getSchedulerTask(row.id)
    if (seq !== editDetailSeq || formMode.value !== 'edit' || editingId.value !== row.id) {
      return
    }
    fillFormFromTask(latest)
    void nextTick(() => formRef.value?.clearValidate())
  } catch (error) {
    if (seq !== editDetailSeq) {
      return
    }
    showErrorMessage(error, '加载任务详情失败')
    formVisible.value = false
    await loadTasks()
  } finally {
    if (seq === editDetailSeq) {
      formLoading.value = false
    }
  }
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

  let params: Record<string, unknown>
  try {
    params = normalizeParamsObject(JSON.parse(form.paramsText.trim() || '{}'))
  } catch (error) {
    ElMessage.error(errorText(error, 'params JSON 解析失败'))
    return
  }

  saving.value = true
  try {
    const base: SchedulerTaskUpdatePayload = {
      name: form.name.trim(),
      handlerType: form.handlerType.trim(),
      cronExpression: form.cronExpression.trim(),
      timezone: form.timezone.trim(),
      params,
      enabled: form.enabled,
      timeoutSeconds: typeof form.timeoutSeconds === 'number' ? form.timeoutSeconds : null,
      retryMaxAttempts: typeof form.retryMaxAttempts === 'number' ? form.retryMaxAttempts : 1,
      retryBackoffSeconds:
        typeof form.retryBackoffSeconds === 'number' ? form.retryBackoffSeconds : 60,
      concurrencyPolicy: normalizeConcurrencyPolicy(form.concurrencyPolicy),
      misfirePolicy: normalizeMisfirePolicy(form.misfirePolicy),
    }
    if (formMode.value === 'create') {
      const payload: SchedulerTaskCreatePayload = { ...base, code: form.code.trim() }
      await createSchedulerTask(payload)
      ElMessage.success('任务已创建')
    } else if (editingId.value !== null) {
      // PUT 请求体不含 code（任务编码创建后不可修改）。
      await updateSchedulerTask(editingId.value, base)
      ElMessage.success('任务已更新')
    }
    formVisible.value = false
    await loadTasks()
  } catch (error) {
    showErrorMessage(error, '保存任务失败')
    // 409（如编码冲突/并发冲突）或 404（任务已被删除）时刷新列表，保证页面与后端一致。
    if (error instanceof HttpError && (error.status === 409 || error.status === 404)) {
      await loadTasks()
    }
  } finally {
    saving.value = false
  }
}

/* ---------------- 启停 / 暂停恢复 / 触发 / 删除 ---------------- */

async function handleToggleEnabled(
  rawRow: unknown,
  value: string | number | boolean,
): Promise<void> {
  const row = rawRow as SchedulerTaskView
  const nextEnabled = Boolean(value)
  if (nextEnabled === row.enabled || busyKey.value) {
    return
  }
  // 确认框弹出前先占用行级操作锁，避免确认期间重复点击/并发启停。
  busyKey.value = `toggle-${row.id}`
  try {
    if (!nextEnabled) {
      try {
        await ElMessageBox.confirm(
          `停用后「${row.name || row.code}」不再注册调度触发，已产生的运行历史保留；确认停用？`,
          '停用任务',
          { type: 'warning', confirmButtonText: '停用', cancelButtonText: '取消' },
        )
      } catch {
        return
      }
    }
    // 启停必须基于最新详情构造完整 PUT 请求，避免用列表快照覆盖并发编辑。
    const latest = await getSchedulerTask(row.id)
    if (latest.enabled === nextEnabled) {
      mergeTask(latest)
      ElMessage.info(nextEnabled ? '任务已是启用状态' : '任务已是停用状态')
      return
    }
    const updated = await updateSchedulerTask(
      row.id,
      toUpdatePayload(latest, { enabled: nextEnabled }),
    )
    mergeTask(updated)
    ElMessage.success(nextEnabled ? '任务已启用' : '任务已停用')
  } catch (error) {
    showErrorMessage(error, '更新任务状态失败')
    await loadTasks()
  } finally {
    busyKey.value = ''
  }
}

async function handlePause(rawRow: unknown): Promise<void> {
  const row = rawRow as SchedulerTaskView
  if (busyKey.value) {
    return
  }
  busyKey.value = `pause-${row.id}`
  try {
    const updated = await pauseSchedulerTask(row.id)
    mergeTask(updated)
    ElMessage.success('任务已暂停')
  } catch (error) {
    showErrorMessage(error, '暂停任务失败')
    await loadTasks()
  } finally {
    busyKey.value = ''
  }
}

async function handleResume(rawRow: unknown): Promise<void> {
  const row = rawRow as SchedulerTaskView
  if (busyKey.value) {
    return
  }
  busyKey.value = `resume-${row.id}`
  try {
    const updated = await resumeSchedulerTask(row.id)
    mergeTask(updated)
    ElMessage.success('任务已恢复')
  } catch (error) {
    showErrorMessage(error, '恢复任务失败')
    await loadTasks()
  } finally {
    busyKey.value = ''
  }
}

async function handleTrigger(rawRow: unknown): Promise<void> {
  const row = rawRow as SchedulerTaskView
  if (busyKey.value) {
    return
  }
  // 确认框前先占用行级操作锁，避免确认期间重复点击并发触发多次运行。
  busyKey.value = `trigger-${row.id}`
  try {
    try {
      await ElMessageBox.confirm(
        `将立即为「${row.name || row.code}」创建一次 MANUAL 运行；并发策略为 DISALLOW 且已有排队/运行中的运行时会返回冲突。确认触发？`,
        '立即触发',
        { type: 'info', confirmButtonText: '触发', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    const run = await triggerSchedulerTask(row.id)
    ElMessage.success(run?.runId ? `已触发，运行 ID：${run.runId}` : '已触发')
    if (historyVisible.value && historyTask.value?.id === row.id) {
      await loadRuns()
    }
  } catch (error) {
    showErrorMessage(error, '触发任务失败')
  } finally {
    busyKey.value = ''
  }
}

async function handleDelete(rawRow: unknown): Promise<void> {
  const row = rawRow as SchedulerTaskView
  if (busyKey.value) {
    return
  }
  // 确认框前先占用行级操作锁，避免确认期间重复点击并发删除。
  busyKey.value = `delete-${row.id}`
  try {
    try {
      await ElMessageBox.confirm(
        `删除后「${row.name || row.code}」的调度将被取消，运行历史保留；存在排队/运行中的运行时后端会拒绝删除。确认删除？`,
        '删除任务',
        { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    await deleteSchedulerTask(row.id)
    ElMessage.success('任务已删除')
    if (historyTask.value?.id === row.id) {
      historyVisible.value = false
      historyTask.value = null
    }
    if (items.value.length === 1 && page.value > 1) {
      page.value -= 1
    }
    await loadTasks()
  } catch (error) {
    showErrorMessage(error, '删除任务失败')
  } finally {
    busyKey.value = ''
  }
}

/* ---------------- 运行历史抽屉 ---------------- */

const historyVisible = ref(false)
const historyTask = ref<SchedulerTaskView | null>(null)
const historyTitle = computed(() =>
  historyTask.value
    ? `运行历史 · ${historyTask.value.name || historyTask.value.code}（${historyTask.value.code}）`
    : '运行历史',
)

const runStatus = ref<TaskRunStatus | ''>('')
const runPage = ref(1)
const runSize = ref(20)
const runTotal = ref(0)
const runs = ref<TaskRunView[]>([])
const runsLoading = ref(false)
const runsError = ref('')
let runRequestSeq = 0

async function loadRuns(): Promise<void> {
  const task = historyTask.value
  if (!task || !canRead.value) {
    return
  }
  const seq = ++runRequestSeq
  runsLoading.value = true
  runsError.value = ''
  try {
    const result = await listSchedulerRuns({
      taskCode: task.code,
      status: runStatus.value || undefined,
      page: runPage.value,
      size: runSize.value,
    })
    if (seq !== runRequestSeq || historyTask.value?.code !== task.code) {
      return
    }
    runs.value = Array.isArray(result.items) ? result.items : []
    runTotal.value = typeof result.total === 'number' ? result.total : runs.value.length
    if (typeof result.page === 'number' && result.page > 0) {
      runPage.value = result.page
    }
    if (typeof result.size === 'number' && result.size > 0) {
      runSize.value = result.size
    }
  } catch (error) {
    if (seq === runRequestSeq) {
      runsError.value = errorText(error, '加载运行历史失败')
    }
  } finally {
    if (seq === runRequestSeq) {
      runsLoading.value = false
    }
  }
}

function openHistory(rawRow: unknown): void {
  const row = rawRow as SchedulerTaskView
  historyTask.value = row
  runStatus.value = ''
  runPage.value = 1
  runSize.value = 20
  runs.value = []
  runTotal.value = 0
  runsError.value = ''
  historyVisible.value = true
  void loadRuns()
}

function handleRunSearch(): void {
  runPage.value = 1
  void loadRuns()
}

function handleRunReset(): void {
  runStatus.value = ''
  runPage.value = 1
  void loadRuns()
}

function handleRunSizeChange(): void {
  runPage.value = 1
  void loadRuns()
}

function handleRunPageChange(): void {
  void loadRuns()
}

/* ---------------- 运行日志对话框 ---------------- */

const logsVisible = ref(false)
const logRun = ref<TaskRunView | null>(null)
const logPage = ref(1)
const logSize = ref(50)
const logTotal = ref(0)
const logs = ref<TaskRunLogView[]>([])
const logsLoading = ref(false)
const logsError = ref('')
let logRequestSeq = 0

function logRowIndex(index: number): number {
  return (logPage.value - 1) * logSize.value + index + 1
}

async function loadLogs(): Promise<void> {
  const run = logRun.value
  if (!run || !canRead.value) {
    return
  }
  const seq = ++logRequestSeq
  logsLoading.value = true
  logsError.value = ''
  try {
    const result = await listSchedulerRunLogs(run.runId, {
      page: logPage.value,
      size: logSize.value,
    })
    if (seq !== logRequestSeq || logRun.value?.runId !== run.runId) {
      return
    }
    logs.value = Array.isArray(result.items) ? result.items : []
    logTotal.value = typeof result.total === 'number' ? result.total : logs.value.length
    if (typeof result.page === 'number' && result.page > 0) {
      logPage.value = result.page
    }
    if (typeof result.size === 'number' && result.size > 0) {
      logSize.value = result.size
    }
  } catch (error) {
    if (seq === logRequestSeq) {
      logsError.value = errorText(error, '加载运行日志失败')
    }
  } finally {
    if (seq === logRequestSeq) {
      logsLoading.value = false
    }
  }
}

function openRunLogs(rawRow: unknown): void {
  const run = rawRow as TaskRunView
  if (!run || !run.runId) {
    return
  }
  logRun.value = run
  logPage.value = 1
  logSize.value = 50
  logs.value = []
  logTotal.value = 0
  logsError.value = ''
  logsVisible.value = true
  void loadLogs()
}

function handleLogSizeChange(): void {
  logPage.value = 1
  void loadLogs()
}

function handleLogPageChange(): void {
  void loadLogs()
}

onMounted(() => {
  // 仅在有 scheduler:task:read 权限时加载任务与 Handler；无权限时页面展示说明。
  if (canRead.value) {
    void loadTasks()
    void ensureHandlers()
  }
})

// 刷新认证信息后若获得读取权限，自动加载页面数据。
watch(canRead, (allowed) => {
  if (allowed) {
    void loadTasks()
    void ensureHandlers()
  }
})
</script>

<template>
  <div class="page">
    <el-card shadow="never" class="page-card">
      <el-alert
        v-if="!canRead"
        title="缺少 scheduler:task:read 权限"
        type="warning"
        :closable="false"
        show-icon
      />
      <p v-if="!canRead" class="no-permission-hint">
        当前账号没有查看调度任务的权限，页面不会请求任务列表或 Handler 列表。请联系管理员分配
        scheduler:task:read 权限，然后刷新认证信息或重新进入本页。
      </p>

      <div v-if="canRead" class="page-toolbar">
        <div class="page-toolbar-left">
          <el-input
            v-model="keyword"
            placeholder="搜索任务编码或名称"
            clearable
            :prefix-icon="Search"
            class="page-search"
            @keyup.enter="handleSearch"
            @clear="handleSearch"
          />
          <el-button type="primary" :icon="Search" @click="handleSearch">查询</el-button>
          <el-button @click="handleReset">重置</el-button>
          <span class="muted-text">
            Cron 采用 Quartz 6/7 字段；Cron 为空表示“仅手动”任务（不注册定时触发器）；默认时区 Asia/Shanghai
          </span>
        </div>
        <div class="page-toolbar-right">
          <el-button :icon="Refresh" :loading="loading" @click="loadTasks">刷新</el-button>
          <el-button v-if="canCreate" type="primary" :icon="Plus" @click="openCreate">
            新建任务
          </el-button>
        </div>
      </div>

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
        empty-text="暂无调度任务"
      >
        <el-table-column type="index" label="#" width="60" :index="rowIndex" />
        <el-table-column label="任务编码" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="code-text">{{ row.code }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="name" label="名称" min-width="150" show-overflow-tooltip />
        <el-table-column label="Handler" min-width="140" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="code-text">{{ row.handlerType }}</span>
          </template>
        </el-table-column>
        <el-table-column label="Cron 表达式" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">
            <el-tag
              v-if="isManualOnly(row.cronExpression)"
              size="small"
              effect="plain"
              type="info"
              title="cron 为空：仅手动触发，不注册 Quartz 定时触发器"
            >
              仅手动
            </el-tag>
            <span v-else class="code-text">{{ row.cronExpression }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="timezone" label="时区" width="130" show-overflow-tooltip />
        <el-table-column label="启用" width="90" align="center">
          <template #default="{ row }">
            <el-switch
              v-if="canUpdate"
              :model-value="row.enabled"
              :loading="busyKey === 'toggle-' + row.id"
              :disabled="busyKey !== ''"
              @change="
                (value: string | number | boolean) => handleToggleEnabled(row, value)
              "
            />
            <el-tag v-else size="small" effect="plain" :type="row.enabled ? 'success' : 'info'">
              {{ row.enabled ? '启用' : '停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="暂停" width="90" align="center">
          <template #default="{ row }">
            <el-tag
              v-if="row.enabled && !isManualOnly(row.cronExpression)"
              size="small"
              effect="plain"
              :type="row.paused ? 'warning' : 'info'"
            >
              {{ row.paused ? '已暂停' : '未暂停' }}
            </el-tag>
            <span v-else class="muted-text">—</span>
          </template>
        </el-table-column>
        <el-table-column label="下次触发" width="170">
          <template #default="{ row }">
            <span :title="row.nextFireTime || ''">{{ formatDateTime(row.nextFireTime) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="400" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button v-if="canUpdate" link type="primary" :icon="Edit" @click="openEdit(row)">
                编辑
              </el-button>
              <el-button
                v-if="row.enabled && !row.paused && !isManualOnly(row.cronExpression) && canPause"
                link
                type="warning"
                :icon="VideoPause"
                :loading="busyKey === 'pause-' + row.id"
                :disabled="busyKey !== ''"
                @click="handlePause(row)"
              >
                暂停
              </el-button>
              <el-button
                v-if="row.enabled && row.paused && !isManualOnly(row.cronExpression) && canResume"
                link
                type="success"
                :icon="RefreshRight"
                :loading="busyKey === 'resume-' + row.id"
                :disabled="busyKey !== ''"
                @click="handleResume(row)"
              >
                恢复
              </el-button>
              <el-button
                v-if="canTrigger"
                link
                type="primary"
                :icon="Promotion"
                :loading="busyKey === 'trigger-' + row.id"
                :disabled="busyKey !== '' || !row.enabled"
                :title="row.enabled ? '立即创建一次手动运行' : '任务已停用，启用后才能触发'"
                @click="handleTrigger(row)"
              >
                立即触发
              </el-button>
              <el-button
                v-if="canRead"
                link
                type="primary"
                :icon="Tickets"
                @click="openHistory(row)"
              >
                运行历史
              </el-button>
              <el-button
                v-if="canDelete"
                link
                type="danger"
                :icon="Delete"
                :loading="busyKey === 'delete-' + row.id"
                :disabled="busyKey !== ''"
                @click="handleDelete(row)"
              >
                删除
              </el-button>
              <span
                v-if="
                  !canUpdate &&
                  !canPause &&
                  !canResume &&
                  !canTrigger &&
                  !canRead &&
                  !canDelete
                "
                class="muted-text"
              >
                —
              </span>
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

    <!-- 新建 / 编辑任务 -->
    <el-dialog
      v-model="formVisible"
      :title="isEdit ? '编辑调度任务' : '新建调度任务'"
      width="760px"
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
        class="task-form"
        @submit.prevent
      >
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="任务编码" prop="code">
              <el-input
                v-model="form.code"
                :disabled="isEdit"
                placeholder="唯一标识，如 demo.echo"
                maxlength="128"
                autocomplete="off"
              />
              <div class="form-hint">{{ isEdit ? '任务编码创建后不可修改' : '唯一标识，创建后不可修改' }}</div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="任务名称" prop="name">
              <el-input v-model="form.name" placeholder="如：回显示例任务" maxlength="128" />
            </el-form-item>
          </el-col>
        </el-row>

        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="Handler 类型" prop="handlerType">
              <el-select
                v-model="form.handlerType"
                class="full-width"
                filterable
                allow-create
                default-first-option
                placeholder="请选择或输入 Handler 类型"
                :loading="handlersLoading"
                @focus="ensureHandlers()"
              >
                <el-option
                  v-for="option in handlerOptions"
                  :key="option.value"
                  :label="option.label"
                  :value="option.value"
                />
              </el-select>
              <div v-if="!canRead" class="form-hint">
                缺少 scheduler:task:read 权限，无法加载 Handler 列表；可手动输入已注册的 Handler。
              </div>
              <div v-else-if="handlersError" class="form-hint error-text">
                {{ handlersError }}
                <el-button link type="primary" size="small" @click="ensureHandlers(true)">
                  重试
                </el-button>
              </div>
              <div v-else class="form-hint">
                {{
                  handlersLoaded
                    ? `来自 GET /api/v1/scheduler/handlers（${handlers.length} 个）`
                    : '正在加载 GET /api/v1/scheduler/handlers…'
                }}
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="时区" prop="timezone">
              <el-select
                v-model="form.timezone"
                class="full-width"
                filterable
                allow-create
                default-first-option
                placeholder="IANA 时区，如 Asia/Shanghai"
              >
                <el-option
                  v-for="zone in TIMEZONE_OPTIONS"
                  :key="zone"
                  :label="zone"
                  :value="zone"
                />
              </el-select>
              <div class="form-hint">IANA 时区 ID，默认 Asia/Shanghai</div>
            </el-form-item>
          </el-col>
        </el-row>

        <el-form-item label="Cron 表达式" prop="cronExpression">
          <el-input
            v-model="form.cronExpression"
            class="code-text"
            placeholder="留空表示仅手动触发；例如 0/30 * * * * ?（每 30 秒）"
            maxlength="128"
            autocomplete="off"
          />
          <div class="form-hint">
            留空表示“仅手动”任务（manual-only）：不注册 Quartz 定时触发器，只能通过“立即触发”或业务页面
            （采集/物化/质量）的 ManualTaskService 触发。定时任务示例：
            Quartz 6/7 字段：秒 分 时 日 月 周 [年]。示例：<span class="code-text">0/30 * * * * ?</span>（每
            30 秒）、<span class="code-text">0 0 2 * * ?</span>（每天 02:00）、<span class="code-text"
              >0 0 9 ? * MON-FRI</span
            >（工作日 09:00）。
          </div>
        </el-form-item>

        <el-row :gutter="16">
          <el-col :span="8">
            <el-form-item label="超时时间（秒）">
              <el-input-number
                v-model="form.timeoutSeconds"
                class="full-width"
                :min="1"
                :max="86400"
                :step="1"
                :precision="0"
                :value-on-clear="null"
                controls-position="right"
                placeholder="不限制"
              />
              <div class="form-hint">留空表示不限制超时</div>
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="重试最大次数">
              <el-input-number
                v-model="form.retryMaxAttempts"
                class="full-width"
                :min="1"
                :max="100"
                :step="1"
                :precision="0"
                controls-position="right"
              />
              <div class="form-hint">含首次执行，1 表示不重试</div>
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="重试间隔（秒）">
              <el-input-number
                v-model="form.retryBackoffSeconds"
                class="full-width"
                :min="0"
                :max="86400"
                :step="1"
                :precision="0"
                controls-position="right"
              />
              <div class="form-hint">失败后再次尝试的等待时间</div>
            </el-form-item>
          </el-col>
        </el-row>

        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="并发策略" prop="concurrencyPolicy">
              <el-radio-group v-model="form.concurrencyPolicy">
                <el-radio value="DISALLOW">DISALLOW（禁止并发）</el-radio>
                <el-radio value="ALLOW">ALLOW（允许并发）</el-radio>
              </el-radio-group>
              <div class="form-hint">默认 DISALLOW：同一任务存在排队/运行中的运行时拒绝触发</div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="Misfire 策略" prop="misfirePolicy">
              <el-radio-group v-model="form.misfirePolicy">
                <el-radio value="DO_NOTHING">DO_NOTHING（不补）</el-radio>
                <el-radio value="FIRE_ONCE_NOW">FIRE_ONCE_NOW（补一次）</el-radio>
              </el-radio-group>
              <div class="form-hint">默认 DO_NOTHING：错过的触发不补</div>
            </el-form-item>
          </el-col>
        </el-row>

        <el-form-item label="任务参数（JSON 对象）" prop="paramsText">
          <el-input
            v-model="form.paramsText"
            type="textarea"
            :rows="4"
            class="code-text"
            resize="vertical"
            placeholder='{"message": "hello"}'
          />
          <div class="form-hint">
            必须是 JSON 对象（不能是数组、字符串或 null），例如 {"message":"hello"}；默认 {}。
          </div>
        </el-form-item>

        <el-form-item label="启用状态">
          <el-switch v-model="form.enabled" active-text="启用" inactive-text="停用" />
          <div class="form-hint">
            停用后不再注册 Cron 调度（需通过更新任务保存）；已产生的运行历史保留
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="formVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="saving"
          :disabled="formLoading"
          @click="submitForm"
        >
          {{ isEdit ? '保存修改' : '创建任务' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 运行历史 -->
    <el-drawer v-model="historyVisible" :title="historyTitle" size="72%">
      <div class="history-toolbar">
        <div class="history-toolbar-left">
          <el-select
            v-model="runStatus"
            clearable
            placeholder="全部状态"
            class="status-select"
            @change="handleRunSearch"
          >
            <el-option
              v-for="option in RUN_STATUS_OPTIONS"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
          <el-button type="primary" :icon="Search" @click="handleRunSearch">查询</el-button>
          <el-button @click="handleRunReset">重置</el-button>
          <span class="muted-text">按创建时间倒序；点击运行行或「查看日志」加载日志</span>
        </div>
        <div class="history-toolbar-right">
          <el-button :icon="Refresh" :loading="runsLoading" @click="loadRuns">刷新</el-button>
        </div>
      </div>

      <el-alert
        v-if="runsError"
        :title="runsError"
        type="error"
        :closable="false"
        show-icon
        class="load-alert"
      />

      <el-table
        v-loading="runsLoading"
        :data="runs"
        row-key="id"
        class="runs-table"
        empty-text="暂无运行记录"
        @row-click="openRunLogs"
      >
        <el-table-column label="运行 ID" min-width="190" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="code-text">{{ row.runId }}</span>
          </template>
        </el-table-column>
        <el-table-column label="触发方式" width="96" align="center">
          <template #default="{ row }">{{ triggerTypeLabel(row.triggerType) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="90" align="center">
          <template #default="{ row }">
            <el-tag size="small" effect="plain" :type="runStatusTag(row.status)">
              {{ runStatusLabel(row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="尝试" width="70" align="center">
          <template #default="{ row }">{{ row.attempt }}</template>
        </el-table-column>
        <el-table-column label="计划触发时间" width="165">
          <template #default="{ row }">{{ formatDateTime(row.scheduledFireTime) }}</template>
        </el-table-column>
        <el-table-column label="开始时间" width="165">
          <template #default="{ row }">{{ formatDateTime(row.startedAt) }}</template>
        </el-table-column>
        <el-table-column label="结束时间" width="165">
          <template #default="{ row }">{{ formatDateTime(row.finishedAt) }}</template>
        </el-table-column>
        <el-table-column label="创建时间" width="165">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="错误摘要" min-width="180" show-overflow-tooltip>
          <template #default="{ row }">{{ row.errorMessage || '—' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="100" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click.stop="openRunLogs(row)">查看日志</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div class="page-pager">
        <el-pagination
          v-model:current-page="runPage"
          v-model:page-size="runSize"
          :total="runTotal"
          :page-sizes="[10, 20, 50]"
          background
          layout="total, sizes, prev, pager, next, jumper"
          @size-change="handleRunSizeChange"
          @current-change="handleRunPageChange"
        />
      </div>
    </el-drawer>

    <!-- 运行日志 -->
    <el-dialog
      v-model="logsVisible"
      title="运行日志"
      width="920px"
      top="6vh"
      append-to-body
    >
      <template v-if="logRun">
        <el-descriptions :column="2" border size="small" class="run-desc">
          <el-descriptions-item label="运行 ID" :span="2">
            <span class="code-text">{{ logRun.runId }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="任务编码">
            <span class="code-text">{{ logRun.taskCode }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag size="small" effect="plain" :type="runStatusTag(logRun.status)">
              {{ runStatusLabel(logRun.status) }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="触发方式">
            {{ triggerTypeLabel(logRun.triggerType) }}
          </el-descriptions-item>
          <el-descriptions-item label="尝试次数">{{ logRun.attempt }}</el-descriptions-item>
          <el-descriptions-item label="计划触发时间">
            {{ formatDateTime(logRun.scheduledFireTime) }}
          </el-descriptions-item>
          <el-descriptions-item label="创建时间">
            {{ formatDateTime(logRun.createdAt) }}
          </el-descriptions-item>
          <el-descriptions-item label="开始时间">
            {{ formatDateTime(logRun.startedAt) }}
          </el-descriptions-item>
          <el-descriptions-item label="结束时间">
            {{ formatDateTime(logRun.finishedAt) }}
          </el-descriptions-item>
          <el-descriptions-item label="幂等键" :span="2">
            <span class="code-text">{{ logRun.idempotencyKey || '—' }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <el-alert
          v-if="logRun.errorMessage"
          :title="logRun.errorMessage"
          type="error"
          :closable="false"
          show-icon
          class="run-error"
        />

        <div class="log-toolbar">
          <span class="muted-text">日志按 ID 升序分页，每页最多 {{ logSize }} 条</span>
          <el-button :icon="Refresh" :loading="logsLoading" @click="loadLogs">刷新日志</el-button>
        </div>

        <el-alert
          v-if="logsError"
          :title="logsError"
          type="error"
          :closable="false"
          show-icon
          class="load-alert"
        />

        <el-table
          v-loading="logsLoading"
          :data="logs"
          row-key="id"
          empty-text="该运行暂无日志"
          max-height="340"
        >
          <el-table-column type="index" label="#" width="60" :index="logRowIndex" />
          <el-table-column label="时间" width="170">
            <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column label="级别" width="84" align="center">
            <template #default="{ row }">
              <el-tag size="small" effect="plain" :type="logLevelTag(row.level)">
                {{ String(row.level || '').toUpperCase() || 'INFO' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="尝试" width="70" align="center">
            <template #default="{ row }">{{ row.attempt }}</template>
          </el-table-column>
          <el-table-column label="消息" min-width="320">
            <template #default="{ row }">
              <span class="log-message">{{ row.message }}</span>
            </template>
          </el-table-column>
        </el-table>

        <div class="page-pager">
          <el-pagination
            v-model:current-page="logPage"
            v-model:page-size="logSize"
            :total="logTotal"
            :page-sizes="[20, 50, 100]"
            background
            layout="total, sizes, prev, pager, next, jumper"
            @size-change="handleLogSizeChange"
            @current-change="handleLogPageChange"
          />
        </div>
      </template>
      <template #footer>
        <el-button @click="logsVisible = false">关闭</el-button>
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

.row-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 2px;
}

.form-hint {
  width: 100%;
}

.task-form :deep(.el-form-item) {
  margin-bottom: 22px;
}

.task-form :deep(.el-input-number) {
  width: 100%;
}

.history-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 12px;
}

.history-toolbar-left,
.history-toolbar-right {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.status-select {
  width: 160px;
}

.runs-table :deep(.el-table__row) {
  cursor: pointer;
}

.run-desc {
  margin-bottom: 12px;
}

.run-error {
  margin-bottom: 12px;
}

.log-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin: 4px 0 10px;
}

.log-message {
  white-space: pre-wrap;
  word-break: break-word;
}
</style>
