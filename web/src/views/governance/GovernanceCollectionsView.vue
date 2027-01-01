<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { Delete, Edit, Plus, Refresh, Search, Tickets, VideoPlay } from '@element-plus/icons-vue'

import {
  createCollection,
  deleteCollection,
  getCollection,
  listAssets,
  listCollectionRuns,
  listCollections,
  listDataSources,
  runCollection,
  updateCollection,
  type CollectionQuery,
} from '@/api/governance'
import { HttpError } from '@/api/http'
import { useAuth } from '@/stores/auth'
import type {
  AssetView,
  CollectionRunView,
  CollectionUpdatePayload,
  CollectionView,
  CollectionWriteMode,
  DataSourceView,
} from '@/types/governance'
import { errorText, showErrorMessage } from '@/utils/feedback'
import { formatDateTime } from '@/utils/format'
import { createLatestRequest, runLatest } from '@/utils/latestRequest'
import {
  COLLECTION_WRITE_MODE_OPTIONS,
  assetTypeLabel,
  collectionWriteModeLabel,
  collectionWriteModeTag,
  isActiveOperationRun,
  isUuid,
  operationRunStatusLabel,
  operationRunStatusTag,
  shortId,
} from '@/utils/governance'

const auth = useAuth()

const canRead = computed(() => auth.hasPermission('governance:collection:read'))
const canCreate = computed(() => auth.hasPermission('governance:collection:create'))
const canUpdate = computed(() => auth.hasPermission('governance:collection:update'))
const canDelete = computed(() => auth.hasPermission('governance:collection:delete'))
const canRun = computed(() => auth.hasPermission('governance:collection:run'))
const canAssetRead = computed(() => auth.hasPermission('governance:asset:read'))
const canSourceRead = computed(() => auth.hasPermission('governance:source:read'))

/* ---------------- 采集列表 ---------------- */

const keyword = ref('')
const enabledFilter = ref('')
const page = ref(1)
const size = ref(20)
const total = ref(0)
const items = ref<CollectionView[]>([])
const loading = ref(false)
const loadError = ref('')
const busyKey = ref('')
const listRequest = createLatestRequest()

function rowIndex(index: number): number {
  return (page.value - 1) * size.value + index + 1
}

async function loadCollections(): Promise<void> {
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
        loadError.value = errorText(error, '加载数据采集失败')
      },
      onSettled: () => {
        loading.value = false
      },
    },
    () => {
      const query: CollectionQuery = {
        page: page.value,
        size: size.value,
        keyword: keyword.value.trim() || undefined,
        enabled:
          enabledFilter.value === 'true'
            ? true
            : enabledFilter.value === 'false'
              ? false
              : undefined,
      }
      return listCollections(query)
    },
  )
}

function handleSearch(): void {
  page.value = 1
  void loadCollections()
}

function handleReset(): void {
  keyword.value = ''
  enabledFilter.value = ''
  page.value = 1
  void loadCollections()
}

function handleSizeChange(): void {
  page.value = 1
  void loadCollections()
}

function handleCurrentChange(): void {
  void loadCollections()
}

/* ---------------- 来源资产与目标数据源选项 ---------------- */

const sourceAssets = ref<AssetView[]>([])
const sourceAssetsLoading = ref(false)
const sourceAssetsError = ref('')
const targetSources = ref<DataSourceView[]>([])
const targetSourcesLoading = ref(false)
const targetSourcesError = ref('')
const optionsLoaded = ref(false)

const SOURCE_ASSET_TYPES = ['PHYSICAL_TABLE', 'PHYSICAL_VIEW']
/** 前端筛选可查询的启用的物理表/视图；后端仍会再次校验。 */
const enabledSourceAssets = computed(() =>
  sourceAssets.value.filter(
    (asset) =>
      asset &&
      SOURCE_ASSET_TYPES.includes(asset.assetType) &&
      asset.enabled !== false &&
      asset.active !== false,
  ),
)

async function loadOptions(): Promise<void> {
  if (optionsLoaded.value) {
    return
  }
  optionsLoaded.value = true
  if (canAssetRead.value) {
    sourceAssetsLoading.value = true
    sourceAssetsError.value = ''
    try {
      const [tables, views] = await Promise.all([
        listAssets({ page: 1, size: 200, assetType: 'PHYSICAL_TABLE', active: true, enabled: true }),
        listAssets({ page: 1, size: 200, assetType: 'PHYSICAL_VIEW', active: true, enabled: true }),
      ])
      const merged = new Map<string, AssetView>()
      for (const item of [...(tables.items ?? []), ...(views.items ?? [])]) {
        if (item && SOURCE_ASSET_TYPES.includes(item.assetType)) {
          merged.set(item.id, item)
        }
      }
      sourceAssets.value = Array.from(merged.values())
    } catch (error) {
      sourceAssetsError.value = errorText(error, '加载物理表/视图资产失败')
      sourceAssets.value = []
      optionsLoaded.value = false
    } finally {
      sourceAssetsLoading.value = false
    }
  }
  if (canSourceRead.value) {
    targetSourcesLoading.value = true
    targetSourcesError.value = ''
    try {
      const result = await listDataSources({ page: 1, size: 200 })
      targetSources.value = Array.isArray(result.items) ? result.items : []
    } catch (error) {
      targetSourcesError.value = errorText(error, '加载数据源列表失败')
      targetSources.value = []
      optionsLoaded.value = false
    } finally {
      targetSourcesLoading.value = false
    }
  }
}

function sourceAssetLabel(asset: AssetView): string {
  return `${asset.name}（${asset.code}）· ${assetTypeLabel(asset.assetType)}`
}

function sourceAssetDisplay(name: string | null | undefined, assetId: string | null | undefined): string {
  if (name) {
    return name
  }
  return shortId(assetId)
}

function targetDisplay(
  sourceName: string | null | undefined,
  sourceId: number | null | undefined,
  schemaName: string | null | undefined,
  tableName: string | null | undefined,
): string {
  const source = sourceName || (sourceId ? `数据源 #${sourceId}` : '—')
  return `${source} / ${schemaName || '—'}.${tableName || '—'}`
}

/* ---------------- 新建 / 编辑采集 ---------------- */

type FormMode = 'create' | 'edit'

interface CollectionForm {
  code: string
  name: string
  description: string
  sourceAssetId: string
  targetSourceId: number | null
  targetSchemaName: string
  targetTableName: string
  writeMode: CollectionWriteMode
  createTarget: boolean
  enabled: boolean
}

const formVisible = ref(false)
const formMode = ref<FormMode>('create')
const editingId = ref<string | null>(null)
const formRef = ref<FormInstance>()
const formLoading = ref(false)
const saving = ref(false)
const isEdit = computed(() => formMode.value === 'edit')
let editSeq = 0

const form = reactive<CollectionForm>({
  code: '',
  name: '',
  description: '',
  sourceAssetId: '',
  targetSourceId: null,
  targetSchemaName: '',
  targetTableName: '',
  writeMode: 'FULL_OVERWRITE',
  createTarget: true,
  enabled: true,
})

function validateUuidField(
  _rule: unknown,
  value: unknown,
  callback: (error?: string | Error) => void,
): void {
  const text = typeof value === 'string' ? value.trim() : ''
  if (!text) {
    callback(new Error('请选择或输入来源资产 UUID'))
    return
  }
  if (!isUuid(text)) {
    callback(new Error('来源资产 ID 必须是合法 UUID'))
    return
  }
  callback()
}

function validateTargetSource(
  _rule: unknown,
  value: unknown,
  callback: (error?: string | Error) => void,
): void {
  if (typeof value !== 'number' || !Number.isFinite(value) || value <= 0) {
    callback(new Error('请选择目标数据源'))
    return
  }
  callback()
}

const rules = computed<FormRules>(() => ({
  code: isEdit.value
    ? []
    : [
        { required: true, message: '请输入采集编码', trigger: 'blur' },
        { max: 128, message: '采集编码不超过 128 个字符', trigger: 'blur' },
      ],
  name: [
    { required: true, message: '请输入采集名称', trigger: 'blur' },
    { max: 256, message: '采集名称不超过 256 个字符', trigger: 'blur' },
  ],
  sourceAssetId: [{ validator: validateUuidField, trigger: 'change' }],
  targetSourceId: [{ validator: validateTargetSource, trigger: 'change' }],
  targetSchemaName: [
    { required: true, message: '请输入目标 schema/数据库名', trigger: 'blur' },
    { max: 128, message: '目标 schema 不超过 128 个字符', trigger: 'blur' },
  ],
  targetTableName: [
    { required: true, message: '请输入目标表名', trigger: 'blur' },
    { max: 256, message: '目标表名不超过 256 个字符', trigger: 'blur' },
  ],
  writeMode: [{ required: true, message: '请选择写入模式', trigger: 'change' }],
}))

const writeModeHint = computed(() =>
  form.writeMode === 'APPEND'
    ? 'APPEND：向目标表追加数据（INSERT）；重试或重复运行可能产生重复行（不做 exactly-once）。目标表已存在且列结构兼容时直接写入。'
    : 'FULL_OVERWRITE：在同一事务内 DELETE 目标表数据后 INSERT 新数据（整体替换）；失败回滚，不会留下半截数据。请只配置确定的目标表。',
)

const createTargetHint = computed(() =>
  form.createTarget
    ? '目标表不存在时按来源列自动建表（自动写入表/列注释）；目标表已存在时校验列结构：来源列必须存在且类型兼容，目标表的额外列需可空或有默认值，不会静默丢列。'
    : '目标表必须已存在；不存在时运行失败。',
)

function resetFormToDefaults(): void {
  form.code = ''
  form.name = ''
  form.description = ''
  form.sourceAssetId = ''
  form.targetSourceId = null
  form.targetSchemaName = ''
  form.targetTableName = ''
  form.writeMode = 'FULL_OVERWRITE'
  form.createTarget = true
  form.enabled = true
}

function fillFormFromCollection(collection: CollectionView): void {
  form.code = collection.code
  form.name = collection.name
  form.description = collection.description ?? ''
  form.sourceAssetId = collection.sourceAssetId ?? ''
  form.targetSourceId =
    typeof collection.targetSourceId === 'number' ? collection.targetSourceId : null
  form.targetSchemaName = collection.targetSchemaName ?? ''
  form.targetTableName = collection.targetTableName ?? ''
  form.writeMode = collection.writeMode === 'APPEND' ? 'APPEND' : 'FULL_OVERWRITE'
  form.createTarget = collection.createTarget !== false
  form.enabled = collection.enabled !== false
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
  void loadOptions()
  void nextTick(() => formRef.value?.clearValidate())
}

async function openEdit(rawRow: unknown): Promise<void> {
  const row = rawRow as CollectionView
  if (!canUpdate.value) {
    return
  }
  const seq = ++editSeq
  formMode.value = 'edit'
  editingId.value = row.id
  resetFormToDefaults()
  fillFormFromCollection(row)
  formVisible.value = true
  formLoading.value = true
  void loadOptions()
  try {
    // 以最新详情回填，避免用列表快照覆盖并发修改。
    const latest = await getCollection(row.id)
    if (seq !== editSeq || formMode.value !== 'edit' || editingId.value !== row.id) {
      return
    }
    fillFormFromCollection(latest)
    void nextTick(() => formRef.value?.clearValidate())
  } catch (error) {
    if (seq !== editSeq) {
      return
    }
    showErrorMessage(error, '加载采集详情失败')
    formVisible.value = false
    await loadCollections()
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
  if (typeof form.targetSourceId !== 'number' || form.targetSourceId <= 0) {
    ElMessage.error('请选择目标数据源')
    return
  }
  const base: CollectionUpdatePayload = {
    name: form.name.trim(),
    description: form.description.trim(),
    sourceAssetId: String(form.sourceAssetId ?? '').trim(),
    targetSourceId: form.targetSourceId,
    targetSchemaName: form.targetSchemaName.trim(),
    targetTableName: form.targetTableName.trim(),
    writeMode: form.writeMode,
    createTarget: form.createTarget,
    enabled: form.enabled,
  }
  saving.value = true
  try {
    if (formMode.value === 'create') {
      await createCollection({ ...base, code: form.code.trim() })
      ElMessage.success('采集已创建')
    } else if (editingId.value !== null) {
      await updateCollection(editingId.value, base)
      ElMessage.success('采集已更新')
    }
    formVisible.value = false
    await loadCollections()
  } catch (error) {
    showErrorMessage(error, '保存采集失败')
    if (error instanceof HttpError && (error.status === 409 || error.status === 404)) {
      await loadCollections()
    }
  } finally {
    saving.value = false
  }
}

/* ---------------- 启停 / 删除 / 立即运行 ---------------- */

/** 用最新详情构造完整 PUT 请求，避免用列表快照覆盖并发编辑。 */
function toUpdatePayload(
  row: CollectionView,
  overrides: Partial<CollectionUpdatePayload> = {},
): CollectionUpdatePayload | null {
  if (typeof row.targetSourceId !== 'number') {
    return null
  }
  return {
    name: row.name,
    description: row.description ?? '',
    sourceAssetId: row.sourceAssetId,
    targetSourceId: row.targetSourceId,
    targetSchemaName: row.targetSchemaName ?? '',
    targetTableName: row.targetTableName ?? '',
    writeMode: row.writeMode === 'APPEND' ? 'APPEND' : 'FULL_OVERWRITE',
    createTarget: row.createTarget !== false,
    enabled: row.enabled !== false,
    ...overrides,
  }
}

async function handleToggleEnabled(
  rawRow: unknown,
  value: string | number | boolean,
): Promise<void> {
  const row = rawRow as CollectionView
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
          `停用后采集「${row.name || row.code}」不可立即运行；已有运行历史会保留。确认停用？`,
          '停用采集',
          { type: 'warning', confirmButtonText: '停用', cancelButtonText: '取消' },
        )
      } catch {
        return
      }
    }
    const latest = await getCollection(row.id)
    if (latest.enabled === nextEnabled) {
      ElMessage.info(nextEnabled ? '采集已是启用状态' : '采集已是停用状态')
      await loadCollections()
      return
    }
    const payload = toUpdatePayload(latest, { enabled: nextEnabled })
    if (!payload) {
      ElMessage.error('该采集缺少目标数据源，请先编辑补全后再启停')
      return
    }
    await updateCollection(row.id, payload)
    ElMessage.success(nextEnabled ? '采集已启用' : '采集已停用')
    await loadCollections()
  } catch (error) {
    showErrorMessage(error, '更新采集状态失败')
    await loadCollections()
  } finally {
    busyKey.value = ''
  }
}

async function handleDelete(rawRow: unknown): Promise<void> {
  const row = rawRow as CollectionView
  if (busyKey.value) {
    return
  }
  // 确认框前先占用行级操作锁，避免确认期间重复点击并发删除。
  busyKey.value = `delete-${row.id}`
  try {
    try {
      await ElMessageBox.confirm(
        `删除采集「${row.name || row.code}」后不可恢复；存在排队/运行中的运行，或仍被其他定义引用时后端会拒绝删除。确认删除？`,
        '删除采集',
        { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    await deleteCollection(row.id)
    ElMessage.success('采集已删除')
    if (items.value.length === 1 && page.value > 1) {
      page.value -= 1
    }
    await loadCollections()
  } catch (error) {
    showErrorMessage(error, '删除采集失败')
    if (error instanceof HttpError && (error.status === 409 || error.status === 404)) {
      await loadCollections()
    }
  } finally {
    busyKey.value = ''
  }
}

async function handleRun(rawRow: unknown): Promise<void> {
  const row = rawRow as CollectionView
  if (busyKey.value) {
    return
  }
  if (!row.enabled) {
    ElMessage.warning('采集已停用，启用后才能运行')
    return
  }
  const message =
    row.writeMode === 'APPEND'
      ? `将立即为「${row.name || row.code}」创建一次手动运行：APPEND 追加写入，重复运行可能产生重复数据。确认运行？`
      : `将立即为「${row.name || row.code}」创建一次手动运行：FULL_OVERWRITE 会清空目标表数据并重新写入（事务内 DELETE + INSERT），请确认目标表配置无误。确认运行？`
  // 确认框前先占用行级操作锁，避免确认期间重复点击并发触发多次运行。
  busyKey.value = `run-${row.id}`
  try {
    try {
      await ElMessageBox.confirm(message, '立即运行', {
        type: 'info',
        confirmButtonText: '运行',
        cancelButtonText: '取消',
      })
    } catch {
      return
    }
    const run = await runCollection(row.id)
    ElMessage.success(run?.runId ? `已触发，运行 ID：${run.runId}` : '已触发')
    if (canRead.value) {
      openHistory(row)
    }
  } catch (error) {
    showErrorMessage(error, '运行采集失败')
    if (error instanceof HttpError && (error.status === 409 || error.status === 404)) {
      await loadCollections()
    }
  } finally {
    busyKey.value = ''
  }
}

/* ---------------- 运行历史抽屉 ---------------- */

const historyVisible = ref(false)
const historyCollection = ref<CollectionView | null>(null)
const historyTitle = computed(() =>
  historyCollection.value
    ? `运行历史 · ${historyCollection.value.name || historyCollection.value.code}`
    : '运行历史',
)

const runPage = ref(1)
const runSize = ref(10)
const runTotal = ref(0)
const runs = ref<CollectionRunView[]>([])
const runsLoading = ref(false)
const runsError = ref('')
let runSeq = 0
let pollTimer: ReturnType<typeof setInterval> | null = null

function stopPolling(): void {
  if (pollTimer !== null) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

function ensurePolling(): void {
  if (historyVisible.value && runs.value.some((run) => isActiveOperationRun(run.status))) {
    if (pollTimer === null) {
      pollTimer = setInterval(() => {
        void loadRuns(true)
      }, 3000)
    }
  } else {
    stopPolling()
  }
}

async function loadRuns(silent = false): Promise<void> {
  const collection = historyCollection.value
  if (!collection || !canRead.value) {
    return
  }
  const seq = ++runSeq
  if (!silent) {
    runsLoading.value = true
    runsError.value = ''
  }
  try {
    const result = await listCollectionRuns(collection.id, {
      page: runPage.value,
      size: runSize.value,
    })
    if (seq !== runSeq || historyCollection.value?.id !== collection.id) {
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
    ensurePolling()
  } catch (error) {
    if (seq === runSeq) {
      stopPolling()
      if (!silent) {
        runsError.value = errorText(error, '加载运行历史失败')
      }
    }
  } finally {
    if (seq === runSeq) {
      runsLoading.value = false
    }
  }
}

function openHistory(rawRow: unknown): void {
  const row = rawRow as CollectionView
  stopPolling()
  runSeq += 1
  historyCollection.value = row
  runPage.value = 1
  runSize.value = 10
  runs.value = []
  runTotal.value = 0
  runsError.value = ''
  historyVisible.value = true
  void loadRuns()
}

function handleHistoryClosed(): void {
  stopPolling()
  runSeq += 1
  historyCollection.value = null
  runs.value = []
  runsError.value = ''
  runsLoading.value = false
}

function handleRunSizeChange(): void {
  runPage.value = 1
  void loadRuns()
}

function handleRunPageChange(): void {
  void loadRuns()
}

onMounted(() => {
  if (canRead.value) {
    void loadCollections()
    if (canAssetRead.value || canSourceRead.value) {
      void loadOptions()
    }
  }
})

// 刷新认证信息后若获得读取权限，自动加载列表与选项。
watch(canRead, (allowed) => {
  if (allowed) {
    void loadCollections()
    if (canAssetRead.value || canSourceRead.value) {
      void loadOptions()
    }
  }
})

onBeforeUnmount(() => {
  stopPolling()
})
</script>

<template>
  <div class="page">
    <el-card shadow="never" class="page-card">
      <el-alert
        v-if="!canRead"
        title="缺少 governance:collection:read 权限"
        type="warning"
        :closable="false"
        show-icon
      />
      <p v-if="!canRead" class="no-permission-hint">
        当前账号没有查看数据采集的权限，页面不会请求采集列表。请联系管理员分配
        governance:collection:read 权限，然后刷新认证信息或重新进入本页。
      </p>

      <div v-if="canRead" class="page-toolbar">
        <div class="page-toolbar-left">
          <el-input
            v-model="keyword"
            placeholder="搜索采集编码或名称"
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
        </div>
        <div class="page-toolbar-right">
          <el-button :icon="Refresh" :loading="loading" @click="loadCollections">刷新</el-button>
          <el-button v-if="canCreate" type="primary" :icon="Plus" @click="openCreate">
            新建采集
          </el-button>
        </div>
      </div>

      <div v-if="canRead" class="status-strip">
        <el-tag size="small" effect="plain" type="info">
          v1 采集：来源物理表/视图 → 目标 PostgreSQL/MySQL；FULL_OVERWRITE 在事务内 DELETE +
          INSERT 整体替换，APPEND 追加；已存在的兼容目标表会被写入/替换，请只配置确定的目标表；不做
          CDC/实时同步。
        </el-tag>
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
        empty-text="暂无数据采集；点击“新建采集”配置来源资产与目标表"
      >
        <el-table-column type="index" label="#" width="60" :index="rowIndex" />
        <el-table-column label="采集编码" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="code-text">{{ row.code }}</span>
          </template>
        </el-table-column>
        <el-table-column label="名称" min-width="140" show-overflow-tooltip>
          <template #default="{ row }">
            <span>{{ row.name }}</span>
            <el-tooltip v-if="row.description" :content="row.description" placement="top">
              <el-tag size="small" effect="plain" type="info" class="desc-tag">说明</el-tag>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column label="来源资产" min-width="170" show-overflow-tooltip>
          <template #default="{ row }">
            <el-tooltip :content="row.sourceAssetId" placement="top">
              <span>{{ sourceAssetDisplay(row.sourceAssetName, row.sourceAssetId) }}</span>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column label="目标（数据源 / schema.表）" min-width="230" show-overflow-tooltip>
          <template #default="{ row }">
            <span>{{ targetDisplay(row.targetSourceName, row.targetSourceId, row.targetSchemaName, row.targetTableName) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="写入模式" width="190">
          <template #default="{ row }">
            <el-tooltip :content="collectionWriteModeLabel(row.writeMode)" placement="top">
              <el-tag size="small" effect="plain" :type="collectionWriteModeTag(row.writeMode)">
                {{ row.writeMode }}
              </el-tag>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column label="自动建表" width="95" align="center">
          <template #default="{ row }">
            <el-tag size="small" effect="plain" :type="row.createTarget ? 'success' : 'info'">
              {{ row.createTarget ? '是' : '否' }}
            </el-tag>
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
        <el-table-column label="更新时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="310" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button
                v-if="canRun"
                link
                type="primary"
                :icon="VideoPlay"
                :loading="busyKey === 'run-' + row.id"
                :disabled="busyKey !== '' || !row.enabled"
                :title="row.enabled ? '立即创建一次手动运行' : '采集已停用，启用后才能运行'"
                @click="handleRun(row)"
              >
                立即运行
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
                :loading="busyKey === 'delete-' + row.id"
                :disabled="busyKey !== ''"
                @click="handleDelete(row)"
              >
                删除
              </el-button>
              <span
                v-if="!canRun && !canRead && !canUpdate && !canDelete"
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

    <!-- 新建 / 编辑采集 -->
    <el-dialog
      v-model="formVisible"
      :title="isEdit ? '编辑采集' : '新建采集'"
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
        class="collection-form"
        @submit.prevent
      >
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="采集编码" prop="code">
              <el-input
                v-model="form.code"
                :disabled="isEdit"
                placeholder="唯一标识，如 orders_collect"
                maxlength="128"
                autocomplete="off"
              />
              <div class="form-hint">
                {{ isEdit ? '采集编码创建后不可修改' : '全局唯一，创建后不可修改' }}
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="采集名称" prop="name">
              <el-input v-model="form.name" placeholder="如：订单表采集" maxlength="256" />
            </el-form-item>
          </el-col>
        </el-row>

        <el-form-item label="来源物理表 / 物理视图" prop="sourceAssetId">
          <template v-if="canAssetRead">
            <el-select
              v-model="form.sourceAssetId"
              class="full-width"
              filterable
              clearable
              :loading="sourceAssetsLoading"
              placeholder="搜索并选择启用的物理表/物理视图"
            >
              <el-option
                v-for="asset in enabledSourceAssets"
                :key="asset.id"
                :label="sourceAssetLabel(asset)"
                :value="asset.id"
              />
            </el-select>
            <el-alert
              v-if="sourceAssetsError"
              :title="sourceAssetsError"
              type="warning"
              :closable="false"
              show-icon
              class="inline-alert"
            />
            <div class="form-hint">
              只列出启用的物理表（PHYSICAL_TABLE）与物理视图（PHYSICAL_VIEW）；来源列使用资产
              active 列构造只读 SELECT，v1 不做字段改名映射。
              <span v-if="isEdit && form.sourceAssetId && !enabledSourceAssets.some((asset) => asset.id === form.sourceAssetId)">
                当前来源资产可能已停用/失效，请重新选择。
              </span>
            </div>
          </template>
          <template v-else>
            <el-input
              v-model="form.sourceAssetId"
              placeholder="输入来源资产 UUID（无 governance:asset:read 权限）"
              autocomplete="off"
            />
            <div class="form-hint">
              当前账号无 governance:asset:read 权限，无法浏览资产；可直接输入物理表/视图的资产 UUID。
            </div>
          </template>
        </el-form-item>

        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="目标数据源" prop="targetSourceId">
              <template v-if="canSourceRead">
                <el-select
                  v-model="form.targetSourceId"
                  class="full-width"
                  filterable
                  clearable
                  :loading="targetSourcesLoading"
                  placeholder="选择启用的 PostgreSQL / MySQL 数据源"
                >
                  <el-option
                    v-for="source in targetSources"
                    :key="source.id"
                    :label="`${source.name}（${source.code}）· ${source.sourceType}${source.enabled === false ? ' · 已停用' : ''}`"
                    :value="source.id"
                    :disabled="source.enabled === false"
                  />
                </el-select>
                <el-alert
                  v-if="targetSourcesError"
                  :title="targetSourcesError"
                  type="warning"
                  :closable="false"
                  show-icon
                  class="inline-alert"
                />
                <div class="form-hint">
                  目标数据源必须为启用状态；当前支持 PostgreSQL/MySQL 目标。
                </div>
              </template>
              <template v-else>
                <el-input-number
                  v-model="form.targetSourceId"
                  class="full-width"
                  :min="1"
                  :controls="false"
                  placeholder="输入目标数据源 ID（无 governance:source:read 权限）"
                />
                <div class="form-hint">
                  当前账号无 governance:source:read 权限，无法浏览数据源；可填写已启用的目标数据源 ID。
                </div>
              </template>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="写入模式" prop="writeMode">
              <el-select v-model="form.writeMode" class="full-width">
                <el-option
                  v-for="option in COLLECTION_WRITE_MODE_OPTIONS"
                  :key="option.value"
                  :label="option.label"
                  :value="option.value"
                />
              </el-select>
              <div class="form-hint">{{ writeModeHint }}</div>
            </el-form-item>
          </el-col>
        </el-row>

        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="目标 schema / 数据库名" prop="targetSchemaName">
              <el-input
                v-model="form.targetSchemaName"
                placeholder="如 public（PostgreSQL）或数据库名（MySQL）"
                maxlength="128"
                autocomplete="off"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="目标表名" prop="targetTableName">
              <el-input
                v-model="form.targetTableName"
                placeholder="如 ods_orders"
                maxlength="256"
                autocomplete="off"
              />
              <div class="form-hint">
                目标表已存在时校验列结构兼容；FULL_OVERWRITE 会替换其数据、APPEND 追加，请只配置确定的目标表。
              </div>
            </el-form-item>
          </el-col>
        </el-row>

        <el-form-item label="自动建表（createTarget）">
          <el-switch v-model="form.createTarget" />
          <div class="form-hint">{{ createTargetHint }}</div>
          <el-alert
            type="info"
            :closable="false"
            show-icon
            class="inline-alert"
            title="目标表提示：已存在的兼容目标表会被写入"
            description="FULL_OVERWRITE 在同一事务内 DELETE 后 INSERT（整体替换目标表数据），失败回滚；APPEND 追加；目标表不存在且 createTarget=true 时按来源列自动建表（带表/列注释）。请只配置确定的目标表。目标表创建/替换后需在“数据源”页同步目标数据源元数据，资产目录才会出现目标表。"
          />
        </el-form-item>

        <el-form-item label="描述">
          <el-input
            v-model="form.description"
            type="textarea"
            :rows="2"
            maxlength="1024"
            show-word-limit
            placeholder="可选，说明采集用途"
          />
        </el-form-item>

        <el-form-item label="启用">
          <el-switch v-model="form.enabled" />
          <div class="form-hint">停用后不可立即运行，已有运行历史保留。</div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="formVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" :disabled="formLoading" @click="submitForm">
          {{ isEdit ? '保存' : '创建' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 运行历史抽屉 -->
    <el-drawer
      v-model="historyVisible"
      :title="historyTitle"
      size="68%"
      destroy-on-close
      @closed="handleHistoryClosed"
    >
      <div class="history-toolbar">
        <div class="history-toolbar-left">
          <el-tag size="small" effect="plain" type="info">runId 与调度运行 UUID 一致</el-tag>
          <span class="muted-text">排队/运行中的记录每 3 秒自动刷新</span>
        </div>
        <el-button :icon="Refresh" :loading="runsLoading" @click="loadRuns(false)">刷新</el-button>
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
        row-key="runId"
        empty-text="暂无运行记录；点击“立即运行”触发一次手动运行"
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
        <el-table-column prop="rowsRead" label="读取行数" width="100" align="right" />
        <el-table-column prop="rowsWritten" label="写入行数" width="100" align="right" />
        <el-table-column label="错误摘要" min-width="200" show-overflow-tooltip>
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
        <el-table-column label="触发人" width="120" show-overflow-tooltip>
          <template #default="{ row }">{{ row.createdBy || '—' }}</template>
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

.status-strip {
  margin-bottom: 10px;
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 2px;
}

.desc-tag {
  margin-left: 6px;
}

.collection-form :deep(.el-form-item) {
  margin-bottom: 22px;
}

.inline-alert {
  width: 100%;
  margin-top: 8px;
}

.history-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 12px;
}

.history-toolbar-left {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
</style>
