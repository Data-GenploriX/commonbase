<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import {
  ElMessage,
  ElMessageBox,
  type FormInstance,
  type FormRules,
} from 'element-plus'
import { Delete, Edit, Expand, Fold, Plus, Refresh } from '@element-plus/icons-vue'

import {
  createResource,
  deleteResource,
  fetchResourceTree,
  updateResource,
  type ResourcePayload,
} from '@/api/resources'
import { useAuth } from '@/stores/auth'
import type { ResourceType, ResourceView } from '@/types/api'
import { errorText, showErrorMessage } from '@/utils/feedback'
import { createLatestRequest, runLatest } from '@/utils/latestRequest'
import {
  buildResourceOptions,
  flattenResourceTree,
  resourceTypeLabel,
  resourceTypeTag,
} from '@/utils/resource'

const auth = useAuth()

const canRead = computed(() => auth.hasPermission('system:resource:read'))
const canCreate = computed(() => auth.hasPermission('system:resource:create'))
const canUpdate = computed(() => auth.hasPermission('system:resource:update'))
const canDelete = computed(() => auth.hasPermission('system:resource:delete'))

const tree = ref<ResourceView[]>([])
const loading = ref(false)
const loadError = ref('')
const listRequest = createLatestRequest()
const expandAll = ref(true)
const tableKey = ref(0)
const deletingId = ref<number | null>(null)

function normalizeResourceNode(raw: ResourceView): ResourceView {
  const children = Array.isArray(raw.children) ? raw.children.map(normalizeResourceNode) : []
  return {
    id: raw.id,
    parentId: raw.parentId ?? null,
    code: raw.code ?? '',
    name: raw.name ?? '',
    type: raw.type ?? 'MENU',
    path: raw.path ?? null,
    method: raw.method ?? null,
    sortOrder: typeof raw.sortOrder === 'number' ? raw.sortOrder : 0,
    enabled: raw.enabled !== false,
    children,
  }
}

const resourceTotal = computed(() => flattenResourceTree(tree.value).length)

async function loadResources(): Promise<void> {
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
        tree.value = Array.isArray(result.items) ? result.items.map(normalizeResourceNode) : []
      },
      onError: (error) => {
        loadError.value = errorText(error, '加载菜单与权限资源失败')
      },
      onSettled: () => {
        loading.value = false
      },
    },
    () => fetchResourceTree(),
  )
}

function toggleExpand(): void {
  expandAll.value = !expandAll.value
  tableKey.value += 1
}

/* ---------------- 新建 / 编辑资源 ---------------- */

type FormMode = 'create' | 'edit'

const formVisible = ref(false)
const formMode = ref<FormMode>('create')
const editingId = ref<number | null>(null)
const formRef = ref<FormInstance>()
const saving = ref(false)
const form = reactive({
  parentId: 0,
  code: '',
  name: '',
  type: 'MENU' as ResourceType,
  path: '',
  method: '',
  sortOrder: 0,
  enabled: true,
})
const isEdit = computed(() => formMode.value === 'edit')

const typeOptions: Array<{ value: ResourceType; label: string }> = [
  { value: 'MENU', label: '菜单（MENU）' },
  { value: 'BUTTON', label: '按钮（BUTTON）' },
  { value: 'API', label: '接口（API）' },
]
const methodOptions = ['GET', 'POST', 'PUT', 'DELETE', 'PATCH']

const parentOptions = computed(() => [
  { id: 0, label: '无（根节点）' },
  ...buildResourceOptions(tree.value, editingId.value).map(({ id, label }) => ({ id, label })),
])

const rules: FormRules = {
  name: [
    { required: true, message: '请输入资源名称', trigger: 'blur' },
    { max: 128, message: '资源名称不超过 128 个字符', trigger: 'blur' },
  ],
  code: [
    { required: true, message: '请输入权限编码', trigger: 'blur' },
    { max: 128, message: '权限编码不超过 128 个字符', trigger: 'blur' },
  ],
  type: [{ required: true, message: '请选择资源类型', trigger: 'change' }],
}

function openCreate(rawParent?: unknown): void {
  const parent = rawParent ? (rawParent as ResourceView) : null
  formMode.value = 'create'
  editingId.value = null
  form.parentId = parent?.id ?? 0
  form.code = ''
  form.name = ''
  form.type = 'MENU'
  form.path = ''
  form.method = ''
  form.sortOrder = 0
  form.enabled = true
  formVisible.value = true
  void nextTick(() => formRef.value?.clearValidate())
}

function openEdit(rawRow: unknown): void {
  const row = rawRow as ResourceView
  formMode.value = 'edit'
  editingId.value = row.id
  form.parentId = row.parentId ?? 0
  form.code = row.code
  form.name = row.name
  form.type = (['MENU', 'BUTTON', 'API'].includes(row.type) ? row.type : 'MENU') as ResourceType
  form.path = row.path ?? ''
  form.method = row.method ?? ''
  form.sortOrder = typeof row.sortOrder === 'number' ? row.sortOrder : 0
  form.enabled = row.enabled !== false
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
  const payload: ResourcePayload = {
    parentId: form.parentId > 0 ? form.parentId : null,
    code: form.code.trim(),
    name: form.name.trim(),
    type: form.type,
    path: form.type === 'MENU' ? form.path.trim() || null : null,
    method: form.type === 'API' ? form.method.trim() || null : null,
    sortOrder: Number.isFinite(form.sortOrder) ? Math.trunc(form.sortOrder) : 0,
    enabled: form.enabled,
  }
  saving.value = true
  try {
    if (formMode.value === 'create') {
      await createResource(payload)
      ElMessage.success('资源已创建')
    } else if (editingId.value !== null) {
      await updateResource(editingId.value, payload)
      ElMessage.success('资源已更新')
    }
    formVisible.value = false
    await loadResources()
  } catch (error) {
    showErrorMessage(error, '保存资源失败')
  } finally {
    saving.value = false
  }
}

/* ---------------- 删除资源 ---------------- */

async function handleDelete(rawRow: unknown): Promise<void> {
  const row = rawRow as ResourceView
  if (deletingId.value !== null) {
    return
  }
  // 确认框前先占用删除锁，避免确认期间重复点击并发删除。
  deletingId.value = row.id
  try {
    try {
      await ElMessageBox.confirm(
        `删除资源「${row.name}（${row.code}）」后不可恢复，确认删除？`,
        '删除资源',
        { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    await deleteResource(row.id)
    ElMessage.success('资源已删除')
    await loadResources()
  } catch (error) {
    // 有子节点时后端返回 409，这里直接展示后端错误信息。
    showErrorMessage(error, '删除资源失败')
  } finally {
    deletingId.value = null
  }
}

onMounted(() => {
  if (canRead.value) {
    void loadResources()
  }
})

// 刷新认证信息后若获得读取权限，自动加载资源树。
watch(canRead, (allowed) => {
  if (allowed) {
    void loadResources()
  }
})
</script>

<template>
  <div class="page">
    <el-card shadow="never" class="page-card">
      <el-alert
        v-if="!canRead"
        title="缺少 system:resource:read 权限"
        type="warning"
        :closable="false"
        show-icon
      />
      <p v-if="!canRead" class="no-permission-hint">
        当前账号没有查看菜单与权限资源的权限，页面不会请求资源树。请联系管理员分配
        system:resource:read 权限，然后刷新认证信息或重新进入本页。
      </p>

      <div v-if="canRead" class="page-toolbar">
        <div class="page-toolbar-left">
          <span class="toolbar-title">菜单与权限资源</span>
          <span class="muted-text">共 {{ resourceTotal }} 项资源；有子节点的资源不可删除。</span>
        </div>
        <div class="page-toolbar-right">
          <el-button :icon="expandAll ? Fold : Expand" @click="toggleExpand">
            {{ expandAll ? '折叠全部' : '展开全部' }}
          </el-button>
          <el-button :icon="Refresh" :loading="loading" @click="loadResources">刷新</el-button>
          <el-button v-if="canCreate" type="primary" :icon="Plus" @click="openCreate(null)">
            新增根资源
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

      <el-table
        v-if="canRead"
        :key="tableKey"
        v-loading="loading"
        :data="tree"
        row-key="id"
        :default-expand-all="expandAll"
        :tree-props="{ children: 'children' }"
        empty-text="暂无菜单或权限资源"
      >
        <el-table-column prop="name" label="资源名称" min-width="190" show-overflow-tooltip />
        <el-table-column label="类型" width="90" align="center">
          <template #default="{ row }">
            <el-tag size="small" effect="plain" :type="resourceTypeTag(row.type)">
              {{ resourceTypeLabel(row.type) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="code" label="权限编码" min-width="210" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="code-text">{{ row.code }}</span>
          </template>
        </el-table-column>
        <el-table-column label="路由路径" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">{{ row.path || '—' }}</template>
        </el-table-column>
        <el-table-column label="方法" width="80" align="center">
          <template #default="{ row }">{{ row.method || '—' }}</template>
        </el-table-column>
        <el-table-column prop="sortOrder" label="排序" width="70" align="center" />
        <el-table-column label="状态" width="80" align="center">
          <template #default="{ row }">
            <el-tag :type="row.enabled ? 'success' : 'info'" size="small" effect="plain">
              {{ row.enabled ? '启用' : '停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="270" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button v-if="canCreate" link type="primary" :icon="Plus" @click="openCreate(row)">
                新增子级
              </el-button>
              <el-button v-if="canUpdate" link type="primary" :icon="Edit" @click="openEdit(row)">
                编辑
              </el-button>
              <el-button
                v-if="canDelete"
                link
                type="danger"
                :icon="Delete"
                :loading="deletingId === row.id"
                @click="handleDelete(row)"
              >
                删除
              </el-button>
              <span v-if="!canCreate && !canUpdate && !canDelete" class="muted-text">—</span>
            </div>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-dialog
      v-model="formVisible"
      :title="isEdit ? '编辑资源' : '新增资源'"
      width="560px"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <el-form ref="formRef" :model="form" :rules="rules" label-width="96px" @submit.prevent>
        <el-form-item label="父级资源">
          <el-select v-model="form.parentId" class="full-width" placeholder="无（根节点）">
            <el-option
              v-for="option in parentOptions"
              :key="option.id"
              :label="option.label"
              :value="option.id"
            />
          </el-select>
          <div v-if="isEdit" class="form-hint">已排除当前资源及其子节点，避免形成循环层级。</div>
        </el-form-item>
        <el-form-item label="资源名称" prop="name">
          <el-input v-model="form.name" placeholder="请输入资源名称" maxlength="128" />
        </el-form-item>
        <el-form-item label="权限编码" prop="code">
          <el-input
            v-model="form.code"
            placeholder="例如 system:user:read 或 menu:system:users"
            maxlength="128"
            autocomplete="off"
          />
        </el-form-item>
        <el-form-item label="资源类型" prop="type">
          <el-select v-model="form.type" class="full-width">
            <el-option
              v-for="option in typeOptions"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item v-if="form.type === 'MENU'" label="路由路径">
          <el-input v-model="form.path" placeholder="例如 /system/users" maxlength="256" />
        </el-form-item>
        <el-form-item v-if="form.type === 'API'" label="请求方法">
          <el-select
            v-model="form.method"
            class="full-width"
            filterable
            allow-create
            clearable
            placeholder="例如 GET"
          >
            <el-option v-for="method in methodOptions" :key="method" :label="method" :value="method" />
          </el-select>
        </el-form-item>
        <el-form-item label="排序值">
          <el-input-number
            v-model="form.sortOrder"
            :min="0"
            :max="99999"
            :step="10"
            controls-position="right"
          />
          <span class="form-hint inline-hint">同级排序值越小越靠前。</span>
        </el-form-item>
        <el-form-item label="状态">
          <el-switch v-model="form.enabled" active-text="启用" inactive-text="停用" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="formVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitForm">保存</el-button>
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

.inline-hint {
  margin-top: 0;
  margin-left: 10px;
}
</style>
