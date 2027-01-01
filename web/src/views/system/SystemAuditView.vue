<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { Refresh, Search } from '@element-plus/icons-vue'

import { listAuditLogs } from '@/api/audit'
import { useAuth } from '@/stores/auth'
import type { AuditLogView } from '@/types/api'
import { errorText } from '@/utils/feedback'
import { formatDateTime } from '@/utils/format'
import { createLatestRequest, runLatest } from '@/utils/latestRequest'

const auth = useAuth()
const canRead = computed(() => auth.hasPermission('system:audit:read'))

const actor = ref('')
const action = ref('')
const dateRange = ref<[Date, Date] | null>(null)

const page = ref(1)
const size = ref(20)
const total = ref(0)
const items = ref<AuditLogView[]>([])
const loading = ref(false)
const loadError = ref('')
const listRequest = createLatestRequest()

function resultTag(result: string): 'success' | 'danger' | 'warning' | 'info' {
  if (result === 'success') {
    return 'success'
  }
  if (result === 'failed') {
    return 'danger'
  }
  if (result === 'denied') {
    return 'warning'
  }
  return 'info'
}

function resultLabel(result: string): string {
  if (result === 'success') {
    return '成功'
  }
  if (result === 'failed') {
    return '失败'
  }
  if (result === 'denied') {
    return '拒绝'
  }
  return result || '—'
}

function rowIndex(index: number): number {
  return (page.value - 1) * size.value + index + 1
}

/** 开始日期取本地当天 00:00:00.000。 */
function startOfDayIso(value: Date | null | undefined): string | undefined {
  if (!value) {
    return undefined
  }
  const date = value instanceof Date ? value : new Date(value)
  if (Number.isNaN(date.getTime())) {
    return undefined
  }
  date.setHours(0, 0, 0, 0)
  return date.toISOString()
}

/** 结束日期取本地当天 23:59:59.999，保证结束当天的记录不丢；输出仍是 ISO-8601（UTC Z）。 */
function endOfDayIso(value: Date | null | undefined): string | undefined {
  if (!value) {
    return undefined
  }
  const date = value instanceof Date ? value : new Date(value)
  if (Number.isNaN(date.getTime())) {
    return undefined
  }
  date.setHours(23, 59, 59, 999)
  return date.toISOString()
}

async function loadAuditLogs(): Promise<void> {
  // 没有 system:audit:read 权限时不发起请求，由模板展示缺少权限说明。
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
        loadError.value = errorText(error, '加载审计日志失败')
      },
      onSettled: () => {
        loading.value = false
      },
    },
    () => {
      const range = dateRange.value
      return listAuditLogs({
        actor: actor.value.trim() || undefined,
        action: action.value.trim() || undefined,
        from: range ? startOfDayIso(range[0]) : undefined,
        to: range ? endOfDayIso(range[1]) : undefined,
        page: page.value,
        size: size.value,
      })
    },
  )
}

function handleSearch(): void {
  page.value = 1
  void loadAuditLogs()
}

function handleReset(): void {
  actor.value = ''
  action.value = ''
  dateRange.value = null
  page.value = 1
  void loadAuditLogs()
}

function handleSizeChange(): void {
  page.value = 1
  void loadAuditLogs()
}

function handleCurrentChange(): void {
  void loadAuditLogs()
}

onMounted(() => {
  if (canRead.value) {
    void loadAuditLogs()
  }
})

// 刷新认证信息后若获得读取权限，自动加载审计日志。
watch(canRead, (allowed) => {
  if (allowed) {
    void loadAuditLogs()
  }
})
</script>

<template>
  <div class="page">
    <el-card shadow="never" class="page-card">
      <el-alert
        v-if="!canRead"
        title="缺少 system:audit:read 权限"
        type="warning"
        :closable="false"
        show-icon
      />
      <p v-if="!canRead" class="no-permission-hint">
        当前账号没有查看审计日志的权限，页面不会请求审计数据。请联系管理员分配
        system:audit:read 权限，然后刷新认证信息或重新进入本页。
      </p>

      <div v-if="canRead" class="page-toolbar">
        <div class="page-toolbar-left">
          <el-input
            v-model="actor"
            placeholder="操作人（模糊匹配）"
            clearable
            class="filter-input"
            @keyup.enter="handleSearch"
            @clear="handleSearch"
          />
          <el-input
            v-model="action"
            placeholder="动作（精确匹配，如 USER_CREATE）"
            clearable
            class="filter-input wide"
            @keyup.enter="handleSearch"
            @clear="handleSearch"
          />
          <el-date-picker
            v-model="dateRange"
            type="daterange"
            range-separator="至"
            start-placeholder="开始日期"
            end-placeholder="结束日期"
            unlink-panels
            class="date-range"
          />
          <span class="muted-text">按本地日期筛选，结束日期包含当天</span>
          <el-button type="primary" :icon="Search" @click="handleSearch">查询</el-button>
          <el-button @click="handleReset">重置</el-button>
        </div>
        <div class="page-toolbar-right">
          <el-button :icon="Refresh" :loading="loading" @click="loadAuditLogs">刷新</el-button>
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

      <el-table v-if="canRead" v-loading="loading" :data="items" row-key="id" empty-text="暂无审计日志">
        <el-table-column type="index" label="#" width="60" :index="rowIndex" />
        <el-table-column label="时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作人" min-width="110" show-overflow-tooltip>
          <template #default="{ row }">{{ row.actor || '—' }}</template>
        </el-table-column>
        <el-table-column label="动作" min-width="170" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="code-text">{{ row.action }}</span>
          </template>
        </el-table-column>
        <el-table-column label="资源类型" width="110" show-overflow-tooltip>
          <template #default="{ row }">{{ row.resourceType || '—' }}</template>
        </el-table-column>
        <el-table-column label="资源 ID" width="100" show-overflow-tooltip>
          <template #default="{ row }">{{ row.resourceId || '—' }}</template>
        </el-table-column>
        <el-table-column label="结果" width="84" align="center">
          <template #default="{ row }">
            <el-tag size="small" effect="plain" :type="resultTag(row.result)">
              {{ resultLabel(row.result) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="IP" width="130" show-overflow-tooltip>
          <template #default="{ row }">{{ row.ip || '—' }}</template>
        </el-table-column>
        <el-table-column label="详情" min-width="220" show-overflow-tooltip>
          <template #default="{ row }">{{ row.detail || '—' }}</template>
        </el-table-column>
        <el-table-column label="请求 ID" width="140" show-overflow-tooltip>
          <template #default="{ row }">{{ row.requestId || '—' }}</template>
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

.filter-input {
  width: 200px;
}

.filter-input.wide {
  width: 270px;
}

.date-range {
  width: 280px;
}
</style>
