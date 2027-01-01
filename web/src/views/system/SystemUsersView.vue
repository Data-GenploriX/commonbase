<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import {
  ElMessage,
  ElMessageBox,
  type FormInstance,
  type FormRules,
} from 'element-plus'
import { Edit, Key, Plus, Refresh, Search, UserFilled } from '@element-plus/icons-vue'

import { listRoles } from '@/api/roles'
import {
  assignUserRoles,
  createUser,
  listUsers,
  resetUserPassword,
  updateUser,
} from '@/api/users'
import { useAuth } from '@/stores/auth'
import type { RoleView, UserView } from '@/types/api'
import { errorText, showErrorMessage } from '@/utils/feedback'
import { formatDateTime } from '@/utils/format'
import { createLatestRequest, runLatest } from '@/utils/latestRequest'

const auth = useAuth()

const canRead = computed(() => auth.hasPermission('system:user:read'))
const isAdmin = computed(() => auth.hasRole('ADMIN'))
const canCreate = computed(() => auth.hasPermission('system:user:create'))
const canUpdate = computed(() => auth.hasPermission('system:user:update'))
const hasAssignRoleCode = computed(() => auth.hasPermission('system:user:assign-role'))
// 后端 PUT /system/users/{id}/roles 同时要求 system:user:assign-role 与 ROLE_ADMIN。
const canAssignRole = computed(() => hasAssignRoleCode.value && isAdmin.value)
const canResetPassword = computed(() => auth.hasPermission('system:user:reset-password'))
const canReadRoles = computed(() => auth.hasPermission('system:role:read'))

const keyword = ref('')
const page = ref(1)
const size = ref(20)
const total = ref(0)
const items = ref<UserView[]>([])
const loading = ref(false)
const loadError = ref('')
const togglingId = ref<number | null>(null)
const listRequest = createLatestRequest()

function rowIndex(index: number): number {
  return (page.value - 1) * size.value + index + 1
}

async function loadUsers(): Promise<void> {
  // 没有 system:user:read 权限时不发起请求，由模板展示缺少权限说明。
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
        loadError.value = errorText(error, '加载用户列表失败')
      },
      onSettled: () => {
        loading.value = false
      },
    },
    () =>
      listUsers({
        page: page.value,
        size: size.value,
        keyword: keyword.value.trim() || undefined,
      }),
  )
}

function handleSearch(): void {
  page.value = 1
  void loadUsers()
}

function handleReset(): void {
  keyword.value = ''
  page.value = 1
  void loadUsers()
}

function handleSizeChange(): void {
  page.value = 1
  void loadUsers()
}

function handleCurrentChange(): void {
  void loadUsers()
}

/* ---------------- 角色下拉数据 ---------------- */

const allRoles = ref<RoleView[]>([])
const rolesLoaded = ref(false)
const rolesLoading = ref(false)
const rolesLoadError = ref('')

const roleOptions = computed(() =>
  allRoles.value.map((role) => ({
    value: role.id,
    label: `${role.name || role.code}（${role.code}）${role.enabled ? '' : ' · 已停用'}`,
  })),
)

async function ensureRoles(force = false): Promise<void> {
  if (!canReadRoles.value || rolesLoading.value) {
    return
  }
  if (rolesLoaded.value && !force) {
    return
  }
  rolesLoading.value = true
  rolesLoadError.value = ''
  try {
    const result = await listRoles()
    allRoles.value = Array.isArray(result.items) ? result.items : []
    rolesLoaded.value = true
  } catch (error) {
    rolesLoadError.value = errorText(error, '加载角色列表失败')
  } finally {
    rolesLoading.value = false
  }
}

/* ---------------- 新建 / 编辑用户 ---------------- */

type FormMode = 'create' | 'edit'

const formVisible = ref(false)
const formMode = ref<FormMode>('create')
const editingId = ref<number | null>(null)
const formRef = ref<FormInstance>()
const saving = ref(false)
const form = reactive({
  username: '',
  password: '',
  displayName: '',
  enabled: true,
  roleIds: [] as number[],
})
const isEdit = computed(() => formMode.value === 'edit')

const rules = computed<FormRules>(() => ({
  username: isEdit.value
    ? []
    : [
        { required: true, message: '请输入用户名', trigger: 'blur' },
        { max: 64, message: '用户名不超过 64 个字符', trigger: 'blur' },
      ],
  password: isEdit.value
    ? []
    : [{ required: true, message: '请输入初始密码', trigger: 'blur' }],
  displayName: [
    { required: true, message: '请输入显示名', trigger: 'blur' },
    { max: 128, message: '显示名不超过 128 个字符', trigger: 'blur' },
  ],
}))

function openCreate(): void {
  formMode.value = 'create'
  editingId.value = null
  form.username = ''
  form.password = ''
  form.displayName = ''
  form.enabled = true
  form.roleIds = []
  formVisible.value = true
  void ensureRoles()
  void nextTick(() => formRef.value?.clearValidate())
}

function openEdit(rawRow: unknown): void {
  const row = rawRow as UserView
  formMode.value = 'edit'
  editingId.value = row.id
  form.username = row.username
  form.password = ''
  form.displayName = row.displayName
  form.enabled = row.enabled
  form.roleIds = Array.isArray(row.roles) ? row.roles.map((role) => role.id) : []
  formVisible.value = true
  void nextTick(() => formRef.value?.clearValidate())
}

async function submitForm(): Promise<void> {
  const instance = formRef.value
  if (!instance || saving.value) {
    return
  }
  const valid = await instance.validate().catch(() => false)
  if (!valid) {
    return
  }
  saving.value = true
  try {
    if (formMode.value === 'create') {
      await createUser({
        username: form.username.trim(),
        password: form.password,
        displayName: form.displayName.trim(),
        enabled: form.enabled,
        roleIds: [...form.roleIds],
      })
      ElMessage.success('用户已创建')
    } else if (editingId.value !== null) {
      await updateUser(editingId.value, {
        displayName: form.displayName.trim(),
        enabled: form.enabled,
      })
      ElMessage.success('用户已更新')
    }
    formVisible.value = false
    await loadUsers()
  } catch (error) {
    showErrorMessage(error, '保存用户失败')
  } finally {
    saving.value = false
  }
}

/* ---------------- 启用 / 停用 ---------------- */

async function handleToggleEnabled(
  rawRow: unknown,
  value: string | number | boolean,
): Promise<void> {
  const row = rawRow as UserView
  const nextEnabled = Boolean(value)
  if (nextEnabled === row.enabled || togglingId.value !== null) {
    return
  }
  // 确认框弹出前先占用行级锁：避免确认框期间重复点击导致同一用户被并发停用/启用。
  togglingId.value = row.id
  try {
    if (!nextEnabled) {
      try {
        await ElMessageBox.confirm(
          `停用后「${row.username}」的下一次请求将立即失效，确认停用？`,
          '停用用户',
          { type: 'warning', confirmButtonText: '停用', cancelButtonText: '取消' },
        )
      } catch {
        return
      }
    }
    const updated = await updateUser(row.id, {
      displayName: row.displayName,
      enabled: nextEnabled,
    })
    row.enabled = typeof updated.enabled === 'boolean' ? updated.enabled : nextEnabled
    ElMessage.success(nextEnabled ? '用户已启用' : '用户已停用')
  } catch (error) {
    showErrorMessage(error, '更新用户状态失败')
    await loadUsers()
  } finally {
    togglingId.value = null
  }
}

/* ---------------- 分配角色 ---------------- */

const assignVisible = ref(false)
const assignSaving = ref(false)
const assignUser = ref<UserView | null>(null)
const assignRoleIds = ref<number[]>([])

async function openAssign(rawRow: unknown): Promise<void> {
  if (!canAssignRole.value) {
    return
  }
  const row = rawRow as UserView
  assignUser.value = row
  assignRoleIds.value = Array.isArray(row.roles) ? row.roles.map((role) => role.id) : []
  assignVisible.value = true
  await ensureRoles()
}

async function submitAssign(): Promise<void> {
  if (!canAssignRole.value || !assignUser.value || assignSaving.value) {
    return
  }
  assignSaving.value = true
  try {
    const updated = await assignUserRoles(assignUser.value.id, [...assignRoleIds.value])
    ElMessage.success('角色已更新')
    assignVisible.value = false
    // 用返回值即时刷新当前行，避免整表等待。
    const index = items.value.findIndex((item) => item.id === updated.id)
    if (index >= 0) {
      items.value[index] = { ...items.value[index], ...updated }
    }
  } catch (error) {
    showErrorMessage(error, '分配角色失败')
  } finally {
    assignSaving.value = false
  }
}

/* ---------------- 重置密码 ---------------- */

const resetVisible = ref(false)
const resetSaving = ref(false)
const resetUser = ref<UserView | null>(null)
const resetFormRef = ref<FormInstance>()
const resetForm = reactive({
  password: '',
  confirmPassword: '',
})
const resetRules: FormRules = {
  password: [{ required: true, message: '请输入新密码', trigger: 'blur' }],
  confirmPassword: [
    { required: true, message: '请再次输入新密码', trigger: 'blur' },
    {
      validator: (_rule: unknown, value: unknown, callback: (error?: string | Error) => void) => {
        if (value !== resetForm.password) {
          callback(new Error('两次输入的密码不一致'))
          return
        }
        callback()
      },
      trigger: 'blur',
    },
  ],
}

function openReset(rawRow: unknown): void {
  const row = rawRow as UserView
  resetUser.value = row
  resetForm.password = ''
  resetForm.confirmPassword = ''
  resetVisible.value = true
  void nextTick(() => resetFormRef.value?.clearValidate())
}

async function submitReset(): Promise<void> {
  const instance = resetFormRef.value
  if (!instance || !resetUser.value || resetSaving.value) {
    return
  }
  const valid = await instance.validate().catch(() => false)
  if (!valid) {
    return
  }
  resetSaving.value = true
  try {
    await resetUserPassword(resetUser.value.id, resetForm.password)
    ElMessage.success(`已重置「${resetUser.value.username}」的密码`)
    resetVisible.value = false
  } catch (error) {
    showErrorMessage(error, '重置密码失败')
  } finally {
    resetSaving.value = false
  }
}

onMounted(() => {
  if (canRead.value) {
    void loadUsers()
    void ensureRoles()
  }
})

// 刷新认证信息后若获得读取权限，自动加载列表。
watch(canRead, (allowed) => {
  if (allowed) {
    void loadUsers()
    void ensureRoles()
  }
})
</script>

<template>
  <div class="page">
    <el-card shadow="never" class="page-card">
      <el-alert
        v-if="!canRead"
        title="缺少 system:user:read 权限"
        type="warning"
        :closable="false"
        show-icon
      />
      <p v-if="!canRead" class="no-permission-hint">
        当前账号没有查看用户列表的权限，页面不会请求用户或角色列表。请联系管理员分配
        system:user:read 权限，然后刷新认证信息或重新进入本页。
      </p>

      <div v-if="canRead" class="page-toolbar">
        <div class="page-toolbar-left">
          <el-input
            v-model="keyword"
            placeholder="搜索用户名或显示名"
            clearable
            :prefix-icon="Search"
            class="page-search"
            @keyup.enter="handleSearch"
            @clear="handleSearch"
          />
          <el-button type="primary" :icon="Search" @click="handleSearch">查询</el-button>
          <el-button @click="handleReset">重置</el-button>
          <span v-if="hasAssignRoleCode && !isAdmin" class="muted-text">
            分配角色需同时具备 ADMIN 角色，当前账号不显示该操作
          </span>
        </div>
        <div class="page-toolbar-right">
          <el-button :icon="Refresh" :loading="loading" @click="loadUsers">刷新</el-button>
          <el-button v-if="canCreate" type="primary" :icon="Plus" @click="openCreate">
            新建用户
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

      <el-table v-if="canRead" v-loading="loading" :data="items" row-key="id" empty-text="暂无用户">
        <el-table-column type="index" label="#" width="60" :index="rowIndex" />
        <el-table-column prop="username" label="用户名" min-width="140" show-overflow-tooltip />
        <el-table-column prop="displayName" label="显示名" min-width="150" show-overflow-tooltip />
        <el-table-column label="角色" min-width="180">
          <template #default="{ row }">
            <template v-if="row.roles && row.roles.length">
              <el-tag
                v-for="role in row.roles"
                :key="role.id"
                size="small"
                effect="plain"
                class="role-tag"
              >
                {{ role.name || role.code }}
              </el-tag>
            </template>
            <span v-else class="muted-text">未分配</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="96" align="center">
          <template #default="{ row }">
            <el-switch
              v-if="canUpdate"
              :model-value="row.enabled"
              :loading="togglingId === row.id"
              :disabled="togglingId !== null"
              @change="(value: string | number | boolean) => handleToggleEnabled(row, value)"
            />
            <el-tag v-else :type="row.enabled ? 'success' : 'info'" effect="plain" size="small">
              {{ row.enabled ? '启用' : '停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="300" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button v-if="canUpdate" link type="primary" :icon="Edit" @click="openEdit(row)">
                编辑
              </el-button>
              <el-button
                v-if="canAssignRole"
                link
                type="primary"
                :icon="UserFilled"
                @click="openAssign(row)"
              >
                分配角色
              </el-button>
              <el-button
                v-if="canResetPassword"
                link
                type="primary"
                :icon="Key"
                @click="openReset(row)"
              >
                重置密码
              </el-button>
              <span v-if="!canUpdate && !canAssignRole && !canResetPassword" class="muted-text">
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

    <!-- 新建 / 编辑 -->
    <el-dialog
      v-model="formVisible"
      :title="isEdit ? '编辑用户' : '新建用户'"
      width="520px"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <el-form ref="formRef" :model="form" :rules="rules" label-width="88px" @submit.prevent>
        <el-form-item label="用户名" prop="username">
          <el-input
            v-model="form.username"
            :disabled="isEdit"
            placeholder="登录用户名，创建后不可修改"
            maxlength="64"
            autocomplete="off"
          />
        </el-form-item>
        <el-form-item v-if="!isEdit" label="初始密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            placeholder="请输入初始密码"
            autocomplete="new-password"
          />
        </el-form-item>
        <el-form-item label="显示名" prop="displayName">
          <el-input v-model="form.displayName" placeholder="请输入显示名" maxlength="128" />
        </el-form-item>
        <el-form-item label="状态">
          <el-switch v-model="form.enabled" active-text="启用" inactive-text="停用" />
        </el-form-item>
        <el-form-item v-if="!isEdit" label="角色">
          <el-select
            v-model="form.roleIds"
            multiple
            collapse-tags
            collapse-tags-tooltip
            clearable
            placeholder="可不分配角色"
            class="full-width"
            :loading="rolesLoading"
            :disabled="!canReadRoles"
          >
            <el-option
              v-for="option in roleOptions"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
          <div v-if="!canReadRoles" class="form-hint">
            缺少 system:role:read 权限，无法加载角色列表；可创建后再由有权限的用户分配角色。
          </div>
          <div v-else-if="rolesLoadError" class="form-hint error-text">
            {{ rolesLoadError }}
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="formVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitForm">保存</el-button>
      </template>
    </el-dialog>

    <!-- 分配角色 -->
    <el-dialog
      v-model="assignVisible"
      title="分配角色"
      width="520px"
      :close-on-click-modal="false"
    >
      <p class="dialog-desc">
        为用户「{{ assignUser?.displayName || assignUser?.username || '—' }}」分配角色；
        变更会在该用户的下一次请求立即生效。
      </p>
      <el-select
        v-model="assignRoleIds"
        multiple
        collapse-tags
        collapse-tags-tooltip
        clearable
        placeholder="请选择角色"
        class="full-width"
        :loading="rolesLoading"
        :disabled="!canReadRoles"
      >
        <el-option
          v-for="option in roleOptions"
          :key="option.value"
          :label="option.label"
          :value="option.value"
        />
      </el-select>
      <div v-if="!canReadRoles" class="form-hint">
        缺少 system:role:read 权限，无法加载角色列表。
      </div>
      <div v-else-if="rolesLoadError" class="form-hint error-text">{{ rolesLoadError }}</div>
      <template #footer>
        <el-button @click="assignVisible = false">取消</el-button>
        <el-button type="primary" :loading="assignSaving" @click="submitAssign">
          保存角色
        </el-button>
      </template>
    </el-dialog>

    <!-- 重置密码 -->
    <el-dialog
      v-model="resetVisible"
      title="重置密码"
      width="460px"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <p class="dialog-desc">
        为用户「{{ resetUser?.displayName || resetUser?.username || '—' }}」设置新密码；
        新密码立即生效，请通过安全渠道告知用户。
      </p>
      <el-form
        ref="resetFormRef"
        :model="resetForm"
        :rules="resetRules"
        label-width="96px"
        @submit.prevent
      >
        <el-form-item label="新密码" prop="password">
          <el-input
            v-model="resetForm.password"
            type="password"
            show-password
            placeholder="请输入新密码"
            autocomplete="new-password"
          />
        </el-form-item>
        <el-form-item label="确认新密码" prop="confirmPassword">
          <el-input
            v-model="resetForm.confirmPassword"
            type="password"
            show-password
            placeholder="请再次输入新密码"
            autocomplete="new-password"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="resetVisible = false">取消</el-button>
        <el-button type="primary" :loading="resetSaving" @click="submitReset">
          重置密码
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

.role-tag {
  margin: 2px 4px 2px 0;
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 2px;
}
</style>
