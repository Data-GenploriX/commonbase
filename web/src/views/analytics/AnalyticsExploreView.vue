<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { ArrowLeft, ArrowRight, Download, Plus, Refresh, Search, Tickets } from '@element-plus/icons-vue'

import {
  createTemplate,
  exportDatasetCsv,
  getDataset,
  listDatasets,
  listTemplates,
  queryDataset,
  updateTemplate,
} from '@/api/analytics'
import { HttpError } from '@/api/http'
import QueryDesigner from '@/components/QueryDesigner.vue'
import { useAuth } from '@/stores/auth'
import type {
  DatasetDetailView,
  DatasetFieldView,
  DatasetView,
  QueryDefinition,
  QueryResultView,
  QueryTemplateView,
} from '@/types/analytics'
import { errorText, showErrorMessage } from '@/utils/feedback'
import { formatDateTime } from '@/utils/format'
import { createLatestRequest, runLatest } from '@/utils/latestRequest'
import {
  buildApiFilters,
  buildTableRows,
  formatCellValue,
  hasHiddenFields,
  isSameQueryDefinition,
  normalizeQueryDefinition,
  normalizeQueryResult,
  queryDefinitionSummary,
  validateFilterRows,
} from '@/utils/analytics'

const auth = useAuth()

const canDatasetRead = computed(() => auth.hasPermission('analytics:dataset:read'))
const canQuery = computed(() => auth.hasPermission('analytics:dataset:query'))
const canExport = computed(() => auth.hasPermission('analytics:dataset:export'))
const canTemplateRead = computed(() => auth.hasPermission('analytics:template:read'))
const canTemplateManage = computed(() => auth.hasPermission('analytics:template:manage'))
/** 方案编辑权限与查询/模板权限解耦：dataset:query 可编辑并查询，template:manage 可编辑并保存模板；仅 dataset:read 时只读查看。 */
const canEditScheme = computed(() => canQuery.value || canTemplateManage.value)

/* ---------------- 数据集选择 ---------------- */

const datasetOptions = ref<DatasetView[]>([])
const datasetsLoading = ref(false)
const datasetsError = ref('')
const selectedDatasetId = ref('')
const datasetOptionsRequest = createLatestRequest()

async function loadDatasetOptions(): Promise<void> {
  if (!canDatasetRead.value) {
    return
  }
  await runLatest(
    datasetOptionsRequest,
    {
      onStart: () => {
        datasetsLoading.value = true
        datasetsError.value = ''
      },
      onSuccess: (result) => {
        datasetOptions.value = Array.isArray(result.items) ? result.items : []
      },
      onError: (error) => {
        datasetsError.value = errorText(error, '加载数据集列表失败')
        datasetOptions.value = []
      },
      onSettled: () => {
        datasetsLoading.value = false
      },
    },
    () => listDatasets({ page: 1, size: 200 }),
  )
}

const selectedDatasetOption = computed<DatasetView | null>(
  () => datasetOptions.value.find((item) => item.id === selectedDatasetId.value) ?? null,
)

/* ---------------- 数据集详情/字段 ---------------- */

const datasetDetail = ref<DatasetDetailView | null>(null)
const datasetLoading = ref(false)
const datasetError = ref('')
let datasetSeq = 0
let querySeq = 0

const definition = ref<QueryDefinition>({ fields: [], filters: [], sort: [] })

function normalizeDetail(raw: DatasetDetailView): DatasetDetailView {
  return { ...raw, fields: Array.isArray(raw.fields) ? raw.fields : [] }
}

async function loadDatasetDetail(datasetId: string): Promise<void> {
  const seq = ++datasetSeq
  querySeq += 1
  resultLoading.value = false
  datasetLoading.value = true
  datasetError.value = ''
  datasetDetail.value = null
  try {
    const response = await getDataset(datasetId)
    if (seq !== datasetSeq) {
      return
    }
    const detail = normalizeDetail(response)
    datasetDetail.value = detail
    definition.value = {
      fields: detail.fields.map((field) => field.id),
      filters: [],
      sort: [],
    }
    result.value = null
    resultError.value = ''
    queryPage.value = 1
    loadedTemplate.value = null
    lastExportMaxRows.value = null
  } catch (error) {
    if (seq !== datasetSeq) {
      return
    }
    datasetError.value = errorText(error, '加载数据集详情失败')
    datasetDetail.value = null
  } finally {
    if (seq === datasetSeq) {
      datasetLoading.value = false
    }
  }
}

watch(selectedDatasetId, (value) => {
  if (value) {
    void loadDatasetDetail(value)
  } else {
    datasetSeq += 1
    querySeq += 1
    resultLoading.value = false
    datasetDetail.value = null
    datasetError.value = ''
    datasetLoading.value = false
    definition.value = { fields: [], filters: [], sort: [] }
    result.value = null
    resultError.value = ''
    loadedTemplate.value = null
    lastExportMaxRows.value = null
  }
})

const fields = computed<DatasetFieldView[]>(() => datasetDetail.value?.fields ?? [])
const hiddenFieldCount = computed(() => {
  const detail = datasetDetail.value
  if (!detail || !hasHiddenFields(detail)) {
    return 0
  }
  return Math.max(0, (detail.fieldCount ?? 0) - (detail.fields?.length ?? 0))
})
const maskedFieldCount = computed(
  () => fields.value.filter((field) => field.masked === true).length,
)
const datasetDisabled = computed(
  () => datasetDetail.value?.enabled === false || selectedDatasetOption.value?.enabled === false,
)

/* ---------------- 查询与结果 ---------------- */

const result = ref<QueryResultView | null>(null)
const resultLoading = ref(false)
const resultError = ref('')
const queryPage = ref(1)
const querySize = ref(50)
const exporting = ref(false)
const lastExportMaxRows = ref<number | null>(null)

const exportLimitText = computed(() => {
  const limit = lastExportMaxRows.value
  if (limit !== null) {
    return `CSV 最多导出 ${limit} 行，超出请缩小筛选范围（超出上限的行不会进入 CSV）`
  }
  return 'CSV 最多导出 1000 行，超出请缩小筛选范围（上限以响应头 X-Export-Max-Rows 为准）'
})

const pageSizeOptions = [20, 50, 100, 200]

const tableColumns = computed(() =>
  (result.value?.columns ?? []).map((column, index) => ({
    ...column,
    prop: `c${index}`,
  })),
)
const tableRows = computed(() => buildTableRows(result.value?.rows ?? []))
const hasResult = computed(() => result.value !== null)
const canGoNext = computed(
  () =>
    hasResult.value &&
    result.value?.truncated === true &&
    (result.value?.rows?.length ?? 0) > 0 &&
    !resultLoading.value,
)

function fieldTypeSources(): Array<{ id: string; dataType?: string | null }> {
  return fields.value.map((field) => ({ id: field.id, dataType: field.dataType }))
}

/** 校验并构造查询/导出共用的请求片段；返回 null 表示校验失败。 */
function buildQueryParts(): {
  fields: string[]
  filters: ReturnType<typeof buildApiFilters>
  sort: QueryDefinition['sort']
} | null {
  if (!datasetDetail.value) {
    ElMessage.warning('请先选择数据集')
    return null
  }
  if (definition.value.fields.length === 0) {
    ElMessage.error('请至少选择一个查询字段')
    return null
  }
  const filterError = validateFilterRows(definition.value.filters)
  if (filterError) {
    ElMessage.error(filterError)
    return null
  }
  const sort = definition.value.sort.filter((item) => !!item.fieldId)
  const filters = buildApiFilters(definition.value.filters, fieldTypeSources())
  return {
    fields: [...definition.value.fields],
    filters,
    sort: sort.map((item) => ({ fieldId: item.fieldId, direction: item.direction })),
  }
}

async function submitQuery(targetPage = 1): Promise<void> {
  if (!canQuery.value || !selectedDatasetId.value) {
    return
  }
  if (datasetDisabled.value) {
    ElMessage.warning('数据集已停用，无法查询')
    return
  }
  const parts = buildQueryParts()
  if (!parts) {
    return
  }
  const datasetId = selectedDatasetId.value
  const seq = ++querySeq
  resultLoading.value = true
  resultError.value = ''
  try {
    const response = await queryDataset(datasetId, {
      ...parts,
      page: targetPage,
      size: querySize.value,
    })
    if (seq !== querySeq || selectedDatasetId.value !== datasetId) {
      return
    }
    const normalized = normalizeQueryResult(response)
    result.value = normalized
    queryPage.value = normalized.page || targetPage
    if (normalized.size > 0) {
      querySize.value = normalized.size
    }
  } catch (error) {
    if (seq !== querySeq || selectedDatasetId.value !== datasetId) {
      return
    }
    result.value = null
    resultError.value = errorText(error, '查询失败')
  } finally {
    if (seq === querySeq) {
      resultLoading.value = false
    }
  }
}

function handleQuery(): void {
  void submitQuery(1)
}

function goPrevPage(): void {
  if (queryPage.value <= 1 || resultLoading.value) {
    return
  }
  void submitQuery(queryPage.value - 1)
}

function goNextPage(): void {
  if (!canGoNext.value) {
    return
  }
  void submitQuery(queryPage.value + 1)
}

function handleQuerySizeChange(): void {
  queryPage.value = 1
  if (hasResult.value) {
    void submitQuery(1)
  }
}

async function handleExport(): Promise<void> {
  if (!canExport.value || !selectedDatasetId.value) {
    return
  }
  if (datasetDisabled.value) {
    ElMessage.warning('数据集已停用，无法导出')
    return
  }
  const parts = buildQueryParts()
  if (!parts) {
    return
  }
  exporting.value = true
  try {
    const downloaded = await exportDatasetCsv(selectedDatasetId.value, parts)
    // X-Export-Max-Rows 仅用于提示上限，导出成功与否只看响应是否 2xx。
    lastExportMaxRows.value = downloaded.maxRows
    ElMessage.success(
      downloaded.maxRows !== null
        ? `CSV 导出已开始：${downloaded.filename}（最多 ${downloaded.maxRows} 行，超出部分未导出）`
        : `CSV 导出已开始：${downloaded.filename}`,
    )
  } catch (error) {
    showErrorMessage(error, '导出 CSV 失败')
  } finally {
    exporting.value = false
  }
}

/* ---------------- 加载查询模板 ---------------- */

const loadedTemplate = ref<QueryTemplateView | null>(null)
const loadDialogVisible = ref(false)
const templateKeyword = ref('')
const templatePage = ref(1)
const templateSize = ref(10)
const templateTotal = ref(0)
const templateItems = ref<QueryTemplateView[]>([])
const templateLoading = ref(false)
const templateError = ref('')
const templatesRequest = createLatestRequest()

async function loadTemplateList(): Promise<void> {
  if (!canTemplateRead.value || !selectedDatasetId.value) {
    return
  }
  const datasetId = selectedDatasetId.value
  await runLatest(
    templatesRequest,
    {
      onStart: () => {
        templateLoading.value = true
        templateError.value = ''
      },
      onSuccess: (response) => {
        if (selectedDatasetId.value !== datasetId) {
          return
        }
        templateItems.value = Array.isArray(response.items) ? response.items : []
        templateTotal.value =
          typeof response.total === 'number' ? response.total : templateItems.value.length
        if (typeof response.page === 'number' && response.page > 0) {
          templatePage.value = response.page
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
        datasetId,
        keyword: templateKeyword.value.trim() || undefined,
        page: templatePage.value,
        size: templateSize.value,
      }),
  )
}

function openLoadDialog(): void {
  if (!canTemplateRead.value) {
    return
  }
  if (!selectedDatasetId.value) {
    ElMessage.warning('请先选择数据集')
    return
  }
  templateKeyword.value = ''
  templatePage.value = 1
  templateItems.value = []
  templateTotal.value = 0
  templateError.value = ''
  loadDialogVisible.value = true
  void loadTemplateList()
}

function handleTemplateSearch(): void {
  templatePage.value = 1
  void loadTemplateList()
}

function handleTemplatePageChange(): void {
  void loadTemplateList()
}

function applyTemplate(rawTemplate: unknown): void {
  const template = rawTemplate as QueryTemplateView
  const definitionValue = normalizeQueryDefinition(template.definition as unknown)
  const visible = new Set(fields.value.map((field) => field.id))
  const droppedFields = definitionValue.fields.filter((fieldId) => !visible.has(fieldId))
  const droppedFilters = definitionValue.filters.filter((filter) => !visible.has(filter.fieldId))
  const droppedSort = definitionValue.sort.filter((sort) => !visible.has(sort.fieldId))
  definition.value = {
    fields: definitionValue.fields.filter((fieldId) => visible.has(fieldId)),
    filters: definitionValue.filters.filter((filter) => visible.has(filter.fieldId)),
    sort: definitionValue.sort.filter((sort) => visible.has(sort.fieldId)),
  }
  loadedTemplate.value = template
  result.value = null
  resultError.value = ''
  queryPage.value = 1
  loadDialogVisible.value = false
  const dropped = droppedFields.length + droppedFilters.length + droppedSort.length
  if (dropped > 0) {
    ElMessage.warning(
      `已加载模板「${template.name}」；${dropped} 项引用的字段当前不可见，已忽略`,
    )
  } else {
    ElMessage.success(`已加载模板「${template.name}」`)
  }
  if (definition.value.fields.length === 0) {
    ElMessage.error('模板中的字段当前均不可见，请重新选择字段')
  }
}

/* ---------------- 保存查询模板 ---------------- */

const saveDialogVisible = ref(false)
const saveFormRef = ref<FormInstance>()
const saveSaving = ref(false)
const saveForm = reactive<{
  mode: 'create' | 'update'
  name: string
  description: string
}>({
  mode: 'create',
  name: '',
  description: '',
})

const saveRules: FormRules = {
  name: [
    { required: true, message: '请输入模板名称', trigger: 'blur' },
    { max: 256, message: '模板名称不超过 256 个字符', trigger: 'blur' },
  ],
}

function openSaveDialog(): void {
  if (!canTemplateManage.value) {
    return
  }
  if (!selectedDatasetId.value) {
    ElMessage.warning('请先选择数据集')
    return
  }
  const parts = buildQueryParts()
  if (!parts) {
    return
  }
  const template = loadedTemplate.value
  saveForm.mode = template ? 'update' : 'create'
  saveForm.name = template?.name ?? ''
  saveForm.description = template?.description ?? ''
  saveDialogVisible.value = true
}

function handleSaveModeChange(): void {
  const template = loadedTemplate.value
  if (!template) {
    saveForm.mode = 'create'
    return
  }
  if (saveForm.mode === 'update') {
    saveForm.name = template.name
    saveForm.description = template.description ?? ''
  } else if (saveForm.name === template.name) {
    saveForm.name = ''
    saveForm.description = ''
  }
}

async function submitSaveTemplate(): Promise<void> {
  const instance = saveFormRef.value
  const datasetId = selectedDatasetId.value
  if (!instance || !datasetId || saveSaving.value) {
    return
  }
  const valid = await instance.validate().catch(() => false)
  if (!valid) {
    return
  }
  const parts = buildQueryParts()
  if (!parts) {
    return
  }
  const nextDefinition: QueryDefinition = {
    fields: parts.fields,
    filters: parts.filters,
    sort: parts.sort,
  }
  if (nextDefinition.fields.length === 0) {
    ElMessage.error('查询方案至少需要选择一个字段')
    return
  }
  const name = saveForm.name.trim()
  const description = saveForm.description.trim()
  const template = loadedTemplate.value
  const updateMode = saveForm.mode === 'update' && template !== null
  let definitionChanged = true
  if (updateMode) {
    definitionChanged = !isSameQueryDefinition(nextDefinition, template.definition)
    if (definitionChanged && hiddenFieldCount.value > 0) {
      ElMessage.error(
        '当前数据集存在对你隐藏的字段，后端返回的模板方案已按 QUERY 权限过滤；直接更新会丢失不可见字段的配置。请选择“另存为新模板”，或保持查询方案不变仅更新模板名称/描述。',
      )
      return
    }
  }
  saveSaving.value = true
  try {
    if (updateMode && template) {
      const payload: { name: string; description: string; definition?: QueryDefinition } = {
        name,
        description,
      }
      if (definitionChanged) {
        payload.definition = nextDefinition
      }
      const saved = await updateTemplate(template.id, payload)
      loadedTemplate.value = saved
      ElMessage.success(definitionChanged ? '查询模板已更新' : '查询模板信息已更新')
    } else {
      const saved = await createTemplate({
        datasetId,
        name,
        description,
        definition: nextDefinition,
      })
      loadedTemplate.value = saved
      ElMessage.success('查询模板已保存')
    }
    saveDialogVisible.value = false
  } catch (error) {
    showErrorMessage(error, '保存查询模板失败')
    if (error instanceof HttpError && error.status === 409) {
      ElMessage.warning('同一数据集下模板名称不能重复，请修改模板名称')
    }
  } finally {
    saveSaving.value = false
  }
}

onMounted(() => {
  if (canDatasetRead.value) {
    void loadDatasetOptions()
  }
})

// 刷新认证信息后若获得数据集读取权限，自动加载数据集选项。
watch(canDatasetRead, (allowed) => {
  if (allowed) {
    void loadDatasetOptions()
  }
})
</script>

<template>
  <div class="page">
    <el-card shadow="never" class="page-card">
      <el-alert
        v-if="!canDatasetRead"
        title="缺少 analytics:dataset:read 权限"
        type="warning"
        :closable="false"
        show-icon
      />
      <p v-if="!canDatasetRead" class="no-permission-hint">
        当前账号没有查看数据集的权限，页面不会请求数据集列表。请联系管理员分配
        analytics:dataset:read 与 analytics:dataset:query 权限后重试。
      </p>

      <template v-if="canDatasetRead">
        <div class="page-toolbar">
          <div class="page-toolbar-left">
            <el-select
              v-model="selectedDatasetId"
              class="dataset-select"
              filterable
              clearable
              :loading="datasetsLoading"
              placeholder="选择数据集"
            >
              <el-option
                v-for="dataset in datasetOptions"
                :key="dataset.id"
                :label="`${dataset.name}（${dataset.code}）${dataset.enabled ? '' : ' · 停用'}`"
                :value="dataset.id"
              />
            </el-select>
            <el-button :icon="Refresh" :loading="datasetsLoading" @click="loadDatasetOptions">
              刷新数据集
            </el-button>
            <el-tag
              v-if="selectedDatasetOption"
              size="small"
              effect="plain"
              :type="selectedDatasetOption.enabled ? 'success' : 'info'"
            >
              {{ selectedDatasetOption.enabled ? '启用' : '停用' }}
            </el-tag>
            <span v-if="selectedDatasetOption" class="muted-text">
              基座：{{ selectedDatasetOption.assetName || '—' }} · 字段 {{ selectedDatasetOption.fieldCount }}
            </span>
          </div>
          <div class="page-toolbar-right">
            <el-button
              v-if="canTemplateRead"
              :icon="Tickets"
              :disabled="!selectedDatasetId"
              @click="openLoadDialog"
            >
              加载模板
            </el-button>
            <el-button
              v-if="canTemplateManage"
              :icon="Plus"
              :disabled="!selectedDatasetId || !datasetDetail || datasetLoading"
              @click="openSaveDialog"
            >
              保存模板
            </el-button>
            <el-button
              v-if="canExport"
              :icon="Download"
              :loading="exporting"
              :disabled="!selectedDatasetId || datasetDisabled"
              :title="exportLimitText"
              @click="handleExport"
            >
              导出 CSV
            </el-button>
            <el-button
              v-if="canQuery"
              type="primary"
              :icon="Search"
              :loading="resultLoading"
              :disabled="!selectedDatasetId || datasetDisabled || datasetLoading"
              @click="handleQuery"
            >
              查询
            </el-button>
            <span v-if="canExport && selectedDatasetId" class="muted-text export-hint">
              {{ exportLimitText }}
            </span>
          </div>
        </div>

        <el-alert
          v-if="datasetsError"
          :title="datasetsError"
          type="error"
          :closable="false"
          show-icon
          class="load-alert"
        />
        <el-alert
          v-if="!canQuery"
          :title="
            canTemplateManage
              ? '缺少 analytics:dataset:query 权限，无法执行查询；仍可通过 analytics:template:manage 编辑并保存查询模板方案。'
              : '缺少 analytics:dataset:query 权限，无法执行查询；当前账号仅可只读查看字段与查询方案。'
          "
          type="info"
          :closable="false"
          show-icon
          class="load-alert"
        />
        <el-alert
          v-if="datasetDisabled"
          title="数据集已停用，无法查询和导出；请联系管理员启用。"
          type="warning"
          :closable="false"
          show-icon
          class="load-alert"
        />
        <el-alert
          v-if="datasetError"
          :title="datasetError"
          type="error"
          :closable="false"
          show-icon
          class="load-alert"
        />

        <div v-if="!selectedDatasetId" class="empty-block">
          <el-empty description="请选择一个数据集开始自助探索" :image-size="80" />
        </div>
        <div v-else-if="datasetLoading" v-loading="true" class="empty-block loading-block">
          正在加载数据集字段…
        </div>

        <template v-else-if="datasetDetail">
          <el-alert
            v-if="hiddenFieldCount > 0"
            :title="`当前账号只能看到 ${fields.length} / ${datasetDetail.fieldCount} 个字段；${hiddenFieldCount} 个字段被数据权限隐藏（DENY），不会出现在查询字段中。`"
            type="info"
            :closable="false"
            show-icon
            class="load-alert"
          />
          <el-alert
            v-if="maskedFieldCount > 0"
            :title="`${maskedFieldCount} 个字段对当前账号启用脱敏（MASK）；查询结果与 CSV 导出由引擎统一处理，不会返回敏感原值。`"
            type="warning"
            :closable="false"
            show-icon
            class="load-alert"
          />
          <div v-if="loadedTemplate" class="loaded-template">
            <el-tag size="small" effect="plain" type="primary">当前模板</el-tag>
            <span>{{ loadedTemplate.name }}</span>
            <span class="muted-text">{{ queryDefinitionSummary(loadedTemplate.definition) }}</span>
          </div>

          <div class="section-title">查询条件</div>
          <QueryDesigner
            v-model="definition"
            :fields="fields"
            :disabled="!canEditScheme"
          />
        </template>
      </template>
    </el-card>

    <el-card v-if="canDatasetRead && selectedDatasetId" shadow="never" class="page-card">
      <div class="result-head">
        <div class="result-head-left">
          <span class="section-title">查询结果</span>
          <span v-if="hasResult" class="muted-text">
            第 {{ queryPage }} 页 · 本页 {{ result?.rows.length ?? 0 }} 行 · 每页 {{ querySize }} 条
          </span>
        </div>
        <div v-if="hasResult" class="result-head-right">
          <el-select
            v-model="querySize"
            class="size-select"
            :disabled="resultLoading"
            @change="handleQuerySizeChange"
          >
            <el-option
              v-for="option in pageSizeOptions"
              :key="option"
              :label="`每页 ${option} 条`"
              :value="option"
            />
          </el-select>
          <el-button :icon="ArrowLeft" :disabled="queryPage <= 1 || resultLoading" @click="goPrevPage">
            上一页
          </el-button>
          <el-button :disabled="!canGoNext" @click="goNextPage">
            下一页
            <el-icon class="el-icon--right"><ArrowRight /></el-icon>
          </el-button>
        </div>
      </div>

      <el-alert
        v-if="resultError"
        :title="resultError"
        type="error"
        :closable="false"
        show-icon
        class="load-alert"
      />
      <el-alert
        v-if="result?.truncated"
        title="结果已截断：当前仅返回本页数据。可通过“下一页”继续查看，或缩小筛选范围。"
        type="warning"
        :closable="false"
        show-icon
        class="load-alert"
      />
      <div v-if="resultLoading && !hasResult" v-loading="true" class="result-loading">
        正在查询…
      </div>

      <el-table
        v-if="hasResult"
        v-loading="resultLoading"
        :data="tableRows"
        border
        stripe
        max-height="560"
        empty-text="查询结果为空"
      >
        <el-table-column type="index" label="#" width="60" />
        <el-table-column
          v-for="column in tableColumns"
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
        v-else-if="!resultError && !resultLoading"
        description="尚未查询；请设置字段/筛选/排序后点击“查询”"
        :image-size="72"
      />
    </el-card>

    <!-- 加载模板 -->
    <el-dialog v-model="loadDialogVisible" title="加载查询模板" width="820px" top="8vh" destroy-on-close>
      <div class="dialog-toolbar">
        <el-input
          v-model="templateKeyword"
          placeholder="搜索模板名称"
          clearable
          class="template-search"
          @keyup.enter="handleTemplateSearch"
          @clear="handleTemplateSearch"
        />
        <el-button type="primary" :icon="Search" @click="handleTemplateSearch">查询</el-button>
        <el-button :icon="Refresh" :loading="templateLoading" @click="loadTemplateList">刷新</el-button>
      </div>
      <el-alert
        v-if="hiddenFieldCount > 0"
        title="当前数据集存在对你隐藏的字段：后端返回的模板定义已按 QUERY 权限过滤（DENY 字段及引用它的筛选/排序被移除，MASK 字段保留）。加载后查询仍会由后端拒绝/脱敏；模板保存内容以数据库中存储的完整定义为准。"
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
      <el-table v-loading="templateLoading" :data="templateItems" row-key="id" empty-text="暂无查询模板">
        <el-table-column prop="name" label="模板名称" min-width="150" show-overflow-tooltip />
        <el-table-column label="查询方案" min-width="180">
          <template #default="{ row }">
            <span class="code-text">{{ queryDefinitionSummary(row.definition) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="描述" min-width="140" show-overflow-tooltip>
          <template #default="{ row }">{{ row.description || '—' }}</template>
        </el-table-column>
        <el-table-column label="更新时间" width="160">
          <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="90" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="applyTemplate(row)">加载</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="dialog-pager">
        <el-pagination
          v-model:current-page="templatePage"
          :page-size="templateSize"
          :total="templateTotal"
          background
          layout="total, prev, pager, next"
          @current-change="handleTemplatePageChange"
        />
      </div>
    </el-dialog>

    <!-- 保存模板 -->
    <el-dialog v-model="saveDialogVisible" title="保存查询模板" width="560px" top="12vh" destroy-on-close>
      <el-form
        ref="saveFormRef"
        :model="saveForm"
        :rules="saveRules"
        label-position="top"
        @submit.prevent
      >
        <el-alert
          v-if="hiddenFieldCount > 0"
          title="当前数据集存在对你隐藏的字段：模板方案按权限过滤后返回。修改查询方案后更新当前模板会被阻止（避免丢失不可见字段配置）；请另存为新模板，或保持方案不变仅更新名称/描述。"
          type="info"
          :closable="false"
          show-icon
          class="load-alert"
        />
        <el-form-item v-if="loadedTemplate" label="保存方式">
          <el-radio-group v-model="saveForm.mode" @change="handleSaveModeChange">
            <el-radio value="update">更新当前模板「{{ loadedTemplate.name }}」</el-radio>
            <el-radio value="create">另存为新模板</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="模板名称" prop="name">
          <el-input v-model="saveForm.name" placeholder="如：按地区筛选明细" maxlength="256" />
        </el-form-item>
        <el-form-item label="描述">
          <el-input
            v-model="saveForm.description"
            type="textarea"
            :rows="2"
            maxlength="1024"
            show-word-limit
            placeholder="可选"
          />
        </el-form-item>
        <div class="form-hint">
          保存内容为当前字段/筛选/排序方案（{{ fields.length }} 个可选字段）；模板不执行 SQL，也不改变数据权限。
          更新当前模板时，若查询方案未改动，只更新名称/描述，不会覆盖存储的完整定义。
        </div>
      </el-form>
      <template #footer>
        <el-button @click="saveDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saveSaving" @click="submitSaveTemplate">
          {{ saveForm.mode === 'update' && loadedTemplate ? '更新模板' : '保存模板' }}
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

.dataset-select {
  width: 300px;
}

.export-hint {
  max-width: 340px;
  line-height: 1.4;
}

.section-title {
  font-size: 14px;
  font-weight: 600;
}

.empty-block {
  padding: 8px 0;
}

.loading-block {
  min-height: 120px;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  text-align: center;
}

.loaded-template {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}

.result-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 12px;
}

.result-loading {
  min-height: 140px;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  text-align: center;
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

.dialog-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}

.template-search {
  width: 260px;
}

.dialog-pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 12px;
}
</style>
