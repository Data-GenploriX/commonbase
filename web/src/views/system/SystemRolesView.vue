<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import {
  ElMessage,
  ElMessageBox,
  type FormInstance,
  type FormRules,
  type TreeInstance,
} from 'element-plus'
import { Edit, Lock, Plus, Refresh } from '@element-plus/icons-vue'

import { fetchResourceTree } from '@/api/resources'
import {
  assignRoleResources,
  createRole,
  listRoles,
  updateRole,
} from '@/api/roles'
import { useAuth } from '@/stores/auth'
import type { ResourceView, RoleView } from '@/types/api'
import { errorText, showErrorMessage } from '@/utils/feedback'
import { formatDateTime } from '@/utils/format'
import { createLatestRequest, runLatest } from '@/utils/latestRequest'
import {
  flattenResourceTree,
  resourceTypeLabel,
  resourceTypeTag,
} from '@/utils/resource'

const auth = useAuth()

const canRead = computed(() => auth.hasPermission('system:role:read'))
const isAdmin = computed(() => auth.hasRole('ADMIN'))
const canCreate = computed(() => auth.hasPermission('system:role:create'))
const canUpdate = computed(() => auth.hasPermission('system:role:update'))
const hasAssignResourceCode = computed(() => auth.hasPermission('system:role:assign-resource'))
// 后端 PUT /system/roles/{id}/resources 同时要求 system:role:assign-resource 与 ROLE_ADMIN。
const canAssignResource = computed(() => hasAssignResourceCode.value && isAdmin.value)
const canReadResources = computed(() => auth.hasPermission('system:resource:read'))

const roles = ref<RoleView[]>([])
const total = ref(0)
const loading = ref(false)
const loadError = ref('')
const togglingId = ref<number | null>(null)
const listRequest = createLatestRequest()

async function loadRoles(): Promise<void> {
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
        roles.value = Array.isArray(result.items) ? result.items : []
        total.value = typeof result.total === 'number' ? result.total : roles.value.length
      },
      onError: (error) => {
        loadError.value = errorText(error, '加载角色列表失败')
      },
      onSettled: () => {
        loading.value = false
      },
    },
    () => listRoles(),
  )
}

function resourceCount(rawRow: unknown): number {
  const row = rawRow as RoleView
  return Array.isArray(row.resourceIds) ? row.resourceIds.length : 0
}

/** ADMIN 角色由后端特判拥有全部启用资源，不参与逐条授权，也不可停用。 */
function isAdminRole(rawRow: unknown): boolean {
  const row = rawRow as RoleView
  return row.code === 'ADMIN'
}

/* ---------------- 新建 / 编辑角色 ---------------- */

type FormMode = 'create' | 'edit'

const formVisible = ref(false)
const formMode = ref<FormMode>('create')
const editingId = ref<number | null>(null)
const formRef = ref<FormInstance>()
const saving = ref(false)
const form = reactive({
  code: '',
  name: '',
  enabled: true,
})
const isEdit = computed(() => formMode.value === 'edit')
const editingIsAdmin = computed(() => isEdit.value && form.code === 'ADMIN')

const rules = computed<FormRules>(() => ({
  code: isEdit.value
    ? []
    : [
        { required: true, message: '请输入角色编码', trigger: 'blur' },
        { max: 64, message: '角色编码不超过 64 个字符', trigger: 'blur' },
      ],
  name: [
    { required: true, message: '请输入角色名称', trigger: 'blur' },
    { max: 128, message: '角色名称不超过 128 个字符', trigger: 'blur' },
  ],
}))

function openCreate(): void {
  formMode.value = 'create'
  editingId.value = null
  form.code = ''
  form.name = ''
  form.enabled = true
  formVisible.value = true
  void nextTick(() => formRef.value?.clearValidate())
}

function openEdit(rawRow: unknown): void {
  const row = rawRow as RoleView
  formMode.value = 'edit'
  editingId.value = row.id
  form.code = row.code
  form.name = row.name
  form.enabled = row.enabled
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
      await createRole({
        code: form.code.trim(),
        name: form.name.trim(),
        enabled: form.enabled,
      })
      ElMessage.success('角色已创建')
    } else if (editingId.value !== null) {
      await updateRole(editingId.value, {
        name: form.name.trim(),
        enabled: form.enabled,
      })
      ElMessage.success('角色已更新')
    }
    formVisible.value = false
    await loadRoles()
  } catch (error) {
    showErrorMessage(error, '保存角色失败')
  } finally {
    saving.value = false
  }
}

/* ---------------- 启用 / 停用 ---------------- */

async function handleToggleEnabled(
  rawRow: unknown,
  value: string | number | boolean,
): Promise<void> {
  const row = rawRow as RoleView
  const nextEnabled = Boolean(value)
  if (nextEnabled === row.enabled || togglingId.value !== null) {
    return
  }
  if (row.code === 'ADMIN' && !nextEnabled) {
    ElMessage.warning('ADMIN 角色默认拥有全部启用资源，不可停用')
    return
  }
  // 确认框弹出前先占用行级锁，防止确认期间重复触发导致并发停用/启用。
  togglingId.value = row.id
  try {
    if (!nextEnabled) {
      try {
        await ElMessageBox.confirm(
          `停用后拥有「${row.name}」的用户将在下一次请求失去该角色权限，确认停用？`,
          '停用角色',
          { type: 'warning', confirmButtonText: '停用', cancelButtonText: '取消' },
        )
      } catch {
        return
      }
    }
    const updated = await updateRole(row.id, { name: row.name, enabled: nextEnabled })
    row.enabled = typeof updated.enabled === 'boolean' ? updated.enabled : nextEnabled
    ElMessage.success(nextEnabled ? '角色已启用' : '角色已停用')
  } catch (error) {
    showErrorMessage(error, '更新角色状态失败')
    await loadRoles()
  } finally {
    togglingId.value = null
  }
}

/* ---------------- 分配权限资源 ---------------- */

const assignVisible = ref(false)
const assignSaving = ref(false)
const assignLoading = ref(false)
const assignRole = ref<RoleView | null>(null)
const assignError = ref('')
const resourceTree = ref<ResourceView[]>([])
const treeRef = ref<TreeInstance>()
const assignRequest = createLatestRequest()

async function openAssign(rawRow: unknown): Promise<void> {
  if (!canAssignResource.value) {
    return
  }
  const row = rawRow as RoleView
  if (row.code === 'ADMIN') {
    ElMessage.info('ADMIN 角色默认拥有全部启用资源，无需分配权限')
    return
  }
  const token = assignRequest.begin()
  assignRole.value = row
  assignError.value = ''
  resourceTree.value = []
  assignVisible.value = false
  assignLoading.value = false
  if (canReadResources.value) {
    assignLoading.value = true
    try {
      const result = await fetchResourceTree()
      if (!assignRequest.isCurrent(token)) {
        return
      }
      resourceTree.value = Array.isArray(result.items) ? result.items : []
    } catch (error) {
      if (!assignRequest.isCurrent(token)) {
        return
      }
      assignError.value = errorText(error, '加载权限资源失败')
    } finally {
      if (assignRequest.isCurrent(token)) {
        assignLoading.value = false
      }
    }
  }
  if (!assignRequest.isCurrent(token)) {
    return
  }
  assignVisible.value = true
  await nextTick()
  if (!treeRef.value) {
    await nextTick()
  }
  const validIds = new Set(flattenResourceTree(resourceTree.value).map((node) => node.id))
  const checked = (Array.isArray(row.resourceIds) ? row.resourceIds : []).filter((id) =>
    validIds.has(id),
  )
  treeRef.value?.setCheckedKeys(checked)
}

function checkAllResources(): void {
  treeRef.value?.setCheckedKeys(flattenResourceTree(resourceTree.value).map((node) => node.id))
}

function clearAllResources(): void {
  treeRef.value?.setCheckedKeys([])
}

async function submitAssign(): Promise<void> {
  if (!canAssignResource.value || !assignRole.value || assignSaving.value) {
    return
  }
  if (assignRole.value.code === 'ADMIN') {
    ElMessage.warning('ADMIN 角色默认拥有全部启用资源，无需分配权限')
    assignVisible.value = false
    return
  }
  const checked = treeRef.value?.getCheckedKeys() ?? []
  const resourceIds = checked
    .map((key) => Number(key))
    .filter((key) => Number.isFinite(key))
  assignSaving.value = true
  try {
    await assignRoleResources(assignRole.value.id, resourceIds)
    ElMessage.success('权限资源已更新')
    assignVisible.value = false
    await loadRoles()
  } catch (error) {
    showErrorMessage(error, '分配权限资源失败')
  } finally {
    assignSaving.value = false
  }
}

onMounted(() => {
  if (canRead.value) {
    void loadRoles()
  }
})

// 刷新认证信息后若获得读取权限，自动加载列表。
watch(canRead, (allowed) => {
  if (allowed) {
    void loadRoles()
  }
})
</script>

<template>
  <div class="page">
    <el-card shadow="never" class="page-card">
      <el-alert
        v-if="!canRead"
        title="缺少 system:role:read 权限"
        type="warning"
        :closable="false"
        show-icon
      />
      <p v-if="!canRead" class="no-permission-hint">
        当前账号没有查看角色列表的权限，页面不会请求角色或权限资源。请联系管理员分配
        system:role:read 权限，然后刷新认证信息或重新进入本页。
      </p>

      <div v-if="canRead" class="page-toolbar">
        <div class="page-toolbar-left">
          <span class="toolbar-title">角色列表</span>
          <span class="muted-text">
            角色编码创建后不可修改；ADMIN 默认拥有全部启用资源，不可停用或分配权限。
          </span>
          <span v-if="hasAssignResourceCode && !isAdmin" class="muted-text">
            分配权限需同时具备 ADMIN 角色，当前账号不显示该操作
          </span>
        </div>
        <div class="page-toolbar-right">
          <el-button :icon="Refresh" :loading="loading" @click="loadRoles">刷新</el-button>
          <el-button v-if="canCreate" type="primary" :icon="Plus" @click="openCreate">
            新建角色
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

      <el-table v-if="canRead" v-loading="loading" :data="roles" row-key="id" empty-text="暂无角色">
        <el-table-column type="index" label="#" width="60" />
        <el-table-column prop="code" label="角色编码" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="code-text">{{ row.code }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="name" label="角色名称" min-width="160" show-overflow-tooltip />
        <el-table-column label="状态" width="96" align="center">
          <template #default="{ row }">
            <el-tooltip
              v-if="isAdminRole(row)"
              content="ADMIN 角色默认拥有全部启用资源，不可停用"
              placement="top"
            >
              <span class="switch-wrap">
                <el-switch :model-value="row.enabled" disabled />
              </span>
            </el-tooltip>
            <el-switch
              v-else-if="canUpdate"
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
        <el-table-column label="权限资源" width="120" align="center">
          <template #default="{ row }">
            <el-tag size="small" effect="plain" type="info">
              {{ resourceCount(row) }} 项
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="240" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button v-if="canUpdate" link type="primary" :icon="Edit" @click="openEdit(row)">
                编辑
              </el-button>
              <template v-if="canAssignResource">
                <el-tooltip
                  v-if="isAdminRole(row)"
                  content="ADMIN 默认拥有全部启用资源，无需分配权限"
                  placement="top"
                >
                  <span class="action-tip">
                    <el-button link type="primary" :icon="Lock" disabled>分配权限</el-button>
                  </span>
                </el-tooltip>
                <el-button
                  v-else
                  link
                  type="primary"
                  :icon="Lock"
                  @click="openAssign(row)"
                >
                  分配权限
                </el-button>
              </template>
              <span v-if="!canUpdate && !canAssignResource" class="muted-text">—</span>
            </div>
          </template>
        </el-table-column>
      </el-table>

      <div v-if="canRead" class="role-summary muted-text">共 {{ total }} 个角色</div>
    </el-card>

    <!-- 新建 / 编辑角色 -->
    <el-dialog
      v-model="formVisible"
      :title="isEdit ? '编辑角色' : '新建角色'"
      width="480px"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <el-form ref="formRef" :model="form" :rules="rules" label-width="88px" @submit.prevent>
        <el-form-item label="角色编码" prop="code">
          <el-input
            v-model="form.code"
            :disabled="isEdit"
            placeholder="例如 ANALYST，创建后不可修改"
            maxlength="64"
            autocomplete="off"
          />
        </el-form-item>
        <el-form-item label="角色名称" prop="name">
          <el-input v-model="form.name" placeholder="请输入角色名称" maxlength="128" />
        </el-form-item>
        <el-form-item label="状态">
          <el-tooltip
            v-if="editingIsAdmin"
            content="ADMIN 角色默认拥有全部启用资源，不可停用"
            placement="top"
          >
            <span class="switch-wrap">
              <el-switch v-model="form.enabled" disabled active-text="启用" inactive-text="停用" />
            </span>
          </el-tooltip>
          <el-switch v-else v-model="form.enabled" active-text="启用" inactive-text="停用" />
          <div v-if="editingIsAdmin" class="form-hint">ADMIN 角色不可停用；仅可修改角色名称。</div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="formVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitForm">保存</el-button>
      </template>
    </el-dialog>

    <!-- 分配权限资源 -->
    <el-dialog
      v-model="assignVisible"
      title="分配权限资源"
      width="640px"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <p class="dialog-desc">
        为角色「{{ assignRole?.name || assignRole?.code || '—' }}」勾选可访问的菜单与接口权限；
        变更在拥有该角色的用户下一次请求立即生效。
      </p>

      <el-alert
        v-if="!canReadResources"
        title="缺少 system:resource:read 权限，无法加载权限资源树。"
        type="warning"
        :closable="false"
        show-icon
        class="assign-alert"
      />
      <el-alert
        v-else-if="assignError"
        :title="assignError"
        type="error"
        :closable="false"
        show-icon
        class="assign-alert"
      />

      <div v-if="canReadResources && !assignError" class="assign-toolbar">
        <el-button size="small" :disabled="assignLoading" @click="checkAllResources">
          全选
        </el-button>
        <el-button size="small" :disabled="assignLoading" @click="clearAllResources">
          清空
        </el-button>
        <span class="form-hint tree-hint">
          父子节点不联动：父级菜单需单独勾选，解除勾选也不会级联子节点。
        </span>
      </div>

      <el-tree
        v-if="canReadResources && !assignError"
        ref="treeRef"
        v-loading="assignLoading"
        :data="resourceTree"
        node-key="id"
        show-checkbox
        check-strictly
        default-expand-all
        :props="{ label: 'name', children: 'children' }"
        class="resource-tree"
      >
        <template #default="{ data }">
          <span class="tree-node">
            <span class="tree-name">{{ data.name }}</span>
            <el-tag size="small" effect="plain" :type="resourceTypeTag(data.type)">
              {{ resourceTypeLabel(data.type) }}
            </el-tag>
            <span class="tree-code">{{ data.code }}</span>
            <el-tag v-if="data.enabled === false" size="small" type="info" effect="plain">
              停用
            </el-tag>
          </span>
        </template>
      </el-tree>
      <el-empty
        v-else-if="canReadResources && !assignError && !assignLoading"
        description="暂无权限资源"
        :image-size="60"
      />

      <template #footer>
        <el-button @click="assignVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="assignSaving"
          :disabled="!canReadResources || !!assignError || assignLoading"
          @click="submitAssign"
        >
          保存权限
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

.toolbar-title {
  font-size: 14px;
  font-weight: 600;
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 2px;
}

.switch-wrap,
.action-tip {
  display: inline-flex;
  align-items: center;
}

.role-summary {
  margin-top: 12px;
  font-size: 12px;
}

.assign-alert {
  margin-bottom: 12px;
}

.assign-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 10px;
}

.tree-hint {
  margin-top: 0;
}

.resource-tree {
  max-height: 360px;
  padding: 8px;
  overflow-y: auto;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
}

.tree-node {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.tree-code {
  color: var(--el-text-color-secondary);
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  font-size: 12px;
}
</style>
