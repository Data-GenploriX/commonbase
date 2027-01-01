<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import {
  Delete,
  Edit,
  Plus,
  PriceTag,
  Refresh,
  Search,
  View,
} from '@element-plus/icons-vue'

import {
  createClassification,
  deleteClassification,
  getAsset,
  getClassificationAssignments,
  listAssets,
  listClassifications,
  listDataSources,
  replaceClassificationAssignments,
  updateAsset,
  updateClassification,
  type AssetQuery,
  type ClassificationQuery,
} from '@/api/governance'
import { HttpError } from '@/api/http'
import { useAuth } from '@/stores/auth'
import type {
  AssetDetailView,
  AssetView,
  ClassificationSavePayload,
  ClassificationTargetType,
  ClassificationView,
  DataSourceView,
} from '@/types/governance'
import { errorText, showErrorMessage } from '@/utils/feedback'
import { formatDateTime } from '@/utils/format'
import { createLatestRequest, runLatest } from '@/utils/latestRequest'
import {
  ASSET_TYPE_OPTIONS,
  CLASSIFICATION_KIND_OPTIONS,
  assetTypeLabel,
  assetTypeTag,
  classificationKindLabel,
  classificationKindTag,
} from '@/utils/governance'

const auth = useAuth()

const canAssetRead = computed(() => auth.hasPermission('governance:asset:read'))
const canAssetUpdate = computed(() => auth.hasPermission('governance:asset:update'))
const canClassRead = computed(() => auth.hasPermission('governance:classification:read'))
const canClassManage = computed(() => auth.hasPermission('governance:classification:manage'))
const canSourceRead = computed(() => auth.hasPermission('governance:source:read'))

type TabName = 'assets' | 'classifications'
const activeTab = ref<TabName>(canAssetRead.value || !canClassRead.value ? 'assets' : 'classifications')

/* ---------------- 公共辅助 ---------------- */

function sourceDisplay(
  sourceName: string | null | undefined,
  sourceCode: string | null | undefined,
): string {
  if (sourceName && sourceCode) {
    return `${sourceName}（${sourceCode}）`
  }
  return sourceName || sourceCode || '—'
}

function booleanQuery(value: string): boolean | undefined {
  if (value === 'true') {
    return true
  }
  if (value === 'false') {
    return false
  }
  return undefined
}

function classificationNames(list: unknown, skip = 0): string {
  if (!Array.isArray(list)) {
    return ''
  }
  return list
    .slice(skip)
    .map((item) => String((item as ClassificationView | null)?.name ?? ''))
    .filter((name) => name.length > 0)
    .join('、')
}

/* ---------------- 分类分级选项（筛选与分配共用） ---------------- */

const classificationOptions = ref<ClassificationView[]>([])
const classificationOptionsError = ref('')
const classificationOptionsRequest = createLatestRequest()

async function loadClassificationOptions(): Promise<void> {
  if (!canClassRead.value) {
    return
  }
  await runLatest(
    classificationOptionsRequest,
    {
      onSuccess: (result) => {
        classificationOptions.value = result
        classificationOptionsError.value = ''
      },
      onError: (error) => {
        classificationOptionsError.value = errorText(error, '加载分类分级选项失败')
      },
    },
    () => listClassifications(),
  )
}

/* ---------------- 数据源选项（筛选） ---------------- */

const sourceOptions = ref<DataSourceView[]>([])
const sourceOptionsRequest = createLatestRequest()

async function loadSourceOptions(): Promise<void> {
  if (!canSourceRead.value) {
    return
  }
  await runLatest(
    sourceOptionsRequest,
    {
      onSuccess: (result) => {
        sourceOptions.value = Array.isArray(result.items) ? result.items : []
      },
      onError: () => {
        // 筛选下拉加载失败不影响资产列表，仍可手动重置筛选。
        sourceOptions.value = []
      },
    },
    () => listDataSources({ page: 1, size: 200 }),
  )
}

/* ---------------- 资产目录 ---------------- */

const keyword = ref('')
const assetTypeFilter = ref('')
const sourceIdFilter = ref<number | ''>('')
const activeFilter = ref('')
const enabledFilter = ref('')
const classificationIdFilter = ref<number | ''>('')
const page = ref(1)
const size = ref(20)
const total = ref(0)
const items = ref<AssetView[]>([])
const loading = ref(false)
const loadError = ref('')
const assetsRequest = createLatestRequest()

function rowIndex(index: number): number {
  return (page.value - 1) * size.value + index + 1
}

async function loadAssets(): Promise<void> {
  if (!canAssetRead.value) {
    return
  }
  await runLatest(
    assetsRequest,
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
        loadError.value = errorText(error, '加载资产目录失败')
      },
      onSettled: () => {
        loading.value = false
      },
    },
    () => {
      const query: AssetQuery = {
        page: page.value,
        size: size.value,
        keyword: keyword.value.trim() || undefined,
        assetType: assetTypeFilter.value || undefined,
        sourceId: typeof sourceIdFilter.value === 'number' ? sourceIdFilter.value : undefined,
        active: booleanQuery(activeFilter.value),
        enabled: booleanQuery(enabledFilter.value),
        classificationId:
          typeof classificationIdFilter.value === 'number'
            ? classificationIdFilter.value
            : undefined,
      }
      return listAssets(query)
    },
  )
}

function handleAssetSearch(): void {
  page.value = 1
  void loadAssets()
}

function handleAssetReset(): void {
  keyword.value = ''
  assetTypeFilter.value = ''
  sourceIdFilter.value = ''
  activeFilter.value = ''
  enabledFilter.value = ''
  classificationIdFilter.value = ''
  page.value = 1
  void loadAssets()
}

function handleAssetSizeChange(): void {
  page.value = 1
  void loadAssets()
}

function handleAssetCurrentChange(): void {
  void loadAssets()
}

function mergeAssetRow(updated: AssetView | null | undefined): void {
  if (!updated || typeof updated !== 'object' || typeof updated.id !== 'string') {
    return
  }
  const index = items.value.findIndex((item) => item.id === updated.id)
  if (index >= 0) {
    items.value[index] = { ...items.value[index], ...updated }
  }
}

/* ---------------- 资产详情抽屉 ---------------- */

const detailVisible = ref(false)
const detail = ref<AssetDetailView | null>(null)
const detailLoading = ref(false)
const detailError = ref('')
const detailTab = ref<'columns' | 'indexes'>('columns')
let detailSeq = 0

async function loadDetail(assetId: string): Promise<void> {
  if (!assetId) {
    return
  }
  const seq = ++detailSeq
  detailLoading.value = true
  detailError.value = ''
  try {
    const result = await getAsset(assetId)
    if (seq !== detailSeq) {
      return
    }
    detail.value = result
  } catch (error) {
    if (seq !== detailSeq) {
      return
    }
    detail.value = null
    detailError.value = errorText(error, '加载资产详情失败')
  } finally {
    if (seq === detailSeq) {
      detailLoading.value = false
    }
  }
}

function openDetail(rawRow: unknown): void {
  const row = rawRow as AssetView
  detail.value = null
  detailError.value = ''
  detailTab.value = 'columns'
  detailVisible.value = true
  void loadDetail(row.id)
}

function handleDetailClosed(): void {
  detailSeq += 1
  detail.value = null
  detailError.value = ''
  detailLoading.value = false
  detailTab.value = 'columns'
}

/* ---------------- 编辑资产 ---------------- */

const assetEditVisible = ref(false)
const assetEditLoading = ref(false)
const assetEditSaving = ref(false)
const assetEditId = ref('')
const assetEditRef = ref<FormInstance>()
const assetEditForm = reactive({
  name: '',
  description: '',
  enabled: true,
})
let assetEditSeq = 0

const assetEditRules: FormRules = {
  name: [
    { required: true, message: '请输入资产名称', trigger: 'blur' },
    { max: 256, message: '资产名称不超过 256 个字符', trigger: 'blur' },
  ],
}

async function openAssetEdit(rawRow: unknown): Promise<void> {
  const row = rawRow as AssetView
  const seq = ++assetEditSeq
  assetEditId.value = row.id
  assetEditForm.name = row.name
  assetEditForm.description = row.description ?? ''
  assetEditForm.enabled = row.enabled !== false
  assetEditVisible.value = true
  assetEditLoading.value = true
  try {
    // 以最新详情回填，避免用列表快照覆盖并发修改。
    const latest = await getAsset(row.id)
    if (seq !== assetEditSeq || assetEditId.value !== row.id) {
      return
    }
    assetEditForm.name = latest.name
    assetEditForm.description = latest.description ?? ''
    assetEditForm.enabled = latest.enabled !== false
    void nextTick(() => assetEditRef.value?.clearValidate())
  } catch (error) {
    if (seq !== assetEditSeq) {
      return
    }
    showErrorMessage(error, '加载资产详情失败')
    assetEditVisible.value = false
    await loadAssets()
  } finally {
    if (seq === assetEditSeq) {
      assetEditLoading.value = false
    }
  }
}

async function submitAssetEdit(): Promise<void> {
  const instance = assetEditRef.value
  if (!instance || assetEditSaving.value || assetEditLoading.value || !assetEditId.value) {
    return
  }
  const valid = await instance.validate().catch(() => false)
  if (!valid) {
    return
  }
  assetEditSaving.value = true
  const targetId = assetEditId.value
  try {
    const updated = await updateAsset(targetId, {
      name: assetEditForm.name.trim(),
      description: assetEditForm.description.trim(),
      enabled: assetEditForm.enabled,
    })
    mergeAssetRow(updated)
    ElMessage.success('资产已更新')
    assetEditVisible.value = false
    await loadAssets()
    if (detailVisible.value && detail.value?.id === targetId) {
      void loadDetail(targetId)
    }
  } catch (error) {
    showErrorMessage(error, '保存资产失败')
    if (error instanceof HttpError && (error.status === 409 || error.status === 404)) {
      await loadAssets()
    }
  } finally {
    assetEditSaving.value = false
  }
}

/* ---------------- 分类分级列表 ---------------- */

const classKindFilter = ref('')
const classEnabledFilter = ref('')
const classPage = ref(1)
const classSize = ref(20)
const classTotal = ref(0)
const classItems = ref<ClassificationView[]>([])
const classLoading = ref(false)
const classError = ref('')
const classListRequest = createLatestRequest()
const classDeletingId = ref<number | null>(null)

function classRowIndex(index: number): number {
  return (classPage.value - 1) * classSize.value + index + 1
}

async function loadClassificationTable(): Promise<void> {
  if (!canClassRead.value) {
    return
  }
  await runLatest(
    classListRequest,
    {
      onStart: () => {
        classLoading.value = true
        classError.value = ''
      },
      onSuccess: (result) => {
        classItems.value = result
        classTotal.value = result.length
        // 分类分级接口一次返回全部匹配项（无分页字段），这里按原顺序展示。
        if (classPage.value > 1 && result.length <= (classPage.value - 1) * classSize.value) {
          classPage.value = 1
        }
      },
      onError: (error) => {
        classError.value = errorText(error, '加载分类分级失败')
      },
      onSettled: () => {
        classLoading.value = false
      },
    },
    () => {
      const query: ClassificationQuery = {
        kind: classKindFilter.value || undefined,
        enabled: booleanQuery(classEnabledFilter.value),
      }
      return listClassifications(query)
    },
  )
}

const classPagedItems = computed(() => {
  const start = (classPage.value - 1) * classSize.value
  return classItems.value.slice(start, start + classSize.value)
})

function handleClassSearch(): void {
  classPage.value = 1
  void loadClassificationTable()
}

function handleClassReset(): void {
  classKindFilter.value = ''
  classEnabledFilter.value = ''
  classPage.value = 1
  void loadClassificationTable()
}

function handleClassSizeChange(): void {
  classPage.value = 1
}

/* ---------------- 分类分级 CRUD ---------------- */

const classFormVisible = ref(false)
const classFormMode = ref<'create' | 'edit'>('create')
const classEditingId = ref<number | null>(null)
const classFormRef = ref<FormInstance>()
const classSaving = ref(false)
const classIsEdit = computed(() => classFormMode.value === 'edit')
const classForm = reactive({
  code: '',
  name: '',
  kind: 'CATEGORY',
  rank: 0,
  description: '',
  enabled: true,
})

const classRules = computed<FormRules>(() => ({
  code: [
    { required: true, message: '请输入分类分级编码', trigger: 'blur' },
    { max: 64, message: '编码不超过 64 个字符', trigger: 'blur' },
    {
      pattern: /^[A-Za-z0-9][A-Za-z0-9._-]*$/,
      message: '编码仅支持字母、数字、点、下划线和连字符，且以字母或数字开头',
      trigger: 'blur',
    },
  ],
  name: [
    { required: true, message: '请输入分类分级名称', trigger: 'blur' },
    { max: 128, message: '名称不超过 128 个字符', trigger: 'blur' },
  ],
  kind: [{ required: true, message: '请选择分类分级类型', trigger: 'change' }],
}))

function resetClassForm(): void {
  classForm.code = ''
  classForm.name = ''
  classForm.kind = 'CATEGORY'
  classForm.rank = 0
  classForm.description = ''
  classForm.enabled = true
}

function openClassCreate(): void {
  classFormMode.value = 'create'
  classEditingId.value = null
  resetClassForm()
  classFormVisible.value = true
  void nextTick(() => classFormRef.value?.clearValidate())
}

function openClassEdit(rawRow: unknown): void {
  const row = rawRow as ClassificationView
  classFormMode.value = 'edit'
  classEditingId.value = row.id
  classForm.code = row.code
  classForm.name = row.name
  classForm.kind = row.kind || 'CATEGORY'
  classForm.rank = typeof row.rank === 'number' ? row.rank : 0
  classForm.description = row.description ?? ''
  classForm.enabled = row.enabled !== false
  classFormVisible.value = true
  void nextTick(() => classFormRef.value?.clearValidate())
}

async function reloadClassificationSources(): Promise<void> {
  await Promise.all([loadClassificationOptions(), loadClassificationTable()])
  if (detailVisible.value && detail.value) {
    void loadDetail(detail.value.id)
  }
}

async function submitClassForm(): Promise<void> {
  const instance = classFormRef.value
  if (!instance || classSaving.value) {
    return
  }
  const valid = await instance.validate().catch(() => false)
  if (!valid) {
    return
  }
  const payload: ClassificationSavePayload = {
    code: classForm.code.trim(),
    name: classForm.name.trim(),
    kind: classForm.kind,
    rank: Number.isFinite(Number(classForm.rank)) ? Number(classForm.rank) : 0,
    description: classForm.description.trim(),
    enabled: classForm.enabled,
  }
  classSaving.value = true
  try {
    if (classFormMode.value === 'create') {
      await createClassification(payload)
      ElMessage.success('分类分级已创建')
    } else if (classEditingId.value !== null) {
      await updateClassification(classEditingId.value, payload)
      ElMessage.success('分类分级已更新')
    }
    classFormVisible.value = false
    await reloadClassificationSources()
  } catch (error) {
    showErrorMessage(error, '保存分类分级失败')
    if (error instanceof HttpError && error.status === 409) {
      await loadClassificationTable()
    }
  } finally {
    classSaving.value = false
  }
}

async function handleClassDelete(rawRow: unknown): Promise<void> {
  const row = rawRow as ClassificationView
  if (classDeletingId.value !== null) {
    return
  }
  // 确认框前先占用删除锁，避免确认期间重复点击并发删除。
  classDeletingId.value = row.id
  try {
    try {
      await ElMessageBox.confirm(
        `删除分类分级「${row.name}（${row.code}）」后不可恢复；仍被资产或列分配时会被拒绝。确认删除？`,
        '删除分类分级',
        { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    await deleteClassification(row.id)
    ElMessage.success('分类分级已删除')
    if (classPagedItems.value.length === 1 && classPage.value > 1) {
      classPage.value -= 1
    }
    await reloadClassificationSources()
  } catch (error) {
    showErrorMessage(error, '删除分类分级失败')
    if (error instanceof HttpError && error.status === 409) {
      await reloadClassificationSources()
    }
  } finally {
    classDeletingId.value = null
  }
}

/* ---------------- 分类分级分配 ---------------- */

const assignVisible = ref(false)
const assignTargetType = ref<ClassificationTargetType>('ASSET')
const assignTargetId = ref('')
const assignTargetLabel = ref('')
const assignSelected = ref<number[]>([])
const assignLoading = ref(false)
const assignSaving = ref(false)
const assignError = ref('')
const assignOptions = ref<ClassificationView[]>([])
const assignRequest = createLatestRequest()

async function openAssign(
  targetType: ClassificationTargetType,
  targetId: string,
  targetLabel: string,
  current: ClassificationView[] | null | undefined,
): Promise<void> {
  const token = assignRequest.begin()
  assignTargetType.value = targetType
  assignTargetId.value = targetId
  assignTargetLabel.value = targetLabel
  assignSelected.value = Array.isArray(current) ? current.map((item) => item.id) : []
  assignError.value = ''
  assignVisible.value = true
  assignLoading.value = true
  try {
    const [options, assignments] = await Promise.all([
      listClassifications(),
      getClassificationAssignments(targetType, targetId),
    ])
    if (!assignRequest.isCurrent(token)) {
      return
    }
    assignOptions.value = options
    classificationOptions.value = options
    assignSelected.value = assignments.map((item) => item.id)
  } catch (error) {
    if (!assignRequest.isCurrent(token)) {
      return
    }
    assignError.value = errorText(error, '加载分类分级失败')
  } finally {
    if (assignRequest.isCurrent(token)) {
      assignLoading.value = false
    }
  }
}

function isClassificationDisabled(item: ClassificationView): boolean {
  return item.enabled === false && !assignSelected.value.includes(item.id)
}

async function submitAssign(): Promise<void> {
  if (assignSaving.value || assignLoading.value || !assignTargetId.value) {
    return
  }
  assignSaving.value = true
  const targetType = assignTargetType.value
  const targetId = assignTargetId.value
  try {
    const result = await replaceClassificationAssignments({
      targetType,
      targetId,
      classificationIds: [...assignSelected.value],
    })
    if (detail.value) {
      if (targetType === 'ASSET' && detail.value.id === targetId) {
        detail.value = { ...detail.value, classifications: result }
        const row = items.value.find((item) => item.id === targetId)
        if (row) {
          row.classifications = result
        }
      } else if (targetType === 'COLUMN') {
        detail.value = {
          ...detail.value,
          columns: detail.value.columns.map((column) =>
            column.id === targetId ? { ...column, classifications: result } : column,
          ),
        }
      }
    }
    assignVisible.value = false
    ElMessage.success('分类分级已更新')
  } catch (error) {
    showErrorMessage(error, '保存分类分级分配失败')
  } finally {
    assignSaving.value = false
  }
}

/* ---------------- 切换页签时刷新 ---------------- */

watch(activeTab, (tab) => {
  if (tab === 'assets') {
    void loadAssets()
  } else if (tab === 'classifications') {
    void loadClassificationTable()
    void loadClassificationOptions()
  }
})

onMounted(() => {
  if (canAssetRead.value) {
    void loadAssets()
    void loadSourceOptions()
  }
  if (canClassRead.value) {
    void loadClassificationOptions()
    void loadClassificationTable()
  }
})

// 刷新认证信息后若获得读取权限，自动加载对应数据。
watch(canAssetRead, (allowed) => {
  if (allowed) {
    void loadAssets()
    void loadSourceOptions()
  }
})
watch(canClassRead, (allowed) => {
  if (allowed) {
    void loadClassificationOptions()
    void loadClassificationTable()
  }
})
watch(canSourceRead, (allowed) => {
  if (allowed) {
    void loadSourceOptions()
  }
})
</script>

<template>
  <div class="page">
    <el-card shadow="never" class="page-card">
      <el-alert
        v-if="!canAssetRead && !canClassRead"
        title="缺少治理资产与分类分级权限"
        type="warning"
        :closable="false"
        show-icon
      />
      <p v-if="!canAssetRead && !canClassRead" class="no-permission-hint">
        当前账号没有查看资产目录的 governance:asset:read 权限，也没有查看分类分级的
        governance:classification:read 权限。请联系管理员分配权限后刷新认证信息。
      </p>

      <el-tabs v-else v-model="activeTab">
        <el-tab-pane v-if="canAssetRead" label="资产目录" name="assets">
          <div class="page-toolbar">
            <div class="page-toolbar-left">
              <el-input
                v-model="keyword"
                placeholder="搜索编码、名称或物理名"
                clearable
                :prefix-icon="Search"
                class="page-search"
                @keyup.enter="handleAssetSearch"
                @clear="handleAssetSearch"
              />
              <el-select
                v-model="assetTypeFilter"
                placeholder="全部资产类型"
                clearable
                class="filter-select"
                @change="handleAssetSearch"
              >
                <el-option
                  v-for="option in ASSET_TYPE_OPTIONS"
                  :key="option.value"
                  :label="option.label"
                  :value="option.value"
                />
              </el-select>
              <el-select
                v-if="canSourceRead"
                v-model="sourceIdFilter"
                placeholder="全部数据源"
                clearable
                filterable
                class="filter-select-wide"
                @change="handleAssetSearch"
              >
                <el-option
                  v-for="source in sourceOptions"
                  :key="source.id"
                  :label="`${source.name}（${source.code}）`"
                  :value="source.id"
                />
              </el-select>
              <el-select
                v-model="activeFilter"
                placeholder="全部有效性"
                clearable
                class="filter-select"
                @change="handleAssetSearch"
              >
                <el-option label="有效" value="true" />
                <el-option label="已失效" value="false" />
              </el-select>
              <el-select
                v-model="enabledFilter"
                placeholder="全部启停"
                clearable
                class="filter-select"
                @change="handleAssetSearch"
              >
                <el-option label="启用" value="true" />
                <el-option label="停用" value="false" />
              </el-select>
              <el-select
                v-if="canClassRead"
                v-model="classificationIdFilter"
                placeholder="全部分类分级"
                clearable
                filterable
                class="filter-select-wide"
                @change="handleAssetSearch"
              >
                <el-option
                  v-for="item in classificationOptions"
                  :key="item.id"
                  :label="`${item.name}（${item.code}）`"
                  :value="item.id"
                />
              </el-select>
              <el-button type="primary" :icon="Search" @click="handleAssetSearch">查询</el-button>
              <el-button @click="handleAssetReset">重置</el-button>
            </div>
            <div class="page-toolbar-right">
              <el-button :icon="Refresh" :loading="loading" @click="loadAssets">刷新</el-button>
            </div>
          </div>

          <el-alert
            v-if="classificationOptionsError"
            :title="`加载分类分级筛选选项失败：${classificationOptionsError}`"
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

          <el-table
            v-loading="loading"
            :data="items"
            row-key="id"
            empty-text="暂无治理资产；请先在数据源页同步元数据，或在模型与宽表页创建模型"
          >
            <el-table-column type="index" label="#" width="60" :index="rowIndex" />
            <el-table-column label="类型" width="110">
              <template #default="{ row }">
                <el-tag size="small" effect="plain" :type="assetTypeTag(row.assetType)">
                  {{ assetTypeLabel(row.assetType) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="编码" min-width="220" show-overflow-tooltip>
              <template #default="{ row }">
                <span class="code-text">{{ row.code }}</span>
              </template>
            </el-table-column>
            <el-table-column prop="name" label="名称" min-width="140" show-overflow-tooltip />
            <el-table-column label="数据源" min-width="170" show-overflow-tooltip>
              <template #default="{ row }">
                {{ sourceDisplay(row.sourceName, row.sourceCode) }}
              </template>
            </el-table-column>
            <el-table-column prop="schemaName" label="Schema" width="110" show-overflow-tooltip />
            <el-table-column
              prop="physicalName"
              label="物理名"
              min-width="140"
              show-overflow-tooltip
            />
            <el-table-column prop="columnCount" label="列数" width="80" align="right" />
            <el-table-column label="状态" width="140">
              <template #default="{ row }">
                <div class="tag-list">
                  <el-tag size="small" effect="plain" :type="row.enabled ? 'success' : 'info'">
                    {{ row.enabled ? '启用' : '停用' }}
                  </el-tag>
                  <el-tag
                    size="small"
                    effect="plain"
                    :type="row.active === false ? 'danger' : 'success'"
                  >
                    {{ row.active === false ? '已失效' : '有效' }}
                  </el-tag>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="分类分级" min-width="160">
              <template #default="{ row }">
                <div v-if="(row.classifications ?? []).length > 0" class="tag-list">
                  <el-tag
                    v-for="item in (row.classifications ?? []).slice(0, 3)"
                    :key="item.id"
                    size="small"
                    effect="plain"
                    :type="classificationKindTag(item.kind)"
                  >
                    {{ item.name }}
                  </el-tag>
                  <el-tooltip
                    v-if="(row.classifications ?? []).length > 3"
                    :content="classificationNames(row.classifications, 3)"
                    placement="top"
                  >
                    <el-tag size="small" effect="plain" type="info">
                      +{{ (row.classifications ?? []).length - 3 }}
                    </el-tag>
                  </el-tooltip>
                </div>
                <span v-else class="muted-text">未分配</span>
              </template>
            </el-table-column>
            <el-table-column label="最近发现" width="170">
              <template #default="{ row }">{{ formatDateTime(row.lastSeenAt) }}</template>
            </el-table-column>
            <el-table-column label="操作" width="150" fixed="right">
              <template #default="{ row }">
                <div class="row-actions">
                  <el-button link type="primary" :icon="View" @click="openDetail(row)">
                    详情
                  </el-button>
                  <el-button
                    v-if="canAssetUpdate"
                    link
                    type="primary"
                    :icon="Edit"
                    @click="openAssetEdit(row)"
                  >
                    编辑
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
              @size-change="handleAssetSizeChange"
              @current-change="handleAssetCurrentChange"
            />
          </div>
        </el-tab-pane>

        <el-tab-pane v-if="canClassRead" label="分类分级" name="classifications">
          <div class="page-toolbar">
            <div class="page-toolbar-left">
              <el-select
                v-model="classKindFilter"
                placeholder="全部类型"
                clearable
                class="filter-select"
                @change="handleClassSearch"
              >
                <el-option
                  v-for="option in CLASSIFICATION_KIND_OPTIONS"
                  :key="option.value"
                  :label="option.label"
                  :value="option.value"
                />
              </el-select>
              <el-select
                v-model="classEnabledFilter"
                placeholder="全部状态"
                clearable
                class="filter-select"
                @change="handleClassSearch"
              >
                <el-option label="启用" value="true" />
                <el-option label="停用" value="false" />
              </el-select>
              <el-button type="primary" :icon="Search" @click="handleClassSearch">查询</el-button>
              <el-button @click="handleClassReset">重置</el-button>
              <span class="muted-text">分类分级仅作元数据，不在此处强制权限</span>
            </div>
            <div class="page-toolbar-right">
              <el-button :icon="Refresh" :loading="classLoading" @click="loadClassificationTable">
                刷新
              </el-button>
              <el-button v-if="canClassManage" type="primary" :icon="Plus" @click="openClassCreate">
                新建分类分级
              </el-button>
            </div>
          </div>

          <el-alert
            v-if="classError"
            :title="classError"
            type="error"
            :closable="false"
            show-icon
            class="load-alert"
          />

          <el-table
            v-loading="classLoading"
            :data="classPagedItems"
            row-key="id"
            empty-text="暂无分类分级"
          >
            <el-table-column type="index" label="#" width="60" :index="classRowIndex" />
            <el-table-column label="编码" width="130" show-overflow-tooltip>
              <template #default="{ row }">
                <span class="code-text">{{ row.code }}</span>
              </template>
            </el-table-column>
            <el-table-column prop="name" label="名称" min-width="140" show-overflow-tooltip />
            <el-table-column label="类型" width="120">
              <template #default="{ row }">
                <el-tag size="small" effect="plain" :type="classificationKindTag(row.kind)">
                  {{ classificationKindLabel(row.kind) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="rank" label="权重/排序" width="100" align="right" />
            <el-table-column label="描述" min-width="220" show-overflow-tooltip>
              <template #default="{ row }">{{ row.description || '—' }}</template>
            </el-table-column>
            <el-table-column label="启用" width="90" align="center">
              <template #default="{ row }">
                <el-tag size="small" effect="plain" :type="row.enabled ? 'success' : 'info'">
                  {{ row.enabled ? '启用' : '停用' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="更新时间" width="170">
              <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
            </el-table-column>
            <el-table-column label="操作" width="150" fixed="right">
              <template #default="{ row }">
                <div class="row-actions">
                  <el-button
                    v-if="canClassManage"
                    link
                    type="primary"
                    :icon="Edit"
                    @click="openClassEdit(row)"
                  >
                    编辑
                  </el-button>
                  <el-button
                    v-if="canClassManage"
                    link
                    type="danger"
                    :icon="Delete"
                    @click="handleClassDelete(row)"
                  >
                    删除
                  </el-button>
                  <span v-if="!canClassManage" class="muted-text">—</span>
                </div>
              </template>
            </el-table-column>
          </el-table>

          <div class="page-pager">
            <el-pagination
              v-model:current-page="classPage"
              v-model:page-size="classSize"
              :total="classTotal"
              :page-sizes="[10, 20, 50]"
              background
              layout="total, sizes, prev, pager, next"
              @size-change="handleClassSizeChange"
            />
          </div>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- 资产详情抽屉 -->
    <el-drawer
      v-model="detailVisible"
      :title="detail ? `资产详情 · ${detail.name}` : '资产详情'"
      size="80%"
      destroy-on-close
      @closed="handleDetailClosed"
    >
      <el-alert
        v-if="detailError"
        :title="detailError"
        type="error"
        :closable="false"
        show-icon
        class="load-alert"
      />
      <div v-loading="detailLoading" class="detail-body">
        <template v-if="detail">
          <div class="detail-head">
            <div class="detail-head-left">
              <el-tag effect="plain" :type="assetTypeTag(detail.assetType)">
                {{ assetTypeLabel(detail.assetType) }}
              </el-tag>
              <span class="detail-name">{{ detail.name }}</span>
              <span class="code-text detail-code">{{ detail.code }}</span>
              <el-tag size="small" effect="plain" :type="detail.enabled ? 'success' : 'info'">
                {{ detail.enabled ? '启用' : '停用' }}
              </el-tag>
              <el-tag
                size="small"
                effect="plain"
                :type="detail.active === false ? 'danger' : 'success'"
              >
                {{ detail.active === false ? '已失效' : '有效' }}
              </el-tag>
            </div>
            <el-button
              v-if="canAssetUpdate"
              type="primary"
              plain
              :icon="Edit"
              @click="openAssetEdit(detail)"
            >
              编辑资产
            </el-button>
          </div>

          <el-descriptions :column="2" border class="detail-desc">
            <el-descriptions-item label="资产 ID">
              <span class="code-text">{{ detail.id }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="数据源">
              {{ sourceDisplay(detail.sourceName, detail.sourceCode) }}
            </el-descriptions-item>
            <el-descriptions-item label="Schema">
              {{ detail.schemaName || '—' }}
            </el-descriptions-item>
            <el-descriptions-item label="物理名">
              {{ detail.physicalName || '—' }}
            </el-descriptions-item>
            <el-descriptions-item label="源端类型">
              {{ detail.sourceType || '—' }}
            </el-descriptions-item>
            <el-descriptions-item label="列数">
              {{ detail.columnCount ?? (detail.columns ? detail.columns.length : 0) }}
            </el-descriptions-item>
            <el-descriptions-item label="业务描述" :span="2">
              {{ detail.description || '—' }}
            </el-descriptions-item>
            <el-descriptions-item label="源端注释" :span="2">
              {{ detail.sourceComment || '—' }}
            </el-descriptions-item>
            <el-descriptions-item label="目标数据源 ID">
              {{ detail.targetSourceId ?? '—' }}
            </el-descriptions-item>
            <el-descriptions-item label="目标表名">
              {{ detail.targetTableName || '—' }}
            </el-descriptions-item>
            <el-descriptions-item v-if="detail.definitionSql" label="定义 SQL" :span="2">
              <pre class="sql-block">{{ detail.definitionSql }}</pre>
            </el-descriptions-item>
            <el-descriptions-item label="最近发现">
              {{ formatDateTime(detail.lastSeenAt) }}
            </el-descriptions-item>
            <el-descriptions-item label="更新时间">
              {{ formatDateTime(detail.updatedAt) }}
            </el-descriptions-item>
          </el-descriptions>

          <div class="detail-section">
            <div class="section-head">
              <span class="section-title">资产分类分级</span>
              <el-button
                v-if="canClassManage && canClassRead"
                size="small"
                type="primary"
                plain
                :icon="PriceTag"
                @click="
                  openAssign(
                    'ASSET',
                    detail.id,
                    `资产：${detail.name}（${detail.code}）`,
                    detail.classifications,
                  )
                "
              >
                分配分类分级
              </el-button>
            </div>
            <div class="tag-list">
              <el-tag
                v-for="item in detail.classifications ?? []"
                :key="item.id"
                effect="plain"
                :type="classificationKindTag(item.kind)"
              >
                {{ item.name }}（{{ item.code }}）
              </el-tag>
              <span v-if="(detail.classifications ?? []).length === 0" class="muted-text">
                未分配分类分级
              </span>
            </div>
            <div
              v-if="canClassManage && !canClassRead"
              class="muted-text"
            >
              需要 governance:classification:read 权限才能加载分类分级选项并分配。
            </div>
          </div>

          <el-tabs v-model="detailTab">
            <el-tab-pane :label="`列（${(detail.columns ?? []).length}）`" name="columns">
              <el-table
                :data="detail.columns ?? []"
                row-key="id"
                empty-text="暂无列元数据"
                class="detail-table"
              >
                <el-table-column label="名称" min-width="140" show-overflow-tooltip>
                  <template #default="{ row }">
                    <span class="code-text">{{ row.name }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="物理名" min-width="130" show-overflow-tooltip>
                  <template #default="{ row }">{{ row.physicalName || '—' }}</template>
                </el-table-column>
                <el-table-column label="类型" width="130" show-overflow-tooltip>
                  <template #default="{ row }">
                    <span class="code-text">{{ row.dataType || '—' }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="可空" width="70" align="center">
                  <template #default="{ row }">
                    {{
                      row.nullable === null || row.nullable === undefined
                        ? '—'
                        : row.nullable
                          ? '是'
                          : '否'
                    }}
                  </template>
                </el-table-column>
                <el-table-column label="默认值" min-width="110" show-overflow-tooltip>
                  <template #default="{ row }">{{ row.defaultValue || '—' }}</template>
                </el-table-column>
                <el-table-column label="表达式" min-width="140" show-overflow-tooltip>
                  <template #default="{ row }">
                    <span class="code-text">{{ row.expression || '—' }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="源端注释" min-width="140" show-overflow-tooltip>
                  <template #default="{ row }">{{ row.sourceComment || '—' }}</template>
                </el-table-column>
                <el-table-column label="描述" min-width="140" show-overflow-tooltip>
                  <template #default="{ row }">{{ row.description || '—' }}</template>
                </el-table-column>
                <el-table-column label="状态" width="80" align="center">
                  <template #default="{ row }">
                    <el-tag
                      size="small"
                      effect="plain"
                      :type="row.active === false ? 'danger' : 'success'"
                    >
                      {{ row.active === false ? '失效' : '有效' }}
                    </el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="分类分级" min-width="200">
                  <template #default="{ row }">
                    <div class="tag-list">
                      <el-tag
                        v-for="item in row.classifications ?? []"
                        :key="item.id"
                        size="small"
                        effect="plain"
                        :type="classificationKindTag(item.kind)"
                      >
                        {{ item.name }}
                      </el-tag>
                      <span v-if="(row.classifications ?? []).length === 0" class="muted-text">
                        未分配
                      </span>
                      <el-button
                        v-if="canClassManage && canClassRead"
                        link
                        type="primary"
                        size="small"
                        :icon="PriceTag"
                        @click="
                          openAssign(
                            'COLUMN',
                            row.id,
                            `列：${detail.name}.${row.name}`,
                            row.classifications,
                          )
                        "
                      >
                        分配
                      </el-button>
                    </div>
                  </template>
                </el-table-column>
              </el-table>
            </el-tab-pane>
            <el-tab-pane :label="`索引（${(detail.indexes ?? []).length}）`" name="indexes">
              <el-table
                :data="detail.indexes ?? []"
                row-key="name"
                empty-text="暂无主键/索引元数据"
                class="detail-table"
              >
                <el-table-column prop="name" label="索引名称" min-width="180" show-overflow-tooltip />
                <el-table-column label="类型" width="120">
                  <template #default="{ row }">
                    <el-tag v-if="row.primaryKey" size="small" effect="plain" type="warning">
                      主键
                    </el-tag>
                    <el-tag v-else size="small" effect="plain" type="info">索引</el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="唯一" width="90" align="center">
                  <template #default="{ row }">
                    <el-tag v-if="row.unique" size="small" effect="plain" type="success">是</el-tag>
                    <span v-else class="muted-text">否</span>
                  </template>
                </el-table-column>
                <el-table-column label="列" min-width="240">
                  <template #default="{ row }">
                    <div class="tag-list">
                      <el-tag
                        v-for="columnName in row.columnNames ?? []"
                        :key="columnName"
                        size="small"
                        effect="plain"
                        type="info"
                      >
                        {{ columnName }}
                      </el-tag>
                      <span v-if="(row.columnNames ?? []).length === 0" class="muted-text">—</span>
                    </div>
                  </template>
                </el-table-column>
              </el-table>
            </el-tab-pane>
          </el-tabs>
        </template>
        <el-empty v-else-if="!detailLoading && !detailError" description="暂无资产详情" />
      </div>
    </el-drawer>

    <!-- 编辑资产 -->
    <el-dialog
      v-model="assetEditVisible"
      title="编辑资产"
      width="560px"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <el-form
        ref="assetEditRef"
        v-loading="assetEditLoading"
        :model="assetEditForm"
        :rules="assetEditRules"
        label-position="top"
        @submit.prevent
      >
        <el-form-item label="资产名称" prop="name">
          <el-input v-model="assetEditForm.name" maxlength="256" placeholder="业务名称" />
        </el-form-item>
        <el-form-item label="业务描述">
          <el-input
            v-model="assetEditForm.description"
            type="textarea"
            :rows="3"
            maxlength="1024"
            show-word-limit
            placeholder="业务说明；源端注释仍由同步维护在 sourceComment"
          />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="assetEditForm.enabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="assetEditVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="assetEditSaving"
          :disabled="assetEditLoading"
          @click="submitAssetEdit"
        >
          保存
        </el-button>
      </template>
    </el-dialog>

    <!-- 新建 / 编辑分类分级 -->
    <el-dialog
      v-model="classFormVisible"
      :title="classIsEdit ? '编辑分类分级' : '新建分类分级'"
      width="560px"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <el-form
        ref="classFormRef"
        :model="classForm"
        :rules="classRules"
        label-position="top"
        @submit.prevent
      >
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="编码" prop="code">
              <el-input
                v-model="classForm.code"
                placeholder="全局唯一，如 CAT_PERSONAL"
                maxlength="64"
                autocomplete="off"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="名称" prop="name">
              <el-input v-model="classForm.name" placeholder="如：个人信息" maxlength="128" />
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="类型" prop="kind">
              <el-select v-model="classForm.kind" class="full-width" placeholder="请选择类型">
                <el-option
                  v-for="option in CLASSIFICATION_KIND_OPTIONS"
                  :key="option.value"
                  :label="option.label"
                  :value="option.value"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="权重/排序">
              <el-input-number
                v-model="classForm.rank"
                class="full-width"
                :min="0"
                :max="9999"
                controls-position="right"
              />
              <div class="form-hint">敏感级别数值越大越敏感；L1–L4 由迁移种子预置</div>
            </el-form-item>
          </el-col>
        </el-row>
        <el-form-item label="描述">
          <el-input
            v-model="classForm.description"
            type="textarea"
            :rows="2"
            maxlength="512"
            show-word-limit
            placeholder="可选，说明分类分级用途"
          />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="classForm.enabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="classFormVisible = false">取消</el-button>
        <el-button type="primary" :loading="classSaving" @click="submitClassForm">
          {{ classIsEdit ? '保存' : '创建' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 分配分类分级 -->
    <el-dialog
      v-model="assignVisible"
      title="分配分类分级"
      width="640px"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <p class="dialog-desc">
        目标：{{ assignTargetLabel || assignTargetId }}。提交时会整体替换该目标当前的分类分级，
        取消勾选即移除；分类分级只作元数据，不做权限强制。
      </p>
      <el-alert
        v-if="assignError"
        :title="assignError"
        type="error"
        :closable="false"
        show-icon
        class="load-alert"
      />
      <div v-loading="assignLoading" class="assign-panel">
        <template v-if="!assignLoading && assignOptions.length === 0 && !assignError">
          <span class="muted-text">暂无可分配的分类分级，请先在“分类分级”页签创建。</span>
        </template>
        <div v-for="kind in CLASSIFICATION_KIND_OPTIONS" :key="kind.value" class="assign-group">
          <div class="assign-group-title">{{ kind.label }}</div>
          <el-checkbox-group v-if="assignOptions.some((item) => item.kind === kind.value)" v-model="assignSelected">
            <el-checkbox
              v-for="item in assignOptions.filter((option) => option.kind === kind.value)"
              :key="item.id"
              :value="item.id"
              :disabled="isClassificationDisabled(item)"
              class="assign-checkbox"
            >
              {{ item.name }}（{{ item.code }}）<span class="muted-text">权重 {{ item.rank }}</span>
              <span v-if="item.enabled === false" class="muted-text">（已停用）</span>
            </el-checkbox>
          </el-checkbox-group>
        </div>
        <div v-if="!assignLoading && assignOptions.some((item) => item.kind !== 'CATEGORY' && item.kind !== 'LEVEL')" class="assign-group">
          <div class="assign-group-title">其他</div>
          <el-checkbox-group v-model="assignSelected">
            <el-checkbox
              v-for="item in assignOptions.filter((option) => option.kind !== 'CATEGORY' && option.kind !== 'LEVEL')"
              :key="item.id"
              :value="item.id"
              :disabled="isClassificationDisabled(item)"
              class="assign-checkbox"
            >
              {{ item.name }}（{{ item.code }}）
            </el-checkbox>
          </el-checkbox-group>
        </div>
      </div>
      <template #footer>
        <el-button @click="assignVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="assignSaving"
          :disabled="assignLoading || !!assignError"
          @click="submitAssign"
        >
          保存分配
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
  width: 210px;
}

.tag-list {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 2px;
}

.detail-body {
  min-height: 200px;
}

.detail-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 14px;
}

.detail-head-left {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.detail-name {
  font-size: 16px;
  font-weight: 600;
}

.detail-code {
  color: var(--el-text-color-secondary);
}

.detail-desc {
  margin-bottom: 16px;
}

.detail-section {
  margin-bottom: 16px;
  padding: 12px 14px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
}

.section-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
}

.section-title {
  font-size: 14px;
  font-weight: 600;
}

.sql-block {
  max-height: 200px;
  margin: 0;
  overflow: auto;
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  font-size: 12px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-word;
}

.detail-table {
  width: 100%;
}

.assign-panel {
  min-height: 120px;
}

.assign-group {
  margin-bottom: 14px;
}

.assign-group-title {
  margin-bottom: 6px;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  font-weight: 600;
}

.assign-checkbox {
  display: inline-flex;
  margin-right: 16px;
}
</style>
