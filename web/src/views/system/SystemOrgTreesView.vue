<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { Refresh } from '@element-plus/icons-vue'

import { fetchOrgTrees } from '@/api/org'
import { useAuth } from '@/stores/auth'
import type { OrgTree } from '@/types/api'
import { errorText } from '@/utils/feedback'
import { formatDateTime } from '@/utils/format'
import { createLatestRequest, runLatest } from '@/utils/latestRequest'

const auth = useAuth()
const canRead = computed(() => auth.hasPermission('system:org:read'))

const loading = ref(false)
const loadError = ref('')
const available = ref<boolean | null>(null)
const trees = ref<OrgTree[]>([])
const loadedAt = ref<string | null>(null)
const listRequest = createLatestRequest()

const disabledReason = '当前版本仅预留组织架构入口与 SPI，编辑与导入能力尚未实现'

async function loadOrgTrees(): Promise<void> {
  if (!canRead.value) {
    loadError.value = '当前账号缺少 system:org:read 权限，无法读取组织树状态。'
    available.value = null
    trees.value = []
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
        available.value = Boolean(result.available)
        trees.value = Array.isArray(result.trees) ? result.trees : []
        loadedAt.value = new Date().toISOString()
      },
      onError: (error) => {
        available.value = null
        trees.value = []
        loadError.value = errorText(error, '查询组织树状态失败')
      },
      onSettled: () => {
        loading.value = false
      },
    },
    () => fetchOrgTrees(),
  )
}

onMounted(() => {
  void loadOrgTrees()
})

watch(canRead, (allowed) => {
  if (allowed) {
    void loadOrgTrees()
  } else {
    loadError.value = '当前账号缺少 system:org:read 权限，无法读取组织树状态。'
    available.value = null
    trees.value = []
  }
})
</script>

<template>
  <div class="page">
    <el-card shadow="never" class="page-card">
      <div class="org-header">
        <div>
          <h2 class="org-title">组织架构（预留）</h2>
          <p class="org-desc">
            当前版本为未来的组织架构保留入口与 SPI：后端提供
            <span class="code-text">GET /api/v1/system/org-trees</span>
            查询组织树提供者状态；本页只展示该接口返回的真实状态，不提供组织树维护功能，也不展示伪造数据。
          </p>
        </div>
        <el-button :icon="Refresh" :loading="loading" @click="loadOrgTrees">刷新状态</el-button>
      </div>

      <el-alert
        v-if="loadError"
        :title="loadError"
        type="error"
        :closable="false"
        show-icon
        class="org-alert"
      />

      <div class="org-toolbar">
        <el-tooltip :content="disabledReason" placement="top">
          <span>
            <el-button disabled>编辑组织架构</el-button>
          </span>
        </el-tooltip>
        <el-tooltip :content="disabledReason" placement="top">
          <span>
            <el-button disabled>导入组织架构</el-button>
          </span>
        </el-tooltip>
        <span class="muted-text">编辑与导入为后续阶段能力，当前按钮禁用。</span>
      </div>

      <el-descriptions :column="2" border class="org-status">
        <el-descriptions-item label="接口">
          GET /api/v1/system/org-trees
        </el-descriptions-item>
        <el-descriptions-item label="所需权限">
          <span class="code-text">system:org:read</span>
        </el-descriptions-item>
        <el-descriptions-item label="available">
          <el-tag v-if="available !== null" :type="available ? 'success' : 'info'" effect="plain">
            {{ available }}
          </el-tag>
          <span v-else>{{ loading ? '查询中…' : '—' }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="组织树数量">
          {{ trees.length }}
        </el-descriptions-item>
        <el-descriptions-item label="最近查询时间">
          {{ formatDateTime(loadedAt) }}
        </el-descriptions-item>
        <el-descriptions-item label="后端状态">
          <el-tag v-if="available === true" type="success" effect="plain">已接入组织树提供者</el-tag>
          <el-tag v-else-if="available === false" type="info" effect="plain">
            未接入组织树提供者
          </el-tag>
          <span v-else class="muted-text">—</span>
        </el-descriptions-item>
      </el-descriptions>

      <el-alert
        v-if="available === false"
        title="后端未接入组织树提供者"
        type="info"
        :closable="false"
        show-icon
        class="org-alert"
      >
        <template #default>
          接口返回 <span class="code-text">available = false</span>、<span class="code-text">trees = []</span>。
          后续接入 <span class="code-text">OrganizationTreeProvider</span> SPI 实现后，这里会显示可用的组织树列表。
        </template>
      </el-alert>

      <template v-if="available === true">
        <el-table
          v-if="trees.length"
          v-loading="loading"
          :data="trees"
          row-key="treeKey"
          empty-text="暂无组织树"
          class="org-table"
        >
          <el-table-column type="index" label="#" width="60" />
          <el-table-column prop="treeKey" label="组织树标识" min-width="160" show-overflow-tooltip>
            <template #default="{ row }">
              <span class="code-text">{{ row.treeKey }}</span>
            </template>
          </el-table-column>
          <el-table-column prop="name" label="名称" min-width="180" show-overflow-tooltip />
          <el-table-column label="描述" min-width="240" show-overflow-tooltip>
            <template #default="{ row }">{{ row.description || '—' }}</template>
          </el-table-column>
        </el-table>
        <el-empty v-else description="组织树提供者未返回任何组织树" :image-size="72" />
      </template>
    </el-card>

    <el-card shadow="never" class="page-card">
      <template #header>
        <span class="card-title">预留能力说明</span>
      </template>
      <ul class="reserve-list">
        <li>组织树 SPI 位于后端 <span class="code-text">system.org</span> 包，提供组织树与节点查询扩展点。</li>
        <li>本阶段不建组织树表、不提供组织树 CRUD 接口、不解析导入文件；页面上的编辑/导入按钮保持禁用。</li>
        <li>组织树与权限为多对多关系，将在后续阶段接入权限评估主体；当前页面仅做状态展示。</li>
      </ul>
    </el-card>
  </div>
</template>

<style scoped>
.org-header {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}

.org-title {
  margin: 0 0 8px;
  font-size: 18px;
  font-weight: 600;
}

.org-desc {
  max-width: 760px;
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  line-height: 1.7;
}

.org-alert {
  margin: 12px 0;
}

.org-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  margin-bottom: 16px;
}

.org-status {
  margin-bottom: 4px;
}

.org-table {
  margin-top: 12px;
}

.card-title {
  font-size: 15px;
  font-weight: 600;
}

.reserve-list {
  margin: 0;
  padding-left: 18px;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  line-height: 1.9;
}
</style>
