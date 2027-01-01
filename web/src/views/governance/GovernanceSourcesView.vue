<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import {
  Connection,
  Delete,
  Edit,
  Plus,
  Refresh,
  Search,
  Tickets,
  Upload,
} from '@element-plus/icons-vue'

import {
  createDataSource,
  deleteDataSource,
  getDataSource,
  listDataSourceSchemas,
  listDataSources,
  listDataSourceSyncRuns,
  listSourceTypes,
  syncDataSource,
  testDataSource,
  updateDataSource,
} from '@/api/governance'
import { HttpError } from '@/api/http'
import { useAuth } from '@/stores/auth'
import type {
  DataSourceCreatePayload,
  DataSourceUpdatePayload,
  DataSourceView,
  MetadataSyncRunView,
  SourceTypeView,
} from '@/types/governance'
import { errorText, showErrorMessage } from '@/utils/feedback'
import { formatDateTime } from '@/utils/format'
import { createLatestRequest, runLatest } from '@/utils/latestRequest'
import {
  SOURCE_TYPE_FALLBACK_OPTIONS,
  normalizeStringArray,
  syncStatusLabel,
  syncStatusTag,
  type OptionItem,
} from '@/utils/governance'

const auth = useAuth()

const canRead = computed(() => auth.hasPermission('governance:source:read'))
const canCreate = computed(() => auth.hasPermission('governance:source:create'))
const canUpdate = computed(() => auth.hasPermission('governance:source:update'))
const canDelete = computed(() => auth.hasPermission('governance:source:delete'))
const canTest = computed(() => auth.hasPermission('governance:source:test'))
const canSync = computed(() => auth.hasPermission('governance:source:sync'))

/* ---------------- 源类型下拉 ---------------- */

const sourceTypes = ref<SourceTypeView[]>([])
const sourceTypeError = ref('')

async function loadSourceTypes(): Promise<void> {
  if (!canRead.value) {
    return
  }
  try {
    sourceTypes.value = await listSourceTypes()
    sourceTypeError.value = ''
  } catch (error) {
    sourceTypeError.value = errorText(error, '加载数据源类型失败')
  }
}

const sourceTypeOptions = computed<OptionItem[]>(() => {
  const list = sourceTypes.value
    .filter((item) => item && typeof item.sourceType === 'string' && item.sourceType.length > 0)
    .map((item) => ({
      value: item.sourceType,
      label: item.label || item.sourceType,
    }))
  return list.length > 0 ? list : SOURCE_TYPE_FALLBACK_OPTIONS
})

function sourceTypeLabel(value: string | null | undefined): string {
  if (!value) {
    return '—'
  }
  return sourceTypeOptions.value.find((item) => item.value === value)?.label ?? value
}

/* ---------------- 数据源列表 ---------------- */

const keyword = ref('')
const sourceTypeFilter = ref('')
const enabledFilter = ref('')
const page = ref(1)
const size = ref(20)
const total = ref(0)
const items = ref<DataSourceView[]>([])
const loading = ref(false)
const loadError = ref('')
const listRequest = createLatestRequest()

/** 当前行级操作的标识，避免同一时间重复提交；测试连接可与其他行操作并行。 */
const busyKey = ref('')
const testingId = ref<number | null>(null)

function rowIndex(index: number): number {
  return (page.value - 1) * size.value + index + 1
}

async function loadDataSources(): Promise<void> {
  // 没有 governance:source:read 权限时不发起请求，由模板展示缺少权限说明。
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
        loadError.value = errorText(error, '加载数据源失败')
      },
      onSettled: () => {
        loading.value = false
      },
    },
    () =>
      listDataSources({
        page: page.value,
        size: size.value,
        keyword: keyword.value.trim() || undefined,
        sourceType: sourceTypeFilter.value || undefined,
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
  void loadDataSources()
}

function handleReset(): void {
  keyword.value = ''
  sourceTypeFilter.value = ''
  enabledFilter.value = ''
  page.value = 1
  void loadDataSources()
}

function handleSizeChange(): void {
  page.value = 1
  void loadDataSources()
}

function handleCurrentChange(): void {
  void loadDataSources()
}

function mergeDataSource(updated: DataSourceView | null | undefined): void {
  if (!updated || typeof updated !== 'object' || typeof updated.id !== 'number') {
    return
  }
  const index = items.value.findIndex((item) => item.id === updated.id)
  if (index >= 0) {
    items.value[index] = { ...items.value[index], ...updated }
  }
}

/* ---------------- 新建 / 编辑 ---------------- */

type FormMode = 'create' | 'edit'

const formVisible = ref(false)
const formMode = ref<FormMode>('create')
const editingId = ref<number | null>(null)
const formRef = ref<FormInstance>()
const formLoading = ref(false)
const saving = ref(false)
const isEdit = computed(() => formMode.value === 'edit')
/** 编辑详情请求序号：关闭/切换弹窗后丢弃过期响应。 */
let editSeq = 0

const form = reactive({
  code: '',
  name: '',
  sourceType: '',
  jdbcUrl: '',
  username: '',
  password: '',
  description: '',
  enabled: true,
})

function validateJdbcUrl(
  _rule: unknown,
  value: unknown,
  callback: (error?: string | Error) => void,
): void {
  const text = typeof value === 'string' ? value.trim() : ''
  if (text && !/^jdbc:(postgresql|mysql):\/\//i.test(text)) {
    callback(new Error('仅支持 jdbc:postgresql:// 或 jdbc:mysql:// 开头的连接地址'))
    return
  }
  callback()
}

function validatePassword(
  _rule: unknown,
  value: unknown,
  callback: (error?: string | Error) => void,
): void {
  const text = typeof value === 'string' ? value : ''
  if (!isEdit.value && !text) {
    callback(new Error('请输入连接密码'))
    return
  }
  callback()
}

const rules = computed<FormRules>(() => ({
  code: isEdit.value
    ? []
    : [
        { required: true, message: '请输入数据源编码', trigger: 'blur' },
        { max: 128, message: '数据源编码不超过 128 个字符', trigger: 'blur' },
        {
          pattern: /^[A-Za-z0-9][A-Za-z0-9._-]*$/,
          message: '编码仅支持字母、数字、点、下划线和连字符，且以字母或数字开头',
          trigger: 'blur',
        },
      ],
  name: [
    { required: true, message: '请输入数据源名称', trigger: 'blur' },
    { max: 128, message: '数据源名称不超过 128 个字符', trigger: 'blur' },
  ],
  sourceType: [{ required: true, message: '请选择数据源类型', trigger: 'change' }],
  jdbcUrl: [
    { required: true, message: '请输入 JDBC 连接地址', trigger: 'blur' },
    { max: 1024, message: 'JDBC 连接地址不超过 1024 个字符', trigger: 'blur' },
    { validator: validateJdbcUrl, trigger: 'blur' },
  ],
  username: [
    { required: true, message: '请输入连接用户名', trigger: 'blur' },
    { max: 255, message: '连接用户名不超过 255 个字符', trigger: 'blur' },
  ],
  password: [{ validator: validatePassword, trigger: 'blur' }],
}))

function resetFormToDefaults(): void {
  form.code = ''
  form.name = ''
  form.sourceType = sourceTypeOptions.value[0]?.value ?? 'POSTGRESQL'
  form.jdbcUrl = ''
  form.username = ''
  form.password = ''
  form.description = ''
  form.enabled = true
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

function fillFormFromSource(source: DataSourceView): void {
  form.code = source.code
  form.name = source.name
  form.sourceType = source.sourceType
  form.jdbcUrl = source.jdbcUrl
  form.username = source.username
  // 密码永不回显；编辑时留空表示不修改。
  form.password = ''
  form.description = source.description ?? ''
  form.enabled = source.enabled !== false
}

async function openEdit(rawRow: unknown): Promise<void> {
  const row = rawRow as DataSourceView
  const seq = ++editSeq
  formMode.value = 'edit'
  editingId.value = row.id
  resetFormToDefaults()
  form.code = row.code
  form.name = row.name
  form.sourceType = row.sourceType
  form.jdbcUrl = row.jdbcUrl
  form.username = row.username
  form.description = row.description ?? ''
  form.enabled = row.enabled !== false
  formVisible.value = true
  formLoading.value = true
  try {
    // 用最新详情回填，避免用列表快照覆盖并发修改。
    const latest = await getDataSource(row.id)
    if (seq !== editSeq || formMode.value !== 'edit' || editingId.value !== row.id) {
      return
    }
    fillFormFromSource(latest)
    void nextTick(() => formRef.value?.clearValidate())
  } catch (error) {
    if (seq !== editSeq) {
      return
    }
    showErrorMessage(error, '加载数据源详情失败')
    formVisible.value = false
    await loadDataSources()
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
  const valid = await instance.validate().catch(() => false)
  if (!valid) {
    return
  }
  const description = form.description.trim()
  saving.value = true
  try {
    if (formMode.value === 'create') {
      const payload: DataSourceCreatePayload = {
        code: form.code.trim(),
        name: form.name.trim(),
        sourceType: form.sourceType,
        jdbcUrl: form.jdbcUrl.trim(),
        username: form.username.trim(),
        password: form.password,
        description,
        enabled: form.enabled,
      }
      await createDataSource(payload)
      ElMessage.success('数据源已创建')
    } else if (editingId.value !== null) {
      const payload: DataSourceUpdatePayload = {
        name: form.name.trim(),
        jdbcUrl: form.jdbcUrl.trim(),
        username: form.username.trim(),
        description,
        enabled: form.enabled,
      }
      // 密码留空表示不修改：不传 password 字段。
      if (form.password) {
        payload.password = form.password
      }
      await updateDataSource(editingId.value, payload)
      ElMessage.success('数据源已更新')
    }
    formVisible.value = false
    await loadDataSources()
  } catch (error) {
    showErrorMessage(error, '保存数据源失败')
    if (error instanceof HttpError && (error.status === 409 || error.status === 404)) {
      await loadDataSources()
    }
  } finally {
    saving.value = false
  }
}

/* ---------------- 启停 / 删除 / 测试连接 ---------------- */

async function handleToggleEnabled(
  rawRow: unknown,
  value: string | number | boolean,
): Promise<void> {
  const row = rawRow as DataSourceView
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
          `停用后「${row.name || row.code}」将不能用于元数据同步，已有资产保留；确认停用？`,
          '停用数据源',
          { type: 'warning', confirmButtonText: '停用', cancelButtonText: '取消' },
        )
      } catch {
        return
      }
    }
    const latest = await getDataSource(row.id)
    if (latest.enabled === nextEnabled) {
      mergeDataSource(latest)
      ElMessage.info(nextEnabled ? '数据源已是启用状态' : '数据源已是停用状态')
      return
    }
    const updated = await updateDataSource(row.id, {
      name: latest.name,
      jdbcUrl: latest.jdbcUrl,
      username: latest.username,
      description: latest.description ?? '',
      enabled: nextEnabled,
    })
    mergeDataSource(updated)
    ElMessage.success(nextEnabled ? '数据源已启用' : '数据源已停用')
  } catch (error) {
    showErrorMessage(error, '更新数据源状态失败')
    await loadDataSources()
  } finally {
    busyKey.value = ''
  }
}

async function handleDelete(rawRow: unknown): Promise<void> {
  const row = rawRow as DataSourceView
  if (busyKey.value) {
    return
  }
  // 确认框前先占用行级操作锁，避免确认期间重复点击并发删除。
  busyKey.value = `delete-${row.id}`
  try {
    try {
      await ElMessageBox.confirm(
        `删除数据源「${row.name || row.code}」后不可恢复；若仍被资产或宽表目标引用将被拒绝。确认删除？`,
        '删除数据源',
        { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    await deleteDataSource(row.id)
    ElMessage.success('数据源已删除')
    if (items.value.length === 1 && page.value > 1) {
      page.value -= 1
    }
    await loadDataSources()
  } catch (error) {
    showErrorMessage(error, '删除数据源失败')
    if (error instanceof HttpError && (error.status === 409 || error.status === 404)) {
      await loadDataSources()
    }
  } finally {
    busyKey.value = ''
  }
}

async function handleTest(rawRow: unknown): Promise<void> {
  const row = rawRow as DataSourceView
  if (testingId.value !== null) {
    return
  }
  testingId.value = row.id
  try {
    const result = await testDataSource(row.id)
    if (result && result.success) {
      const latency =
        typeof result.latencyMs === 'number' ? `（耗时 ${result.latencyMs} ms）` : ''
      ElMessage.success(`连接成功${latency}${result.message ? `：${result.message}` : ''}`)
    } else {
      ElMessage.error(`连接失败：${result?.message || '后端未返回失败原因'}`)
    }
  } catch (error) {
    showErrorMessage(error, '测试连接失败')
  } finally {
    testingId.value = null
  }
}

/* ---------------- 选择 schema 并同步 ---------------- */

const syncVisible = ref(false)
const syncSource = ref<DataSourceView | null>(null)
const syncSchemas = ref<string[]>([])
const syncSchemasLoading = ref(false)
const syncSchemasError = ref('')
const syncSchemasLoaded = ref(false)
const syncSelected = ref<string[]>([])
const syncSubmitting = ref(false)
const schemaRequest = createLatestRequest()

async function openSync(rawRow: unknown): Promise<void> {
  const row = rawRow as DataSourceView
  const token = schemaRequest.begin()
  syncSource.value = row
  syncSchemas.value = []
  syncSelected.value = []
  syncSchemasError.value = ''
  syncSchemasLoaded.value = false
  syncSchemasLoading.value = false
  syncVisible.value = true
  if (!canRead.value) {
    return
  }
  syncSchemasLoading.value = true
  try {
    const schemas = await listDataSourceSchemas(row.id)
    if (!schemaRequest.isCurrent(token)) {
      return
    }
    syncSchemas.value = schemas
    syncSchemasLoaded.value = true
  } catch (error) {
    if (!schemaRequest.isCurrent(token)) {
      return
    }
    syncSchemasError.value = errorText(error, '加载 schema 列表失败')
  } finally {
    if (schemaRequest.isCurrent(token)) {
      syncSchemasLoading.value = false
    }
  }
}

async function reloadSyncSchemas(): Promise<void> {
  const source = syncSource.value
  if (!source) {
    return
  }
  const token = schemaRequest.begin()
  syncSchemasLoading.value = true
  syncSchemasError.value = ''
  try {
    const schemas = await listDataSourceSchemas(source.id)
    if (!schemaRequest.isCurrent(token)) {
      return
    }
    syncSchemas.value = schemas
    syncSchemasLoaded.value = true
  } catch (error) {
    if (!schemaRequest.isCurrent(token)) {
      return
    }
    syncSchemasError.value = errorText(error, '加载 schema 列表失败')
  } finally {
    if (schemaRequest.isCurrent(token)) {
      syncSchemasLoading.value = false
    }
  }
}

async function submitSync(): Promise<void> {
  const source = syncSource.value
  if (!source || syncSubmitting.value) {
    return
  }
  if (!source.enabled) {
    ElMessage.warning('数据源已停用，启用后才能同步元数据')
    return
  }
  syncSubmitting.value = true
  try {
    const run = await syncDataSource(
      source.id,
      syncSelected.value.length > 0 ? [...syncSelected.value] : undefined,
    )
    const status = run?.status ?? ''
    if (status === 'FAILED') {
      ElMessage.error(`同步失败：${run?.errorMessage || '后端未返回失败原因'}`)
    } else if (status === 'RUNNING') {
      ElMessage.success('同步已提交，正在运行；请稍后在同步历史查看结果')
    } else {
      ElMessage.success(
        `同步完成：表 ${run?.tableCount ?? 0} 个，列 ${run?.columnCount ?? 0} 个`,
      )
    }
    syncVisible.value = false
    await loadDataSources()
  } catch (error) {
    showErrorMessage(error, '同步元数据失败')
    if (error instanceof HttpError && error.status === 409) {
      await loadDataSources()
    }
  } finally {
    syncSubmitting.value = false
  }
}

/* ---------------- 同步历史 ---------------- */

const historyVisible = ref(false)
const historySource = ref<DataSourceView | null>(null)
const historyItems = ref<MetadataSyncRunView[]>([])
const historyPage = ref(1)
const historySize = ref(10)
const historyTotal = ref(0)
const historyLoading = ref(false)
const historyError = ref('')
const historyRequest = createLatestRequest()

async function loadSyncRuns(): Promise<void> {
  const source = historySource.value
  if (!source || !canRead.value) {
    return
  }
  await runLatest(
    historyRequest,
    {
      onStart: () => {
        historyLoading.value = true
        historyError.value = ''
      },
      onSuccess: (result) => {
        if (historySource.value?.id !== source.id) {
          return
        }
        historyItems.value = Array.isArray(result.items) ? result.items : []
        historyTotal.value =
          typeof result.total === 'number' ? result.total : historyItems.value.length
      },
      onError: (error) => {
        historyError.value = errorText(error, '加载同步历史失败')
      },
      onSettled: () => {
        historyLoading.value = false
      },
    },
    () =>
      listDataSourceSyncRuns(source.id, {
        page: historyPage.value,
        size: historySize.value,
      }),
  )
}

function openHistory(rawRow: unknown): void {
  const row = rawRow as DataSourceView
  historySource.value = row
  historyItems.value = []
  historyPage.value = 1
  historyTotal.value = 0
  historyVisible.value = true
  void loadSyncRuns()
}

function handleHistorySizeChange(): void {
  historyPage.value = 1
  void loadSyncRuns()
}

function handleHistoryCurrentChange(): void {
  void loadSyncRuns()
}

function runRequestedSchemas(run: unknown): string[] {
  const record = run as { requestedSchemas?: unknown } | null
  return normalizeStringArray(record?.requestedSchemas)
}

onMounted(() => {
  if (canRead.value) {
    void loadSourceTypes()
    void loadDataSources()
  }
})

// 刷新认证信息后若获得读取权限，自动加载数据源类型与列表。
watch(canRead, (allowed) => {
  if (allowed) {
    void loadSourceTypes()
    void loadDataSources()
  }
})
</script>

<template>
  <div class="page">
    <el-card shadow="never" class="page-card">
      <el-alert
        v-if="!canRead"
        title="缺少 governance:source:read 权限"
        type="warning"
        :closable="false"
        show-icon
      />
      <p v-if="!canRead" class="no-permission-hint">
        当前账号没有查看数据源的权限，页面不会请求数据源列表或源类型列表。请联系管理员分配
        governance:source:read 权限，然后刷新认证信息或重新进入本页。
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
            v-model="sourceTypeFilter"
            placeholder="全部类型"
            clearable
            class="filter-select"
            @change="handleSearch"
          >
            <el-option
              v-for="option in sourceTypeOptions"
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
        </div>
        <div class="page-toolbar-right">
          <el-button :icon="Refresh" :loading="loading" @click="loadDataSources">刷新</el-button>
          <el-button v-if="canCreate" type="primary" :icon="Plus" @click="openCreate">
            新建数据源
          </el-button>
        </div>
      </div>

      <el-alert
        v-if="canRead && sourceTypeError"
        :title="`加载源类型失败，已使用内置 PostgreSQL / MySQL 选项：${sourceTypeError}`"
        type="warning"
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
        empty-text="暂无数据源"
      >
        <el-table-column type="index" label="#" width="60" :index="rowIndex" />
        <el-table-column label="编码" min-width="140" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="code-text">{{ row.code }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="name" label="名称" min-width="150" show-overflow-tooltip />
        <el-table-column label="类型" width="120">
          <template #default="{ row }">
            <el-tag size="small" effect="plain">{{ sourceTypeLabel(row.sourceType) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="JDBC 地址" min-width="220" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="code-text">{{ row.jdbcUrl }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="username" label="用户名" width="120" show-overflow-tooltip />
        <el-table-column label="密码" width="90" align="center">
          <template #default="{ row }">
            <el-tag v-if="row.hasPassword" size="small" effect="plain" type="success">
              已保存
            </el-tag>
            <span v-else class="muted-text">未设置</span>
          </template>
        </el-table-column>
        <el-table-column label="启用" width="90" align="center">
          <template #default="{ row }">
            <el-switch
              v-if="canUpdate"
              :model-value="row.enabled"
              :loading="busyKey === 'toggle-' + row.id"
              :disabled="busyKey !== ''"
              @change="(value: string | number | boolean) => handleToggleEnabled(row, value)"
            />
            <el-tag v-else size="small" effect="plain" :type="row.enabled ? 'success' : 'info'">
              {{ row.enabled ? '启用' : '停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="最近同步" width="190">
          <template #default="{ row }">
            <div v-if="row.lastSyncStatus || row.lastSyncAt" class="sync-cell">
              <el-tag
                v-if="row.lastSyncStatus"
                size="small"
                effect="plain"
                :type="syncStatusTag(row.lastSyncStatus)"
              >
                {{ syncStatusLabel(row.lastSyncStatus) }}
              </el-tag>
              <span class="muted-text">{{ formatDateTime(row.lastSyncAt) }}</span>
              <el-tooltip
                v-if="row.lastSyncMessage"
                :content="row.lastSyncMessage"
                placement="top"
              >
                <span class="muted-text sync-message">{{ row.lastSyncMessage }}</span>
              </el-tooltip>
            </div>
            <span v-else class="muted-text">—</span>
          </template>
        </el-table-column>
        <el-table-column label="描述" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">
            <span>{{ row.description || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="400" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button v-if="canUpdate" link type="primary" :icon="Edit" @click="openEdit(row)">
                编辑
              </el-button>
              <el-button
                v-if="canTest"
                link
                type="primary"
                :icon="Connection"
                :loading="testingId === row.id"
                :disabled="testingId !== null && testingId !== row.id"
                @click="handleTest(row)"
              >
                测试连接
              </el-button>
              <el-button
                v-if="canSync"
                link
                type="primary"
                :icon="Upload"
                :disabled="!row.enabled || busyKey !== ''"
                :title="row.enabled ? '选择 schema 并同步元数据' : '数据源已停用，启用后才能同步'"
                @click="openSync(row)"
              >
                同步
              </el-button>
              <el-button
                v-if="canRead"
                link
                type="primary"
                :icon="Tickets"
                @click="openHistory(row)"
              >
                同步历史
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
                v-if="!canUpdate && !canTest && !canSync && !canDelete"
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

    <!-- 新建 / 编辑数据源 -->
    <el-dialog
      v-model="formVisible"
      :title="isEdit ? '编辑数据源' : '新建数据源'"
      width="720px"
      top="6vh"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <el-form
        ref="formRef"
        v-loading="formLoading"
        :model="form"
        :rules="rules"
        label-position="top"
        class="source-form"
        @submit.prevent
      >
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="编码" prop="code">
              <el-input
                v-model="form.code"
                :disabled="isEdit"
                placeholder="唯一标识，如 demo-pg"
                maxlength="128"
                autocomplete="off"
              />
              <div class="form-hint">
                {{ isEdit ? '编码创建后不可修改' : '唯一标识，创建后不可修改' }}
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="名称" prop="name">
              <el-input v-model="form.name" placeholder="如：演示 PostgreSQL" maxlength="128" />
            </el-form-item>
          </el-col>
        </el-row>

        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="数据源类型" prop="sourceType">
              <el-select
                v-model="form.sourceType"
                class="full-width"
                :disabled="isEdit"
                placeholder="请选择数据源类型"
              >
                <el-option
                  v-for="option in sourceTypeOptions"
                  :key="option.value"
                  :label="option.label"
                  :value="option.value"
                />
              </el-select>
              <div class="form-hint">
                {{ isEdit ? '类型创建后不可修改' : 'Phase 4 支持 PostgreSQL、MySQL（JDBC）' }}
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="连接用户名" prop="username">
              <el-input
                v-model="form.username"
                placeholder="数据库连接用户名"
                maxlength="255"
                autocomplete="off"
              />
            </el-form-item>
          </el-col>
        </el-row>

        <el-form-item label="JDBC 连接地址" prop="jdbcUrl">
          <el-input
            v-model="form.jdbcUrl"
            placeholder="jdbc:postgresql://host:5432/dbname 或 jdbc:mysql://host:3306/dbname"
            maxlength="1024"
            autocomplete="off"
          />
          <div class="form-hint">
            仅支持 jdbc:postgresql:// 与 jdbc:mysql://；禁止在 URL 中写入密码。
          </div>
        </el-form-item>

        <el-form-item label="连接密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            autocomplete="new-password"
            :placeholder="isEdit ? '留空表示不修改密码' : '请输入连接密码'"
          />
          <div class="form-hint">
            {{
              isEdit
                ? '密码不会回显；留空提交时后端保持原密码不变。'
                : '密码由后端加密存储，保存后接口不会回显明文。'
            }}
          </div>
        </el-form-item>

        <el-form-item label="描述">
          <el-input
            v-model="form.description"
            type="textarea"
            :rows="2"
            maxlength="512"
            show-word-limit
            placeholder="可选，说明数据源用途"
          />
        </el-form-item>

        <el-form-item label="启用">
          <el-switch v-model="form.enabled" />
          <span class="form-hint inline-hint">停用后不能同步元数据</span>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="formVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" :disabled="formLoading" @click="submitForm">
          {{ isEdit ? '保存' : '创建' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 选择 schema 并同步 -->
    <el-dialog
      v-model="syncVisible"
      title="同步元数据"
      width="620px"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <p v-if="syncSource" class="dialog-desc">
        数据源「{{ syncSource.name }}（{{ syncSource.code }}）」。默认同步源端所有非系统 schema；
        也可以只勾选本次需要同步的 schema。同步会按稳定 UUID 增量更新资产与列，源端删除的对象标记失效而不物理删除。
      </p>
      <el-alert
        v-if="syncSchemasError"
        :title="syncSchemasError"
        type="warning"
        :closable="false"
        show-icon
        class="sync-alert"
      />
      <el-form label-position="top" @submit.prevent>
        <el-form-item label="Schema 选择">
          <div v-loading="syncSchemasLoading" class="schema-panel">
            <el-checkbox-group v-if="syncSchemas.length > 0" v-model="syncSelected">
              <el-checkbox v-for="schema in syncSchemas" :key="schema" :value="schema">
                {{ schema }}
              </el-checkbox>
            </el-checkbox-group>
            <div v-else-if="!syncSchemasLoading" class="muted-text">
              {{
                syncSchemasError
                  ? '未能读取 schema 列表，可直接开始同步（后端按默认范围同步全部非系统 schema）。'
                  : '未返回 schema 列表；不勾选时按默认范围同步全部非系统 schema。'
              }}
            </div>
          </div>
          <div class="form-hint">
            不勾选表示同步全部非系统 schema。
            <el-button link type="primary" :disabled="syncSchemasLoading" @click="reloadSyncSchemas">
              重新加载 schema
            </el-button>
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="syncVisible = false">取消</el-button>
        <el-button type="primary" :loading="syncSubmitting" @click="submitSync">
          开始同步
        </el-button>
      </template>
    </el-dialog>

    <!-- 同步历史 -->
    <el-drawer
      v-model="historyVisible"
      :title="historySource ? `同步历史 · ${historySource.name}` : '同步历史'"
      size="70%"
      destroy-on-close
    >
      <div class="history-toolbar">
        <span class="muted-text">
          共 {{ historyTotal }} 条同步记录；最新记录在最前。
        </span>
        <el-button :icon="Refresh" :loading="historyLoading" @click="loadSyncRuns">
          刷新
        </el-button>
      </div>
      <el-alert
        v-if="historyError"
        :title="historyError"
        type="error"
        :closable="false"
        show-icon
        class="load-alert"
      />
      <el-table v-loading="historyLoading" :data="historyItems" row-key="id" empty-text="暂无同步记录">
        <el-table-column prop="id" label="ID" width="80" />
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag size="small" effect="plain" :type="syncStatusTag(row.status)">
              {{ syncStatusLabel(row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="请求 Schema" min-width="150">
          <template #default="{ row }">
            <template v-if="runRequestedSchemas(row).length > 0">
              <el-tag
                v-for="schema in runRequestedSchemas(row)"
                :key="schema"
                size="small"
                effect="plain"
                class="schema-tag"
              >
                {{ schema }}
              </el-tag>
            </template>
            <span v-else class="muted-text">全部非系统 schema</span>
          </template>
        </el-table-column>
        <el-table-column label="开始时间" width="180">
          <template #default="{ row }">{{ formatDateTime(row.startedAt) }}</template>
        </el-table-column>
        <el-table-column label="结束时间" width="180">
          <template #default="{ row }">{{ formatDateTime(row.finishedAt) }}</template>
        </el-table-column>
        <el-table-column prop="tableCount" label="表数" width="80" align="right" />
        <el-table-column prop="columnCount" label="列数" width="80" align="right" />
        <el-table-column prop="requestedBy" label="触发人" width="120" show-overflow-tooltip />
        <el-table-column label="错误摘要" min-width="200" show-overflow-tooltip>
          <template #default="{ row }">
            <span :class="row.errorMessage ? 'error-text' : 'muted-text'">
              {{ row.errorMessage || '—' }}
            </span>
          </template>
        </el-table-column>
      </el-table>
      <div class="page-pager">
        <el-pagination
          v-model:current-page="historyPage"
          v-model:page-size="historySize"
          :total="historyTotal"
          :page-sizes="[10, 20, 50]"
          background
          layout="total, sizes, prev, pager, next"
          @size-change="handleHistorySizeChange"
          @current-change="handleHistoryCurrentChange"
        />
      </div>
    </el-drawer>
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

.row-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 2px;
}

.sync-cell {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
}

.sync-message {
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.source-form :deep(.el-form-item) {
  margin-bottom: 22px;
}

.inline-hint {
  margin: 0 0 0 10px;
}

.schema-panel {
  width: 100%;
  min-height: 52px;
  padding: 10px 12px;
  border: 1px solid var(--el-border-color);
  border-radius: 6px;
}

.schema-tag {
  margin: 2px 4px 2px 0;
}

.sync-alert {
  margin-bottom: 12px;
}

.history-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 12px;
}
</style>
