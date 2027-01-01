<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { CircleCheck, CircleClose, Goods, Key, Refresh, Search } from '@element-plus/icons-vue'

import {
  approveApplication,
  cancelApplication,
  listApplicationQueue,
  listMyApplications,
  rejectApplication,
} from '@/api/market'
import { HttpError } from '@/api/http'
import { useAuth } from '@/stores/auth'
import type {
  ApplicationApprovePayload,
  ApplicationRejectPayload,
  ApplicationView,
} from '@/types/market'
import { shortId } from '@/utils/analytics'
import { errorText, showErrorMessage } from '@/utils/feedback'
import { formatDateTime } from '@/utils/format'
import {
  APPLICATION_STATUS_OPTIONS,
  applicationStatusLabel,
  applicationStatusTag,
  productStatusLabel,
  productStatusTag,
  toIsoDateTime,
  validateFutureDateTime,
} from '@/utils/market'

const auth = useAuth()
const router = useRouter()

const canRequestRead = computed(() => auth.hasPermission('market:request:read'))
const canCancel = computed(() => auth.hasPermission('market:request:cancel'))
const canApprove = computed(() => auth.hasPermission('market:request:approve'))
const canReject = computed(() => auth.hasPermission('market:request:reject'))
const canOpenCatalog = computed(() => auth.hasPermission('menu:market:catalog'))
const canOpenGrants = computed(() => auth.hasPermission('menu:market:grants'))
const currentUsername = computed(() => auth.state.me?.username || auth.state.username || '')
const hasAnyAccess = computed(() => canRequestRead.value || canApprove.value)

/** 审核队列接口要求 market:request:approve；拒绝按钮另需 market:request:reject。 */
type TabName = 'mine' | 'review'
const activeTab = ref<TabName>(canRequestRead.value ? 'mine' : 'review')

const QUEUE_STATUS_OPTIONS = [
  { value: 'PENDING', label: '待审批（PENDING）' },
  { value: 'ALL', label: '全部状态' },
  { value: 'APPROVED', label: '已批准（APPROVED）' },
  { value: 'REJECTED', label: '已拒绝（REJECTED）' },
  { value: 'CANCELLED', label: '已取消（CANCELLED）' },
]

function goCatalog(): void {
  if (canOpenCatalog.value) {
    void router.push({ name: 'market-catalog' })
  }
}

function goGrants(): void {
  if (canOpenGrants.value) {
    void router.push({ name: 'market-grants' })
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

/* ---------------- 我的申请 ---------------- */

const mineStatus = ref('')
const minePage = ref(1)
const mineSize = ref(20)
const mineTotal = ref(0)
const mineItems = ref<ApplicationView[]>([])
const mineLoading = ref(false)
const mineError = ref('')
const busyKey = ref('')
let mineSeq = 0

async function loadMine(): Promise<void> {
  if (!canRequestRead.value) {
    return
  }
  const seq = ++mineSeq
  mineLoading.value = true
  mineError.value = ''
  try {
    const result = await listMyApplications({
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
    mineError.value = errorText(error, '加载我的申请失败')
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

async function handleCancel(raw: unknown): Promise<void> {
  const application = raw as ApplicationView | null | undefined
  if (!application || !canCancel.value || busyKey.value !== '') {
    return
  }
  if (application.status !== 'PENDING') {
    ElMessage.warning('仅待审批申请可取消')
    return
  }
  // 确认框弹出前先占用行级操作锁，避免确认期间重复点击并发取消。
  busyKey.value = `cancel-${application.id}`
  try {
    const ok = await confirmAction(
      `取消后该待审批申请失效，可重新提交新申请。是否取消对「${application.productName || application.productCode || '该产品'}」的申请？`,
      '取消申请',
      '取消申请',
    )
    if (!ok) {
      return
    }
    await cancelApplication(application.id)
    ElMessage.success('申请已取消')
    await loadMine()
  } catch (error) {
    showErrorMessage(error, '取消申请失败')
    if (error instanceof HttpError && (error.status === 403 || error.status === 404 || error.status === 409)) {
      await loadMine()
    }
  } finally {
    busyKey.value = ''
  }
}

/* ---------------- 审核队列 ---------------- */

const queueStatus = ref('PENDING')
const queuePage = ref(1)
const queueSize = ref(20)
const queueTotal = ref(0)
const queueItems = ref<ApplicationView[]>([])
const queueLoading = ref(false)
const queueError = ref('')
let queueSeq = 0

async function loadQueue(): Promise<void> {
  if (!canApprove.value) {
    return
  }
  const seq = ++queueSeq
  queueLoading.value = true
  queueError.value = ''
  try {
    const result = await listApplicationQueue({
      status: queueStatus.value === 'ALL' ? undefined : queueStatus.value,
      page: queuePage.value,
      size: queueSize.value,
    })
    if (seq !== queueSeq) {
      return
    }
    queueItems.value = Array.isArray(result.items) ? result.items : []
    queueTotal.value = typeof result.total === 'number' ? result.total : queueItems.value.length
    if (typeof result.page === 'number' && result.page > 0) {
      queuePage.value = result.page
    }
    if (typeof result.size === 'number' && result.size > 0) {
      queueSize.value = result.size
    }
  } catch (error) {
    if (seq !== queueSeq) {
      return
    }
    queueItems.value = []
    queueTotal.value = 0
    queueError.value = errorText(error, '加载审核队列失败')
  } finally {
    if (seq === queueSeq) {
      queueLoading.value = false
    }
  }
}

function handleQueueSearch(): void {
  queuePage.value = 1
  void loadQueue()
}

function handleQueueReset(): void {
  queueStatus.value = 'PENDING'
  queuePage.value = 1
  void loadQueue()
}

function handleQueueSizeChange(): void {
  queuePage.value = 1
  void loadQueue()
}

function handleQueueCurrentChange(): void {
  void loadQueue()
}

function queueRowIndex(index: number): number {
  return (queuePage.value - 1) * queueSize.value + index + 1
}

function isOwnApplication(raw: unknown): boolean {
  const row = raw as ApplicationView | null | undefined
  return !!row?.applicant && !!currentUsername.value && row.applicant === currentUsername.value
}

function handleTabChange(name: string | number): void {
  if (name === 'mine') {
    activeTab.value = 'mine'
    if (canRequestRead.value) {
      void loadMine()
    }
    return
  }
  if (name === 'review') {
    activeTab.value = 'review'
    if (canApprove.value) {
      void loadQueue()
    }
  }
}

/* ---------------- 批准 / 拒绝 ---------------- */

type ReviewAction = 'APPROVE' | 'REJECT'

const actionVisible = ref(false)
const actionType = ref<ReviewAction>('APPROVE')
const actionTarget = ref<ApplicationView | null>(null)
const actionComment = ref('')
const actionExpiresAt = ref<Date | null>(null)
const actionError = ref('')
const actionSubmitting = ref(false)

/** 申请期望到期时间已过：批准时留空会被后端 400 拒绝，需填写新的到期时间。 */
const requestedExpiryElapsed = computed(() => {
  const raw = actionTarget.value?.requestedExpiresAt
  if (!raw) {
    return false
  }
  const time = Date.parse(raw)
  return Number.isFinite(time) && time <= Date.now()
})

function disablePastDate(date: Date): boolean {
  const today = new Date()
  today.setHours(0, 0, 0, 0)
  return date.getTime() < today.getTime()
}

function openAction(raw: unknown, type: ReviewAction): void {
  const application = raw as ApplicationView | null | undefined
  if (!application) {
    return
  }
  if (type === 'APPROVE' && !canApprove.value) {
    return
  }
  if (type === 'REJECT' && !canReject.value) {
    return
  }
  if (application.status !== 'PENDING') {
    ElMessage.warning('仅待审批申请可审批')
    return
  }
  if (isOwnApplication(application)) {
    ElMessage.warning('不能审批自己的申请')
    return
  }
  actionType.value = type
  actionTarget.value = application
  actionComment.value = ''
  actionExpiresAt.value = null
  actionError.value = ''
  actionSubmitting.value = false
  actionVisible.value = true
}

function handleActionClosed(): void {
  actionTarget.value = null
  actionComment.value = ''
  actionExpiresAt.value = null
  actionError.value = ''
  actionSubmitting.value = false
}

async function reloadAfterReview(): Promise<void> {
  if (canApprove.value) {
    await loadQueue()
  }
  if (canRequestRead.value && activeTab.value === 'mine') {
    await loadMine()
  }
}

async function submitAction(): Promise<void> {
  const target = actionTarget.value
  if (!target || actionSubmitting.value) {
    return
  }
  if (actionType.value === 'APPROVE' && !canApprove.value) {
    return
  }
  if (actionType.value === 'REJECT' && !canReject.value) {
    return
  }
  if (target.status !== 'PENDING') {
    actionError.value = '申请状态已变化，仅待审批申请可审批；已刷新列表'
    await reloadAfterReview()
    return
  }
  if (isOwnApplication(target)) {
    actionError.value = '不能审批自己的申请（后端会返回 409）'
    return
  }
  const comment = actionComment.value.trim()
  if (comment.length > 1024) {
    actionError.value = '审批意见不超过 1024 个字符'
    return
  }
  const expiryError = validateFutureDateTime(actionExpiresAt.value, '授权到期时间')
  if (actionType.value === 'APPROVE' && expiryError) {
    actionError.value = expiryError
    return
  }
  if (actionType.value === 'APPROVE' && !actionExpiresAt.value && requestedExpiryElapsed.value) {
    actionError.value = '申请期望到期时间已过期，请填写新的授权到期时间后再批准'
    return
  }
  actionSubmitting.value = true
  actionError.value = ''
  try {
    if (actionType.value === 'APPROVE') {
      const payload: ApplicationApprovePayload = {}
      if (comment) {
        payload.comment = comment
      }
      const iso = toIsoDateTime(actionExpiresAt.value)
      if (iso) {
        payload.expiresAt = iso
      }
      const updated = await approveApplication(target.id, payload)
      ElMessage.success(updated.grantId ? '已批准申请并生成授权' : '已批准申请')
    } else {
      const payload: ApplicationRejectPayload = {}
      if (comment) {
        payload.comment = comment
      }
      await rejectApplication(target.id, payload)
      ElMessage.success('申请已拒绝')
    }
    actionVisible.value = false
    await reloadAfterReview()
  } catch (error) {
    const fallback = actionType.value === 'APPROVE' ? '批准申请失败' : '拒绝申请失败'
    const message = errorText(error, fallback)
    actionError.value =
      error instanceof HttpError && error.status === 409
        ? `${message}（可能：申请已处理/已取消、产品已下架，或不能审批自己的申请；列表已刷新）`
        : message
    if (error instanceof HttpError && (error.status === 403 || error.status === 404 || error.status === 409)) {
      // 状态可能已变化（已审批/已取消/产品下架/权限变化）：刷新审核队列与我的申请。
      await reloadAfterReview()
    }
  } finally {
    actionSubmitting.value = false
  }
}

onMounted(() => {
  if (activeTab.value === 'mine' && canRequestRead.value) {
    void loadMine()
  } else if (activeTab.value === 'review' && canApprove.value) {
    void loadQueue()
  }
})

// 刷新认证信息后若获得对应权限，自动加载当前页签数据。
watch(canRequestRead, (allowed) => {
  if (allowed && activeTab.value === 'mine') {
    void loadMine()
  }
})
watch(canApprove, (allowed) => {
  if (allowed && activeTab.value === 'review') {
    void loadQueue()
  }
})
</script>

<template>
  <div class="page">
    <el-card shadow="never" class="page-card">
      <el-alert
        v-if="!hasAnyAccess"
        title="缺少申请/审批权限"
        type="warning"
        :closable="false"
        show-icon
      />
      <p v-if="!hasAnyAccess" class="no-permission-hint">
        查看“我的申请”需要 market:request:read；查看“审核队列”需要 market:request:approve。当前账号没有这些权限，页面不会请求申请数据。如需提交申请，请前往“产品目录”（market:request:create）。
      </p>

      <template v-if="hasAnyAccess">
        <div class="page-toolbar">
          <div class="page-toolbar-left">
            <el-button v-if="canOpenCatalog" :icon="Goods" @click="goCatalog">产品目录</el-button>
            <el-button v-if="canOpenGrants" :icon="Key" @click="goGrants">我的授权</el-button>
            <span class="muted-text enter-hint">
              申请提交后进入待审批；审批通过自动生成 USER 授权（不发送通知），批准时以最新到期时间/默认 30 天为准。
            </span>
          </div>
          <div class="page-toolbar-right" />
        </div>

        <el-alert
          v-if="canReject && !canApprove"
          title="缺少 market:request:approve 权限"
          type="info"
          :closable="false"
          show-icon
          class="load-alert"
          description="审核队列接口需要 market:request:approve 权限才能查看；仅拥有 market:request:reject 时无法进入审核队列，请联系管理员补充权限。"
        />

        <el-tabs v-model="activeTab" @tab-change="handleTabChange">
          <el-tab-pane v-if="canRequestRead" label="我的申请" name="mine">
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
                    v-for="option in APPLICATION_STATUS_OPTIONS"
                    :key="option.value"
                    :label="option.label"
                    :value="option.value"
                  />
                </el-select>
                <el-button type="primary" :icon="Search" @click="handleMineSearch">查询</el-button>
                <el-button @click="handleMineReset">重置</el-button>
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
              empty-text="暂无申请记录；可在“产品目录”选择已上架产品提交使用申请"
            >
              <el-table-column type="index" label="#" width="60" :index="mineRowIndex" />
              <el-table-column label="申请产品" min-width="200" show-overflow-tooltip>
                <template #default="{ row }">
                  <div class="product-cell">
                    <span class="product-name">{{ row.productName || '—' }}</span>
                    <span class="code-text">
                      {{ row.productCode || shortId(row.productId) }}
                    </span>
                    <el-tag
                      v-if="row.productStatus"
                      size="small"
                      effect="plain"
                      :type="productStatusTag(row.productStatus)"
                    >
                      {{ productStatusLabel(row.productStatus) }}
                    </el-tag>
                  </div>
                </template>
              </el-table-column>
              <el-table-column label="申请用途" min-width="200" show-overflow-tooltip>
                <template #default="{ row }">{{ row.purpose || '—' }}</template>
              </el-table-column>
              <el-table-column label="期望到期时间" width="170">
                <template #default="{ row }">{{ formatDateTime(row.requestedExpiresAt) }}</template>
              </el-table-column>
              <el-table-column label="状态" width="100">
                <template #default="{ row }">
                  <el-tag size="small" effect="plain" :type="applicationStatusTag(row.status)">
                    {{ applicationStatusLabel(row.status) }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="审批人" width="110" show-overflow-tooltip>
                <template #default="{ row }">{{ row.reviewer || '—' }}</template>
              </el-table-column>
              <el-table-column label="审批意见" min-width="170" show-overflow-tooltip>
                <template #default="{ row }">{{ row.reviewComment || '—' }}</template>
              </el-table-column>
              <el-table-column label="申请时间" width="170">
                <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
              </el-table-column>
              <el-table-column label="授权" width="110">
                <template #default="{ row }">
                  <template v-if="row.grantId">
                    <el-tooltip :content="row.grantId" placement="top">
                      <span class="code-text">{{ shortId(row.grantId) }}</span>
                    </el-tooltip>
                  </template>
                  <span v-else class="muted-text">—</span>
                </template>
              </el-table-column>
              <el-table-column label="操作" width="160" fixed="right">
                <template #default="{ row }">
                  <div class="row-actions">
                    <el-button
                      v-if="canCancel && row.status === 'PENDING'"
                      link
                      type="danger"
                      :loading="busyKey === 'cancel-' + row.id"
                      :disabled="busyKey !== ''"
                      @click="handleCancel(row)"
                    >
                      取消申请
                    </el-button>
                    <el-button
                      v-if="row.grantId && canOpenGrants"
                      link
                      type="primary"
                      @click="goGrants"
                    >
                      查看授权
                    </el-button>
                    <span
                      v-if="
                        !(canCancel && row.status === 'PENDING') &&
                        !(row.grantId && canOpenGrants)
                      "
                      class="muted-text"
                    >
                      —
                    </span>
                  </div>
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

          <el-tab-pane v-if="canApprove" label="审核队列" name="review">
            <div class="page-toolbar tab-toolbar">
              <div class="page-toolbar-left">
                <el-select
                  v-model="queueStatus"
                  class="filter-select"
                  @change="handleQueueSearch"
                >
                  <el-option
                    v-for="option in QUEUE_STATUS_OPTIONS"
                    :key="option.value"
                    :label="option.label"
                    :value="option.value"
                  />
                </el-select>
                <el-button type="primary" :icon="Search" @click="handleQueueSearch">查询</el-button>
                <el-button @click="handleQueueReset">重置为待审批</el-button>
                <span class="muted-text">
                  默认仅显示待审批；审批人不能审批自己的申请；批准时生成 USER 授权（需产品仍为已上架）。
                </span>
              </div>
              <div class="page-toolbar-right">
                <el-button :icon="Refresh" :loading="queueLoading" @click="loadQueue">
                  刷新
                </el-button>
              </div>
            </div>

            <el-alert
              v-if="canApprove && !canReject"
              title="当前账号缺少 market:request:reject 权限，仅可批准申请；拒绝按钮不显示。"
              type="info"
              :closable="false"
              show-icon
              class="load-alert"
            />
            <el-alert
              v-if="queueError"
              :title="queueError"
              type="error"
              :closable="false"
              show-icon
              class="load-alert"
            />

            <el-table
              v-loading="queueLoading"
              :data="queueItems"
              row-key="id"
              empty-text="暂无符合条件的申请"
            >
              <el-table-column type="index" label="#" width="60" :index="queueRowIndex" />
              <el-table-column label="申请产品" min-width="200" show-overflow-tooltip>
                <template #default="{ row }">
                  <div class="product-cell">
                    <span class="product-name">{{ row.productName || '—' }}</span>
                    <span class="code-text">
                      {{ row.productCode || shortId(row.productId) }}
                    </span>
                    <el-tag
                      v-if="row.productStatus"
                      size="small"
                      effect="plain"
                      :type="productStatusTag(row.productStatus)"
                    >
                      {{ productStatusLabel(row.productStatus) }}
                    </el-tag>
                  </div>
                </template>
              </el-table-column>
              <el-table-column label="申请人" width="110" show-overflow-tooltip>
                <template #default="{ row }">
                  <span>{{ row.applicant || '—' }}</span>
                  <el-tag
                    v-if="isOwnApplication(row)"
                    size="small"
                    effect="plain"
                    type="warning"
                    class="own-tag"
                  >
                    本人
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="申请用途" min-width="200" show-overflow-tooltip>
                <template #default="{ row }">{{ row.purpose || '—' }}</template>
              </el-table-column>
              <el-table-column label="期望到期时间" width="170">
                <template #default="{ row }">{{ formatDateTime(row.requestedExpiresAt) }}</template>
              </el-table-column>
              <el-table-column label="状态" width="100">
                <template #default="{ row }">
                  <el-tag size="small" effect="plain" :type="applicationStatusTag(row.status)">
                    {{ applicationStatusLabel(row.status) }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="审批信息" min-width="180" show-overflow-tooltip>
                <template #default="{ row }">
                  <div v-if="row.reviewer || row.reviewComment" class="version-cell">
                    <span>{{ row.reviewer || '—' }} · {{ formatDateTime(row.reviewedAt) }}</span>
                    <span class="muted-text">{{ row.reviewComment || '—' }}</span>
                  </div>
                  <span v-else class="muted-text">—</span>
                </template>
              </el-table-column>
              <el-table-column label="申请时间" width="170">
                <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
              </el-table-column>
              <el-table-column label="操作" width="170" fixed="right">
                <template #default="{ row }">
                  <div class="row-actions">
                    <template v-if="row.status === 'PENDING'">
                      <template v-if="isOwnApplication(row)">
                        <span class="muted-text">本人申请不可审批</span>
                      </template>
                      <template v-else>
                        <el-button
                          v-if="canApprove"
                          link
                          type="primary"
                          :icon="CircleCheck"
                          :disabled="actionSubmitting"
                          @click="openAction(row, 'APPROVE')"
                        >
                          批准
                        </el-button>
                        <el-button
                          v-if="canReject"
                          link
                          type="danger"
                          :icon="CircleClose"
                          :disabled="actionSubmitting"
                          @click="openAction(row, 'REJECT')"
                        >
                          拒绝
                        </el-button>
                      </template>
                    </template>
                    <span v-else class="muted-text">—</span>
                  </div>
                </template>
              </el-table-column>
            </el-table>

            <div class="page-pager">
              <el-pagination
                v-model:current-page="queuePage"
                v-model:page-size="queueSize"
                :total="queueTotal"
                :page-sizes="[10, 20, 50]"
                background
                layout="total, sizes, prev, pager, next, jumper"
                @size-change="handleQueueSizeChange"
                @current-change="handleQueueCurrentChange"
              />
            </div>
          </el-tab-pane>
        </el-tabs>
      </template>
    </el-card>

    <!-- 批准 / 拒绝申请 -->
    <el-dialog
      v-model="actionVisible"
      :title="actionType === 'APPROVE' ? '批准申请' : '拒绝申请'"
      width="640px"
      top="9vh"
      :close-on-click-modal="false"
      destroy-on-close
      @closed="handleActionClosed"
    >
      <div class="dialog-body">
        <el-alert
          v-if="actionError"
          :title="actionError"
          type="error"
          :closable="false"
          show-icon
          class="load-alert"
        />
        <template v-if="actionTarget">
          <el-descriptions :column="1" border size="small" class="action-desc">
            <el-descriptions-item label="申请产品">
              {{ actionTarget.productName || '—' }}（{{ actionTarget.productCode || '—' }}）
              <el-tag
                v-if="actionTarget.productStatus"
                size="small"
                effect="plain"
                :type="productStatusTag(actionTarget.productStatus)"
                class="own-tag"
              >
                {{ productStatusLabel(actionTarget.productStatus) }}
              </el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="申请人">
              {{ actionTarget.applicant || '—' }}
            </el-descriptions-item>
            <el-descriptions-item label="申请用途">
              {{ actionTarget.purpose || '—' }}
            </el-descriptions-item>
            <el-descriptions-item label="期望到期时间">
              {{ formatDateTime(actionTarget.requestedExpiresAt) }}
            </el-descriptions-item>
          </el-descriptions>

          <el-alert
            v-if="actionTarget.productStatus && actionTarget.productStatus !== 'PUBLISHED'"
            title="产品当前不在已上架状态"
            type="warning"
            :closable="false"
            show-icon
            class="load-alert"
            description="产品已下架/非上架状态时，后端会拒绝批准（409）；请等待产品重新上架后再审批。"
          />
          <el-alert
            v-if="actionType === 'APPROVE' && requestedExpiryElapsed"
            title="申请期望到期时间已过期"
            type="warning"
            :closable="false"
            show-icon
            class="load-alert"
            description="批准时若留空到期时间，后端会以 400 拒绝；请在下方填写一个新的授权到期时间（必须晚于当前时间）。"
          />

          <el-form label-position="top" @submit.prevent>
            <el-form-item v-if="actionType === 'APPROVE'" label="授权到期时间（可选）">
              <el-date-picker
                v-model="actionExpiresAt"
                type="datetime"
                class="full-width"
                placeholder="留空：优先使用申请期望到期时间，否则默认批准后 30 天"
                :disabled-date="disablePastDate"
              />
              <div class="form-hint">
                填写则覆盖申请期望到期时间，且必须晚于当前时间。到期由 expires_at 判定：到期后交付会被拒绝；不发送通知，请申请人自行查看“我的授权”。
              </div>
            </el-form-item>
            <el-form-item label="审批意见（可选）">
              <el-input
                v-model="actionComment"
                type="textarea"
                :rows="3"
                maxlength="1024"
                show-word-limit
                :placeholder="actionType === 'APPROVE' ? '可选；填写审批意见' : '可选；填写拒绝原因'"
              />
            </el-form-item>
          </el-form>

          <el-alert
            :title="
              actionType === 'APPROVE'
                ? '批准后立即生成 USER 授权（subject=申请人）；同一申请最多一个授权；批准时产品必须仍为 PUBLISHED。'
                : '拒绝后申请状态变为 REJECTED，不生成授权；申请人可重新提交申请。'
            "
            type="info"
            :closable="false"
            show-icon
          />
        </template>
      </div>
      <template #footer>
        <el-button @click="actionVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="actionSubmitting"
          :disabled="!actionTarget"
          @click="submitAction"
        >
          {{ actionType === 'APPROVE' ? '批准并生成授权' : '拒绝申请' }}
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

.own-tag {
  margin-left: 6px;
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 2px;
}

.action-desc {
  margin-bottom: 14px;
}

.dialog-body {
  min-height: 80px;
}
</style>
