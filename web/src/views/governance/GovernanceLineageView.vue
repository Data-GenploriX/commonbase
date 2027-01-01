<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { Delete, Plus, Refresh, Search } from '@element-plus/icons-vue'

import {
  createLineageEdge,
  deleteLineageEdge,
  getAsset,
  getAssetLineage,
  getColumnLineage,
  listAssets,
} from '@/api/governance'
import { HttpError } from '@/api/http'
import { useAuth } from '@/stores/auth'
import type {
  AssetLineageResponse,
  AssetView,
  ColumnLineageResponse,
  ColumnView,
  LineageDirection,
  LineageEdgeCreatePayload,
  LineageEdgeType,
  LineageEdgeView,
} from '@/types/governance'
import { errorText, showErrorMessage } from '@/utils/feedback'
import { formatDateTime } from '@/utils/format'
import { createLatestRequest, runLatest } from '@/utils/latestRequest'
import {
  LINEAGE_DIRECTION_OPTIONS,
  LINEAGE_EDGE_TYPE_OPTIONS,
  assetTypeLabel,
  assetTypeTag,
  isUuid,
  lineageEdgeTypeLabel,
  lineageOriginLabel,
  lineageOriginTag,
  shortId,
} from '@/utils/governance'

const auth = useAuth()

const canRead = computed(() => auth.hasPermission('governance:lineage:read'))
const canManage = computed(() => auth.hasPermission('governance:lineage:manage'))
const canAssetRead = computed(() => auth.hasPermission('governance:asset:read'))

type LineageMode = 'asset' | 'column'

const mode = ref<LineageMode>('asset')
const direction = ref<LineageDirection>('BOTH')
const depth = ref(3)

/* ---------------- 资产/列选择 ---------------- */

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

const selectedAssetId = ref('')
const manualAssetId = ref('')

const columnAssetId = ref('')
const assetColumns = ref<ColumnView[]>([])
const assetColumnsLoading = ref(false)
const assetColumnsError = ref('')
const selectedColumnId = ref('')
const manualColumnId = ref('')
const columnsRequest = createLatestRequest()

async function handleColumnAssetChange(assetId: string): Promise<void> {
  const token = columnsRequest.begin()
  selectedColumnId.value = ''
  assetColumns.value = []
  assetColumnsError.value = ''
  assetColumnsLoading.value = false
  if (!assetId) {
    return
  }
  assetColumnsLoading.value = true
  try {
    const detail = await getAsset(assetId)
    if (!columnsRequest.isCurrent(token)) {
      return
    }
    assetColumns.value = Array.isArray(detail.columns) ? detail.columns : []
  } catch (error) {
    if (!columnsRequest.isCurrent(token)) {
      return
    }
    assetColumnsError.value = errorText(error, '加载资产列失败')
  } finally {
    if (columnsRequest.isCurrent(token)) {
      assetColumnsLoading.value = false
    }
  }
}

const assetIdToQuery = computed(() =>
  canAssetRead.value ? selectedAssetId.value : manualAssetId.value.trim(),
)

const columnIdToQuery = computed(() =>
  canAssetRead.value ? selectedColumnId.value : manualColumnId.value.trim(),
)

/* ---------------- 资产级血缘查询 ---------------- */

const assetResult = ref<AssetLineageResponse | null>(null)
const assetQueried = ref(false)
const assetQueriedId = ref('')
const assetQueriedDirection = ref<LineageDirection>('BOTH')
const assetQueriedDepth = ref(3)
const assetLoading = ref(false)
const assetError = ref('')
const assetQueryRequest = createLatestRequest()

function clampDepth(): number {
  const raw = Number(depth.value)
  const normalized = Number.isFinite(raw) ? Math.round(raw) : 3
  const clamped = Math.min(5, Math.max(1, normalized))
  depth.value = clamped
  return clamped
}

async function queryAssetLineage(): Promise<void> {
  const rawId = assetIdToQuery.value
  const id = typeof rawId === 'string' ? rawId.trim().toLowerCase() : ''
  if (!id) {
    ElMessage.warning(canAssetRead.value ? '请选择要查看血缘的资产' : '请输入资产 UUID')
    return
  }
  if (!isUuid(id)) {
    ElMessage.warning('资产 ID 必须是合法 UUID')
    return
  }
  const useDepth = clampDepth()
  const token = assetQueryRequest.begin()
  assetLoading.value = true
  assetError.value = ''
  try {
    const result = await getAssetLineage(id, {
      direction: direction.value,
      depth: useDepth,
    })
    if (!assetQueryRequest.isCurrent(token)) {
      return
    }
    assetResult.value = {
      nodes: Array.isArray(result?.nodes) ? result.nodes : [],
      edges: Array.isArray(result?.edges) ? result.edges : [],
    }
    assetQueried.value = true
    assetQueriedId.value = id
    assetQueriedDirection.value = direction.value
    assetQueriedDepth.value = useDepth
  } catch (error) {
    if (!assetQueryRequest.isCurrent(token)) {
      return
    }
    assetResult.value = null
    assetError.value = errorText(error, '查询资产血缘失败')
    assetQueried.value = true
  } finally {
    if (assetQueryRequest.isCurrent(token)) {
      assetLoading.value = false
    }
  }
}

function assetNodeName(id: string): string {
  const node = assetResult.value?.nodes.find((item) => item.id === id)
  return node ? `${node.name}（${node.code}）` : shortId(id)
}

function assetEdgeEndpoint(rawEdge: unknown, side: 'source' | 'target'): string {
  const edge = rawEdge as LineageEdgeView
  const type = side === 'source' ? edge.sourceType : edge.targetType
  const id = side === 'source' ? edge.sourceId : edge.targetId
  if (type === 'ASSET') {
    return assetNodeName(id)
  }
  return shortId(id)
}

/* ---------------- 列级血缘查询 ---------------- */

const columnResult = ref<ColumnLineageResponse | null>(null)
const columnQueried = ref(false)
const columnQueriedId = ref('')
const columnQueriedDirection = ref<LineageDirection>('BOTH')
const columnQueriedDepth = ref(3)
const columnLoading = ref(false)
const columnError = ref('')
const columnQueryRequest = createLatestRequest()

async function queryColumnLineage(): Promise<void> {
  const rawId = columnIdToQuery.value
  const id = typeof rawId === 'string' ? rawId.trim().toLowerCase() : ''
  if (!id) {
    ElMessage.warning(canAssetRead.value ? '请选择资产及其列' : '请输入列 UUID')
    return
  }
  if (!isUuid(id)) {
    ElMessage.warning('列 ID 必须是合法 UUID')
    return
  }
  const useDepth = clampDepth()
  const token = columnQueryRequest.begin()
  columnLoading.value = true
  columnError.value = ''
  try {
    const result = await getColumnLineage(id, {
      direction: direction.value,
      depth: useDepth,
    })
    if (!columnQueryRequest.isCurrent(token)) {
      return
    }
    columnResult.value = {
      nodes: Array.isArray(result?.nodes) ? result.nodes : [],
      edges: Array.isArray(result?.edges) ? result.edges : [],
    }
    columnQueried.value = true
    columnQueriedId.value = id
    columnQueriedDirection.value = direction.value
    columnQueriedDepth.value = useDepth
  } catch (error) {
    if (!columnQueryRequest.isCurrent(token)) {
      return
    }
    columnResult.value = null
    columnError.value = errorText(error, '查询列级血缘失败')
    columnQueried.value = true
  } finally {
    if (columnQueryRequest.isCurrent(token)) {
      columnLoading.value = false
    }
  }
}

function columnNodeName(id: string): string {
  const node = columnResult.value?.nodes.find((item) => item.id === id)
  return node ? `${node.assetCode}.${node.name}` : shortId(id)
}

function columnEdgeEndpoint(rawEdge: unknown, side: 'source' | 'target'): string {
  const edge = rawEdge as LineageEdgeView
  const type = side === 'source' ? edge.sourceType : edge.targetType
  const id = side === 'source' ? edge.sourceId : edge.targetId
  if (type === 'COLUMN') {
    return columnNodeName(id)
  }
  return shortId(id)
}

/* ---------------- 查询入口 ---------------- */

function handleQuery(): void {
  if (!canRead.value) {
    return
  }
  if (mode.value === 'asset') {
    void queryAssetLineage()
  } else {
    void queryColumnLineage()
  }
}

function refreshCurrentResult(): void {
  if (!canRead.value) {
    return
  }
  if (mode.value === 'asset' && assetQueried.value && isUuid(assetQueriedId.value)) {
    void queryAssetLineage()
  } else if (mode.value === 'column' && columnQueried.value && isUuid(columnQueriedId.value)) {
    void queryColumnLineage()
  }
}

/* ---------------- 手工血缘边 ---------------- */

const edgeVisible = ref(false)
const edgeSaving = ref(false)
const edgeError = ref('')
const edgeDeletingId = ref<number | null>(null)
const edgeRef = ref<FormInstance>()
const edgeForm = reactive({
  /** 统一的对象类型：后端要求 sourceType 与 targetType 相同（仅 ASSET↔ASSET / COLUMN↔COLUMN）。 */
  edgeType: 'ASSET' as LineageEdgeType,
  sourceId: '',
  targetId: '',
  description: '',
})

function validateUuidInput(
  _rule: unknown,
  value: unknown,
  callback: (error?: string | Error) => void,
): void {
  const text = typeof value === 'string' ? value.trim() : ''
  if (!text) {
    callback(new Error('请输入 UUID'))
    return
  }
  if (!isUuid(text)) {
    callback(new Error('必须是合法 UUID（8-4-4-4-12 十六进制）'))
    return
  }
  callback()
}

const edgeRules: FormRules = {
  sourceId: [{ validator: validateUuidInput, trigger: 'change' }],
  targetId: [{ validator: validateUuidInput, trigger: 'change' }],
}

function openEdgeCreate(): void {
  edgeForm.edgeType = 'ASSET'
  edgeForm.sourceId = ''
  edgeForm.targetId = ''
  edgeForm.description = ''
  edgeError.value = ''
  edgeVisible.value = true
  void edgeRef.value?.clearValidate()
}

/** 切换资产/列类型时清空两端 ID，避免把资产 UUID 当作列 UUID 提交（跨类型血缘后端会拒绝）。 */
function handleEdgeTypeChange(): void {
  edgeForm.sourceId = ''
  edgeForm.targetId = ''
  edgeError.value = ''
  void edgeRef.value?.clearValidate()
}

function fillEdgeFromCurrent(side: 'source' | 'target'): void {
  const currentType: LineageEdgeType = mode.value === 'asset' ? 'ASSET' : 'COLUMN'
  const currentId = mode.value === 'asset' ? assetIdToQuery.value : columnIdToQuery.value
  if (!currentId) {
    ElMessage.warning('请先在查询区选择资产/列，或手动输入 UUID')
    return
  }
  // 填入当前查询对象时，把统一类型同步为当前模式，保证上下游类型一致。
  if (edgeForm.edgeType !== currentType) {
    edgeForm.edgeType = currentType
    edgeForm.sourceId = ''
    edgeForm.targetId = ''
  }
  if (side === 'source') {
    edgeForm.sourceId = currentId
  } else {
    edgeForm.targetId = currentId
  }
  void edgeRef.value?.clearValidate()
}

async function submitEdge(): Promise<void> {
  const instance = edgeRef.value
  if (!instance || edgeSaving.value) {
    return
  }
  const valid = await instance.validate().catch(() => false)
  if (!valid) {
    return
  }
  const sourceId = edgeForm.sourceId.trim()
  const targetId = edgeForm.targetId.trim()
  if (sourceId === targetId) {
    ElMessage.error('上游与下游不能是同一对象（自环血缘）')
    return
  }
  const payload: LineageEdgeCreatePayload = {
    // 上游与下游强制使用同一类型；界面不提供跨类型组合。
    sourceType: edgeForm.edgeType,
    sourceId,
    targetType: edgeForm.edgeType,
    targetId,
    description: edgeForm.description.trim() || undefined,
  }
  edgeSaving.value = true
  edgeError.value = ''
  try {
    await createLineageEdge(payload)
    ElMessage.success('手工血缘边已添加')
    edgeVisible.value = false
    refreshCurrentResult()
  } catch (error) {
    edgeError.value = errorText(error, '添加手工血缘边失败')
  } finally {
    edgeSaving.value = false
  }
}

async function handleEdgeDelete(rawRow: unknown): Promise<void> {
  const edge = rawRow as LineageEdgeView
  if (edgeDeletingId.value !== null) {
    return
  }
  // 确认框前先占用删除锁，避免确认期间重复点击并发删除。
  edgeDeletingId.value = edge.id
  try {
    try {
      await ElMessageBox.confirm(
        `删除血缘边 #${edge.id}（${lineageEdgeTypeLabel(edge.sourceType)} → ${lineageEdgeTypeLabel(
          edge.targetType,
        )}，${lineageOriginLabel(edge.origin)}）后不可恢复。确认删除？`,
        '删除血缘边',
        { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    await deleteLineageEdge(edge.id)
    ElMessage.success('血缘边已删除')
    refreshCurrentResult()
  } catch (error) {
    showErrorMessage(error, '删除血缘边失败')
    if (error instanceof HttpError && (error.status === 409 || error.status === 404)) {
      refreshCurrentResult()
    }
  } finally {
    edgeDeletingId.value = null
  }
}

onMounted(() => {
  if (canRead.value && canAssetRead.value) {
    void loadAssets()
  }
})

watch([canRead, canAssetRead], ([readAllowed, assetAllowed]) => {
  if (readAllowed && assetAllowed) {
    void loadAssets()
  }
})
</script>

<template>
  <div class="page">
    <el-card shadow="never" class="page-card">
      <el-alert
        v-if="!canRead"
        title="缺少 governance:lineage:read 权限"
        type="warning"
        :closable="false"
        show-icon
      />
      <p v-if="!canRead" class="no-permission-hint">
        当前账号没有查看血缘的权限，页面不会请求资产列表或血缘接口。请联系管理员分配
        governance:lineage:read 权限，然后刷新认证信息或重新进入本页。
      </p>

      <template v-if="canRead">
        <div class="mode-row">
          <el-radio-group v-model="mode">
            <el-radio-button value="asset">资产级血缘</el-radio-button>
            <el-radio-button value="column">列级血缘</el-radio-button>
          </el-radio-group>
          <span class="muted-text">
            资产级图包含手工资产边与由模型字段映射推导出的资产边；深度 1–5；不解析 SQL。
          </span>
        </div>

        <el-alert
          v-if="canAssetRead && assetsError"
          :title="`加载资产列表失败：${assetsError}`"
          type="warning"
          :closable="false"
          show-icon
          class="load-alert"
        />

        <div class="query-bar">
          <template v-if="mode === 'asset'">
            <el-select
              v-if="canAssetRead"
              v-model="selectedAssetId"
              class="lineage-select"
              filterable
              clearable
              :loading="assetsLoading"
              placeholder="选择要查看血缘的资产"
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
              v-model="manualAssetId"
              class="lineage-input"
              clearable
              placeholder="输入资产 UUID（无 governance:asset:read 权限）"
            />
          </template>
          <template v-else>
            <template v-if="canAssetRead">
              <el-select
                v-model="columnAssetId"
                class="lineage-select"
                filterable
                clearable
                :loading="assetsLoading"
                placeholder="先选择资产"
                @change="handleColumnAssetChange"
              >
                <el-option
                  v-for="asset in assets"
                  :key="asset.id"
                  :label="`${asset.name}（${asset.code}）`"
                  :value="asset.id"
                />
              </el-select>
              <el-select
                v-model="selectedColumnId"
                class="lineage-select"
                filterable
                clearable
                :loading="assetColumnsLoading"
                :disabled="!columnAssetId"
                placeholder="再选择列"
              >
                <el-option
                  v-for="column in assetColumns"
                  :key="column.id"
                  :label="`${column.name}${column.active === false ? '（失效）' : ''} · ${shortId(column.id)}`"
                  :value="column.id"
                />
              </el-select>
            </template>
            <el-input
              v-else
              v-model="manualColumnId"
              class="lineage-input"
              clearable
              placeholder="输入列 UUID（无 governance:asset:read 权限）"
            />
          </template>

          <el-select v-model="direction" class="direction-select" placeholder="方向">
            <el-option
              v-for="option in LINEAGE_DIRECTION_OPTIONS"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
          <el-input-number v-model="depth" :min="1" :max="5" :step="1" class="depth-input" />
          <el-button
            type="primary"
            :icon="Search"
            :loading="mode === 'asset' ? assetLoading : columnLoading"
            @click="handleQuery"
          >
            查询血缘
          </el-button>
          <el-button
            :icon="Refresh"
            :disabled="!(mode === 'asset' ? assetQueried : columnQueried)"
            @click="refreshCurrentResult"
          >
            刷新结果
          </el-button>
          <el-button v-if="canManage" type="primary" plain :icon="Plus" @click="openEdgeCreate">
            添加手工血缘
          </el-button>
        </div>

        <el-alert
          v-if="canAssetRead && assetColumnsError"
          :title="assetColumnsError"
          type="warning"
          :closable="false"
          show-icon
          class="load-alert"
        />
        <div v-if="!canAssetRead" class="muted-text permission-hint">
          当前账号没有 governance:asset:read 权限，无法通过资产/列下拉选择，可手动输入 UUID 查询。
        </div>

        <!-- 资产级结果 -->
        <template v-if="mode === 'asset'">
          <el-alert
            v-if="assetError"
            :title="assetError"
            type="error"
            :closable="false"
            show-icon
            class="load-alert"
          />
          <template v-if="assetQueried && !assetError">
            <div class="result-summary">
              <el-tag effect="plain" type="primary">中心资产：{{ assetNodeName(assetQueriedId) }}</el-tag>
              <el-tag effect="plain" type="info">
                方向：{{
                  LINEAGE_DIRECTION_OPTIONS.find((item) => item.value === assetQueriedDirection)?.label ??
                  assetQueriedDirection
                }}
              </el-tag>
              <el-tag effect="plain" type="info">深度：{{ assetQueriedDepth }}</el-tag>
              <el-tag effect="plain" type="info">
                节点：{{ assetResult?.nodes?.length ?? 0 }}
              </el-tag>
              <el-tag effect="plain" type="info">边：{{ assetResult?.edges?.length ?? 0 }}</el-tag>
            </div>

            <template v-if="assetResult">
              <h4 class="section-heading">节点（{{ assetResult.nodes.length }}）</h4>
              <el-table
                :data="assetResult.nodes"
                row-key="id"
                empty-text="未返回血缘节点"
                class="result-table"
              >
                <el-table-column label="类型" width="110">
                  <template #default="{ row }">
                    <el-tag size="small" effect="plain" :type="assetTypeTag(row.assetType)">
                      {{ assetTypeLabel(row.assetType) }}
                    </el-tag>
                  </template>
                </el-table-column>
                <el-table-column prop="name" label="名称" min-width="160" show-overflow-tooltip />
                <el-table-column label="编码" min-width="220" show-overflow-tooltip>
                  <template #default="{ row }">
                    <span class="code-text">{{ row.code }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="资产 ID" min-width="260" show-overflow-tooltip>
                  <template #default="{ row }">
                    <span class="code-text">{{ row.id }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="标记" width="100">
                  <template #default="{ row }">
                    <el-tag v-if="row.id === assetQueriedId" size="small" type="warning">中心</el-tag>
                    <span v-else class="muted-text">—</span>
                  </template>
                </el-table-column>
              </el-table>

              <h4 class="section-heading">血缘边（{{ assetResult.edges.length }}）</h4>
              <el-table
                :data="assetResult.edges"
                row-key="id"
                empty-text="未返回血缘边"
                class="result-table"
              >
                <el-table-column prop="id" label="ID" width="80" />
                <el-table-column label="上游" min-width="200" show-overflow-tooltip>
                  <template #default="{ row }">
                    <el-tag size="small" effect="plain" class="edge-type-tag">
                      {{ lineageEdgeTypeLabel(row.sourceType) }}
                    </el-tag>
                    <span>{{ assetEdgeEndpoint(row, 'source') }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="下游" min-width="200" show-overflow-tooltip>
                  <template #default="{ row }">
                    <el-tag size="small" effect="plain" class="edge-type-tag">
                      {{ lineageEdgeTypeLabel(row.targetType) }}
                    </el-tag>
                    <span>{{ assetEdgeEndpoint(row, 'target') }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="来源" width="120">
                  <template #default="{ row }">
                    <el-tag size="small" effect="plain" :type="lineageOriginTag(row.origin)">
                      {{ lineageOriginLabel(row.origin) }}
                    </el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="说明" min-width="160" show-overflow-tooltip>
                  <template #default="{ row }">{{ row.description || '—' }}</template>
                </el-table-column>
                <el-table-column label="创建时间" width="170">
                  <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
                </el-table-column>
                <el-table-column label="操作" width="90" fixed="right">
                  <template #default="{ row }">
                    <el-button
                      v-if="canManage && row.origin === 'MANUAL'"
                      link
                      type="danger"
                      :icon="Delete"
                      @click="handleEdgeDelete(row)"
                    >
                      删除
                    </el-button>
                    <span v-else class="muted-text">—</span>
                  </template>
                </el-table-column>
              </el-table>
            </template>
          </template>
          <el-empty
            v-else-if="!assetQueried"
            description="选择资产并点击“查询血缘”查看上下游"
          />
        </template>

        <!-- 列级结果 -->
        <template v-else>
          <el-alert
            v-if="columnError"
            :title="columnError"
            type="error"
            :closable="false"
            show-icon
            class="load-alert"
          />
          <template v-if="columnQueried && !columnError">
            <div class="result-summary">
              <el-tag effect="plain" type="primary">中心列：{{ columnNodeName(columnQueriedId) }}</el-tag>
              <el-tag effect="plain" type="info">
                方向：{{
                  LINEAGE_DIRECTION_OPTIONS.find(
                    (item) => item.value === columnQueriedDirection,
                  )?.label ?? columnQueriedDirection
                }}
              </el-tag>
              <el-tag effect="plain" type="info">深度：{{ columnQueriedDepth }}</el-tag>
              <el-tag effect="plain" type="info">
                节点：{{ columnResult?.nodes?.length ?? 0 }}
              </el-tag>
              <el-tag effect="plain" type="info">边：{{ columnResult?.edges?.length ?? 0 }}</el-tag>
            </div>

            <template v-if="columnResult">
              <h4 class="section-heading">列节点（{{ columnResult.nodes.length }}）</h4>
              <el-table
                :data="columnResult.nodes"
                row-key="id"
                empty-text="未返回列血缘节点"
                class="result-table"
              >
                <el-table-column prop="name" label="列名" min-width="140" show-overflow-tooltip>
                  <template #default="{ row }">
                    <span class="code-text">{{ row.name }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="所属资产" min-width="220" show-overflow-tooltip>
                  <template #default="{ row }">
                    {{ row.assetName }}（{{ row.assetCode }}）
                  </template>
                </el-table-column>
                <el-table-column label="列 ID" min-width="260" show-overflow-tooltip>
                  <template #default="{ row }">
                    <span class="code-text">{{ row.id }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="标记" width="100">
                  <template #default="{ row }">
                    <el-tag v-if="row.id === columnQueriedId" size="small" type="warning">
                      中心
                    </el-tag>
                    <span v-else class="muted-text">—</span>
                  </template>
                </el-table-column>
              </el-table>

              <h4 class="section-heading">列血缘边（{{ columnResult.edges.length }}）</h4>
              <el-table
                :data="columnResult.edges"
                row-key="id"
                empty-text="未返回列血缘边"
                class="result-table"
              >
                <el-table-column prop="id" label="ID" width="80" />
                <el-table-column label="上游" min-width="220" show-overflow-tooltip>
                  <template #default="{ row }">
                    <el-tag size="small" effect="plain" class="edge-type-tag">
                      {{ lineageEdgeTypeLabel(row.sourceType) }}
                    </el-tag>
                    <span>{{ columnEdgeEndpoint(row, 'source') }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="下游" min-width="220" show-overflow-tooltip>
                  <template #default="{ row }">
                    <el-tag size="small" effect="plain" class="edge-type-tag">
                      {{ lineageEdgeTypeLabel(row.targetType) }}
                    </el-tag>
                    <span>{{ columnEdgeEndpoint(row, 'target') }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="来源" width="120">
                  <template #default="{ row }">
                    <el-tag size="small" effect="plain" :type="lineageOriginTag(row.origin)">
                      {{ lineageOriginLabel(row.origin) }}
                    </el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="说明" min-width="160" show-overflow-tooltip>
                  <template #default="{ row }">{{ row.description || '—' }}</template>
                </el-table-column>
                <el-table-column label="创建时间" width="170">
                  <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
                </el-table-column>
                <el-table-column label="操作" width="90" fixed="right">
                  <template #default="{ row }">
                    <el-button
                      v-if="canManage && row.origin === 'MANUAL'"
                      link
                      type="danger"
                      :icon="Delete"
                      @click="handleEdgeDelete(row)"
                    >
                      删除
                    </el-button>
                    <span v-else class="muted-text">—</span>
                  </template>
                </el-table-column>
              </el-table>
            </template>
          </template>
          <el-empty
            v-else-if="!columnQueried"
            description="选择资产与列并点击“查询血缘”查看列级上下游"
          />
        </template>
      </template>
    </el-card>

    <!-- 添加手工血缘边 -->
    <el-dialog
      v-model="edgeVisible"
      title="添加手工血缘边"
      width="700px"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <p class="dialog-desc">
        手工血缘边的 origin 固定为 MANUAL；上游与下游必须同为资产（ASSET）或同为列（COLUMN），
        不支持跨类型；上游/下游不能相同（禁止自环），重复添加已存在的手工边会被拒绝。
        资产 UUID 可从下拉选择（若已加载资产），也可以直接输入。
      </p>
      <el-alert
        v-if="edgeError"
        :title="edgeError"
        type="error"
        :closable="false"
        show-icon
        class="load-alert"
      />
      <el-form
        ref="edgeRef"
        :model="edgeForm"
        :rules="edgeRules"
        label-position="top"
        @submit.prevent
      >
        <el-form-item label="血缘对象类型">
          <el-radio-group v-model="edgeForm.edgeType" @change="handleEdgeTypeChange">
            <el-radio-button
              v-for="option in LINEAGE_EDGE_TYPE_OPTIONS"
              :key="option.value"
              :value="option.value"
            >
              {{ option.label }}
            </el-radio-button>
          </el-radio-group>
          <div class="form-hint">
            上游与下游使用同一对象类型（仅支持 ASSET↔ASSET、COLUMN↔COLUMN）；
            切换类型会清空已填写的两端 ID，避免资产 UUID 与列 UUID 混用。
          </div>
        </el-form-item>

        <el-form-item
          :label="edgeForm.edgeType === 'ASSET' ? '上游资产 ID（UUID）' : '上游列 ID（UUID）'"
          prop="sourceId"
        >
          <el-select
            v-if="edgeForm.edgeType === 'ASSET' && canAssetRead && assets.length > 0"
            v-model="edgeForm.sourceId"
            class="full-width"
            filterable
            allow-create
            default-first-option
            placeholder="选择资产，或输入资产 UUID 后回车"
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
            v-model="edgeForm.sourceId"
            :placeholder="
              edgeForm.edgeType === 'ASSET' ? '选择或输入上游资产 UUID' : '输入上游列 UUID'
            "
            autocomplete="off"
          />
          <div class="form-hint">
            <el-button link type="primary" size="small" @click="fillEdgeFromCurrent('source')">
              填入当前查询对象（同时切换对象类型）
            </el-button>
          </div>
        </el-form-item>

        <el-form-item
          :label="edgeForm.edgeType === 'ASSET' ? '下游资产 ID（UUID）' : '下游列 ID（UUID）'"
          prop="targetId"
        >
          <el-select
            v-if="edgeForm.edgeType === 'ASSET' && canAssetRead && assets.length > 0"
            v-model="edgeForm.targetId"
            class="full-width"
            filterable
            allow-create
            default-first-option
            placeholder="选择资产，或输入资产 UUID 后回车"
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
            v-model="edgeForm.targetId"
            :placeholder="
              edgeForm.edgeType === 'ASSET' ? '选择或输入下游资产 UUID' : '输入下游列 UUID'
            "
            autocomplete="off"
          />
          <div class="form-hint">
            <el-button link type="primary" size="small" @click="fillEdgeFromCurrent('target')">
              填入当前查询对象（同时切换对象类型）
            </el-button>
          </div>
        </el-form-item>

        <el-form-item label="说明">
          <el-input
            v-model="edgeForm.description"
            type="textarea"
            :rows="2"
            maxlength="512"
            show-word-limit
            placeholder="可选，说明这条血缘关系"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="edgeVisible = false">取消</el-button>
        <el-button type="primary" :loading="edgeSaving" @click="submitEdge">添加</el-button>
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

.mode-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
  margin-bottom: 14px;
}

.query-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}

.lineage-select {
  width: 300px;
}

.lineage-input {
  width: 340px;
}

.direction-select {
  width: 190px;
}

.depth-input {
  width: 110px;
}

.permission-hint {
  margin-bottom: 10px;
}

.result-summary {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}

.section-heading {
  margin: 14px 0 8px;
  font-size: 14px;
  font-weight: 600;
}

.result-table {
  width: 100%;
}

.edge-type-tag {
  margin-right: 6px;
}
</style>
