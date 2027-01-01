<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Goods, Refresh, Search, Tickets } from '@element-plus/icons-vue'

import { listAllGrants, listMyGrants, revokeGrant } from '@/api/market'
import { HttpError } from '@/api/http'
import { useAuth } from '@/stores/auth'
import type { GrantView } from '@/types/market'
import { shortId } from '@/utils/analytics'
import { errorText, showErrorMessage } from '@/utils/feedback'
import { formatDateTime } from '@/utils/format'
import {
  canRevokeGrant,
  GRANT_STATUS_OPTIONS,
  grantDisplayLabel,
  grantDisplayTag,
} from '@/utils/market'

const auth = useAuth()
const router = useRouter()

const canGrantRead = computed(() => auth.hasPermission('market:grant:read'))
const canRevoke = computed(() => auth.hasPermission('market:grant:revoke'))
const canApprove = computed(() => auth.hasPermission('market:request:approve'))
const isAdmin = computed(() => (auth.state.me?.roles ?? []).includes('ADMIN'))
/**
 * 全部授权列表（GET /market/grants）权限：market:grant:revoke 或 market:request:approve 或 ADMIN。
 * 无权限不显示 Tab、不发起请求。
 */
const canViewAll = computed(() => canRevoke.value || canApprove.value || isAdmin.value)
const canOpenCatalog = computed(() => auth.hasPermission('menu:market:catalog'))
const canOpenApplications = computed(() => auth.hasPermission('menu:market:applications'))
const hasAnyAccess = computed(() => canGrantRead.value || canViewAll.value)

type TabName = 'mine' | 'all'
const activeTab = ref<TabName>(canGrantRead.value ? 'mine' : 'all')

function goCatalog(): void {
  if (canOpenCatalog.value) {
    void router.push({ name: 'market-catalog' })
  }
}

function goApplications(): void {
  if (canOpenApplications.value) {
    void router.push({ name: 'market-applications' })
  }
}

async function confirmAction(
  message: string,
  title: string,
  confirmButtonText: string,
): Promise<boolean> {
  try {
    await ElMessageBox.confirm(message, title, {
      type: 'warning',
      confirmButtonText,
      cancelButtonText: '取消',
      distinguishCancelAndClose: true,
    })
    return true
  } catch {
    return false
  }
}

/* ---------------- 我的授权 ---------------- */

const mineStatus = ref('')
const minePage = ref(1)
const mineSize = ref(20)
const mineTotal = ref(0)
const mineItems = ref<GrantView[]>([])
const mineLoading = ref(false)
const mineError = ref('')
const busyKey = ref('')
let mineSeq = 0

async function loadMine(): Promise<void> {
  if (!canGrantRead.value) {
    return
  }
  const seq = ++mineSeq
  mineLoading.value = true
  mineError.value = ''
  try {
    const result = await listMyGrants({
      status: mineStatus.value || undefined,
      page: minePage.value,
      size: mineSize.value,
    })
    if (seq !== mineSeq) {
      return
    }
    mineItems.value = Array.isArray(result.items) ? result.items : []
    mineTotal.value = typeof result.total === 'number' ? result.total : mineItems.value.length
    if (typeof result.page === 'number' && result.page > 0) {
      minePage.value = result.page
    }
    if (typeof result.size === 'number' && result.size > 0) {
      mineSize.value = result.size
    }
  } catch (error) {
    if (seq !== mineSeq) {
      return
    }
    mineItems.value = []
    mineTotal.value = 0
    mineError.value = errorText(error, '加载我的授权失败')
  } finally {
    if (seq === mineSeq) {
      mineLoading.value = false
    }
  }
}

function handleMineSearch(): void {
  minePage.value = 1
  void loadMine()
}

function handleMineReset(): void {
  mineStatus.value = ''
  minePage.value = 1
  void loadMine()
}

function handleMineSizeChange(): void {
  minePage.value = 1
  void loadMine()
}

function handleMineCurrentChange(): void {
  void loadMine()
}

function mineRowIndex(index: number): number {
  return (minePage.value - 1) * mineSize.value + index + 1
}

/* ---------------- 全部授权 ---------------- */

const allStatus = ref('')
const allPage = ref(1)
const allSize = ref(20)
const allTotal = ref(0)
const allItems = ref<GrantView[]>([])
const allLoading = ref(false)
const allError = ref('')
let allSeq = 0

async function loadAll(): Promise<void> {
  if (!canViewAll.value) {
    return
  }
  const seq = ++allSeq
  allLoading.value = true
  allError.value = ''
  try {
    const result = await listAllGrants({
      status: allStatus.value || undefined,
      page: allPage.value,
      size: allSize.value,
    })
    if (seq !== allSeq) {
      return
    }
    allItems.value = Array.isArray(result.items) ? result.items : []
    allTotal.value = typeof result.total === 'number' ? result.total : allItems.value.length
    if (typeof result.page === 'number' && result.page > 0) {
      allPage.value = result.page
    }
    if (typeof result.size === 'number' && result.size > 0) {
      allSize.value = result.size
    }
  } catch (error) {
    if (seq !== allSeq) {
      return
    }
    allItems.value = []
    allTotal.value = 0
    allError.value = errorText(error, '加载全部授权失败')
  } finally {
    if (seq === allSeq) {
      allLoading.value = false
    }
  }
}

function handleAllSearch(): void {
  allPage.value = 1
  void loadAll()
}

function handleAllReset(): void {
  allStatus.value = ''
  allPage.value = 1
  void loadAll()
}

function handleAllSizeChange(): void {
  allPage.value = 1
  void loadAll()
}

function handleAllCurrentChange(): void {
  void loadAll()
}

function allRowIndex(index: number): number {
  return (allPage.value - 1) * allSize.value + index + 1
}

/* ---------------- Tab 与撤销 ---------------- */

function handleTabChange(name: string | number): void {
  if (name === 'mine') {
    activeTab.value = 'mine'
    if (canGrantRead.value) {
      void loadMine()
    }
    return
  }
  if (name === 'all') {
    activeTab.value = 'all'
    if (canViewAll.value) {
      void loadAll()
    }
  }
}

async function reloadActive(): Promise<void> {
  if (activeTab.value === 'mine' && canGrantRead.value) {
    await loadMine()
  } else if (activeTab.value === 'all' && canViewAll.value) {
    await loadAll()
  }
}

async function handleRevoke(raw: unknown): Promise<void> {
  const grant = raw as GrantView | null | undefined
  if (!grant || !canRevoke.value || busyKey.value !== '') {
    return
  }
  if (!canRevokeGrant(grant)) {
    ElMessage.warning('仅生效中（ACTIVE）的授权可撤销；已过期/已撤销授权不可撤销')
    return
  }
  const subject = grant.subjectId || '该用户'
  const product = grant.productName || grant.productCode || '该产品'
  // 确认框弹出前先占用行级操作锁，避免确认期间重复点击并发撤销。
  busyKey.value = `revoke-${grant.id}`
  try {
    const ok = await confirmAction(
      `撤销后立即生效且不可恢复：${subject} 将无法再通过「${product}」取数；历史审计保留。是否撤销该授权？`,
      '撤销授权',
      '撤销',
    )
    if (!ok) {
      return
    }
    await revokeGrant(grant.id)
    ElMessage.success('授权已撤销，立即生效')
    await reloadActive()
  } catch (error) {
    showErrorMessage(error, '撤销授权失败')
    if (
      error instanceof HttpError &&
      (error.status === 403 || error.status === 404 || error.status === 409)
    ) {
      // 授权可能刚被撤销/已过期，或权限已变化：刷新当前列表。
      await reloadActive()
    }
  } finally {
    busyKey.value = ''
  }
}

onMounted(() => {
  if (activeTab.value === 'mine' && canGrantRead.value) {
    void loadMine()
  } else if (activeTab.value === 'all' && canViewAll.value) {
    void loadAll()
  }
})

// 刷新认证信息后若获得对应权限，自动加载当前页签数据。
watch(canGrantRead, (allowed) => {
  if (allowed && activeTab.value === 'mine') {
    void loadMine()
  }
})
watch(canViewAll, (allowed) => {
  if (allowed && activeTab.value === 'all') {
    void loadAll()
  }
})
</script>

<template>
  <div class="page">
    <el-card shadow="never" class="page-card">
      <el-alert
        v-if="!hasAnyAccess"
        title="缺少授权查看权限"
        type="warning"
        :closable="false"
        show-icon
      />
      <p v-if="!hasAnyAccess" class="no-permission-hint">
        查看“我的授权”需要 market:grant:read；查看“全部授权”需要 market:grant:revoke、market:request:approve
        或 ADMIN 角色。当前账号没有这些权限，页面不会请求授权数据。
      </p>

      <template v-if="hasAnyAccess">
        <div class="page-toolbar">
          <div class="page-toolbar-left">
            <el-button v-if="canOpenCatalog" :icon="Goods" @click="goCatalog">产品目录</el-button>
            <el-button v-if="canOpenApplications" :icon="Tickets" @click="goApplications">
              申请审批
            </el-button>
            <span class="muted-text enter-hint">
              授权仅控制能否通过产品取数，不覆盖列级数据权限（DENY 仍拒绝、MASK 仍脱敏）；到期由
              expires_at 判定，撤销立即生效；不发送通知。
            </span>
          </div>
          <div class="page-toolbar-right" />
        </div>

        <el-tabs v-model="activeTab" @tab-change="handleTabChange">
          <el-tab-pane v-if="canGrantRead" label="我的授权" name="mine">
            <div class="page-toolbar tab-toolbar">
              <div class="page-toolbar-left">
                <el-select
                  v-model="mineStatus"
                  placeholder="全部状态"
                  clearable
                  class="filter-select"
                  @change="handleMineSearch"
                >
                  <el-option
                    v-for="option in GRANT_STATUS_OPTIONS"
                    :key="option.value"
                    :label="option.label"
                    :value="option.value"
                  />
                </el-select>
                <el-button type="primary" :icon="Search" @click="handleMineSearch">查询</el-button>
                <el-button @click="handleMineReset">重置</el-button>
                <span class="muted-text">
                  仅当前登录用户；到期/撤销后状态显示为“已过期/已撤销”，未到 startsAt 显示“未生效”（暂不可交付）。
                </span>
              </div>
              <div class="page-toolbar-right">
                <el-button :icon="Refresh" :loading="mineLoading" @click="loadMine">
                  刷新
                </el-button>
              </div>
            </div>

            <el-alert
              v-if="mineError"
              :title="mineError"
              type="error"
              :closable="false"
              show-icon
              class="load-alert"
            />

            <el-table
              v-loading="mineLoading"
              :data="mineItems"
              row-key="id"
              empty-text="暂无授权记录；提交产品申请并获批准后会自动生成授权"
            >
              <el-table-column type="index" label="#" width="60" :index="mineRowIndex" />
              <el-table-column label="授权产品" min-width="200" show-overflow-tooltip>
                <template #default="{ row }">
                  <div class="product-cell">
                    <span class="product-name">{{ row.productName || '—' }}</span>
                    <span class="code-text">{{ row.productCode || shortId(row.productId) }}</span>
                  </div>
                </template>
              </el-table-column>
              <el-table-column label="状态" width="100">
                <template #default="{ row }">
                  <el-tag size="small" effect="plain" :type="grantDisplayTag(row)">
                    {{ grantDisplayLabel(row) }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="生效时间" width="170">
                <template #default="{ row }">{{ formatDateTime(row.startsAt) }}</template>
              </el-table-column>
              <el-table-column label="到期时间" width="170">
                <template #default="{ row }">
                  <span :class="{ 'expired-text': grantDisplayLabel(row) === '已过期' }">
                    {{ formatDateTime(row.expiresAt) }}
                  </span>
                </template>
              </el-table-column>
              <el-table-column label="授权人" width="110" show-overflow-tooltip>
                <template #default="{ row }">{{ row.grantedBy || '—' }}</template>
              </el-table-column>
              <el-table-column label="撤销信息" min-width="180">
                <template #default="{ row }">
                  <div v-if="row.revokedBy || row.revokedAt" class="version-cell">
                    <span>{{ row.revokedBy || '—' }}</span>
                    <span class="muted-text">{{ formatDateTime(row.revokedAt) }}</span>
                  </div>
                  <span v-else class="muted-text">—</span>
                </template>
              </el-table-column>
              <el-table-column label="操作" width="110" fixed="right">
                <template #default="{ row }">
                  <el-button
                    v-if="canRevoke && canRevokeGrant(row)"
                    link
                    type="danger"
                    :loading="busyKey === 'revoke-' + row.id"
                    :disabled="busyKey !== ''"
                    @click="handleRevoke(row)"
                  >
                    撤销
                  </el-button>
                  <span v-else class="muted-text">—</span>
                </template>
              </el-table-column>
            </el-table>

            <div class="page-pager">
              <el-pagination
                v-model:current-page="minePage"
                v-model:page-size="mineSize"
                :total="mineTotal"
                :page-sizes="[10, 20, 50]"
                background
                layout="total, sizes, prev, pager, next, jumper"
                @size-change="handleMineSizeChange"
                @current-change="handleMineCurrentChange"
              />
            </div>
          </el-tab-pane>

          <el-tab-pane v-if="canViewAll" label="全部授权" name="all">
            <div class="page-toolbar tab-toolbar">
              <div class="page-toolbar-left">
                <el-select
                  v-model="allStatus"
                  placeholder="全部状态"
                  clearable
                  class="filter-select"
                  @change="handleAllSearch"
                >
                  <el-option
                    v-for="option in GRANT_STATUS_OPTIONS"
                    :key="option.value"
                    :label="option.label"
                    :value="option.value"
                  />
                </el-select>
                <el-button type="primary" :icon="Search" @click="handleAllSearch">查询</el-button>
                <el-button @click="handleAllReset">重置</el-button>
                <span class="muted-text">
                  全部授权列表（含所有用户）；仅 market:grant:revoke、market:request:approve 或 ADMIN
                  可见；撤销仅对 ACTIVE 且未过期授权可用。
                </span>
              </div>
              <div class="page-toolbar-right">
                <el-button :icon="Refresh" :loading="allLoading" @click="loadAll">刷新</el-button>
              </div>
            </div>

            <el-alert
              v-if="!canGrantRead"
              title="当前账号没有 market:grant:read 权限，无法查看“我的授权”；仅可通过全部授权列表管理授权。"
              type="info"
              :closable="false"
              show-icon
              class="load-alert"
            />
            <el-alert
              v-if="allError"
              :title="allError"
              type="error"
              :closable="false"
              show-icon
              class="load-alert"
            />

            <el-table
              v-loading="allLoading"
              :data="allItems"
              row-key="id"
              empty-text="暂无授权记录"
            >
              <el-table-column type="index" label="#" width="60" :index="allRowIndex" />
              <el-table-column label="授权产品" min-width="200" show-overflow-tooltip>
                <template #default="{ row }">
                  <div class="product-cell">
                    <span class="product-name">{{ row.productName || '—' }}</span>
                    <span class="code-text">{{ row.productCode || shortId(row.productId) }}</span>
                  </div>
                </template>
              </el-table-column>
              <el-table-column label="授权主体" min-width="140" show-overflow-tooltip>
                <template #default="{ row }">
                  <span class="code-text">{{ row.subjectType || '—' }}</span>
                  <span> · {{ row.subjectId || '—' }}</span>
                </template>
              </el-table-column>
              <el-table-column label="状态" width="100">
                <template #default="{ row }">
                  <el-tag size="small" effect="plain" :type="grantDisplayTag(row)">
                    {{ grantDisplayLabel(row) }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="生效时间" width="170">
                <template #default="{ row }">{{ formatDateTime(row.startsAt) }}</template>
              </el-table-column>
              <el-table-column label="到期时间" width="170">
                <template #default="{ row }">
                  <span :class="{ 'expired-text': grantDisplayLabel(row) === '已过期' }">
                    {{ formatDateTime(row.expiresAt) }}
                  </span>
                </template>
              </el-table-column>
              <el-table-column label="授权人" width="110" show-overflow-tooltip>
                <template #default="{ row }">{{ row.grantedBy || '—' }}</template>
              </el-table-column>
              <el-table-column label="来源申请" width="110">
                <template #default="{ row }">
                  <el-tooltip :content="row.applicationId" placement="top">
                    <span class="code-text">{{ shortId(row.applicationId) }}</span>
                  </el-tooltip>
                </template>
              </el-table-column>
              <el-table-column label="撤销信息" min-width="180">
                <template #default="{ row }">
                  <div v-if="row.revokedBy || row.revokedAt" class="version-cell">
                    <span>{{ row.revokedBy || '—' }}</span>
                    <span class="muted-text">{{ formatDateTime(row.revokedAt) }}</span>
                  </div>
                  <span v-else class="muted-text">—</span>
                </template>
              </el-table-column>
              <el-table-column label="操作" width="110" fixed="right">
                <template #default="{ row }">
                  <el-button
                    v-if="canRevoke && canRevokeGrant(row)"
                    link
                    type="danger"
                    :loading="busyKey === 'revoke-' + row.id"
                    :disabled="busyKey !== ''"
                    @click="handleRevoke(row)"
                  >
                    撤销
                  </el-button>
                  <span v-else class="muted-text">—</span>
                </template>
              </el-table-column>
            </el-table>

            <div class="page-pager">
              <el-pagination
                v-model:current-page="allPage"
                v-model:page-size="allSize"
                :total="allTotal"
                :page-sizes="[10, 20, 50]"
                background
                layout="total, sizes, prev, pager, next, jumper"
                @size-change="handleAllSizeChange"
                @current-change="handleAllCurrentChange"
              />
            </div>
          </el-tab-pane>
        </el-tabs>
      </template>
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

.enter-hint {
  line-height: 1.5;
}

.tab-toolbar {
  margin-top: 4px;
}

.filter-select {
  width: 220px;
}

.product-cell,
.version-cell {
  display: flex;
  flex-direction: column;
  min-width: 0;
  gap: 2px;
}

.product-name {
  overflow: hidden;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.expired-text {
  color: var(--el-color-warning);
}
</style>
