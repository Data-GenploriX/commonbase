<script setup lang="ts">
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Refresh } from '@element-plus/icons-vue'

import { HttpError } from '@/api/http'
import { useAuth } from '@/stores/auth'
import type { MenuNode } from '@/types/api'
import { errorText } from '@/utils/feedback'
import { MENU_ROUTE_RULES, accessibleShortcutMenus, countMenus } from '@/utils/menu'

const auth = useAuth()
const router = useRouter()

const displayName = computed(
  () => auth.state.displayName || auth.state.username || '未命名用户',
)
const me = computed(() => auth.state.me)
const roles = computed(() => me.value?.roles ?? [])
const permissions = computed(() => me.value?.permissions ?? [])
const enabled = computed(() => me.value?.enabled !== false)
const menuCount = computed(() => countMenus(me.value?.menus ?? []))

// 快捷入口只保留 /me.menus 中可点击、可访问且对应内置页面的叶子菜单；分组菜单不会出现。
const shortcuts = computed<MenuNode[]>(() =>
  accessibleShortcutMenus(me.value?.menus ?? [], MENU_ROUTE_RULES, auth.hasPermission),
)

function openMenu(menu: MenuNode): void {
  if (menu.path) {
    void router.push(menu.path)
  }
}

async function refreshMe(): Promise<void> {
  if (auth.state.loadingMe) {
    return
  }
  try {
    await auth.loadMe()
  } catch (error) {
    // 401 已由全局处理跳转登录页；/me 403 已在 auth store 清理会话并回登录页。
    if (error instanceof HttpError && error.status === 401) {
      return
    }
    if (error instanceof HttpError && error.status === 403) {
      ElMessage.error('当前账号权限已被收回，请重新登录')
      return
    }
    ElMessage.error(errorText(error, '刷新认证信息失败'))
  }
}
</script>

<template>
  <div class="dashboard">
    <el-card shadow="never" class="hero-card">
      <div class="hero">
        <div>
          <h2 class="hero-title">欢迎，{{ displayName }}</h2>
          <p class="hero-desc">
            你已使用数据库账号登录 commonbase 通用数据中台。系统与权限、调度任务、数据治理、探索分析、
            数据产品集市均按当前账号的角色与权限动态加载；左侧菜单与页面按钮来自当前登录会话。
          </p>
        </div>
        <el-tag effect="plain" round>v1 · 数据中台</el-tag>
      </div>
    </el-card>

    <el-row :gutter="16" class="summary-row">
      <el-col :xs="24" :sm="12" :lg="6">
        <el-card shadow="never" class="summary-card">
          <div class="summary-label">账号状态</div>
          <div class="summary-value">
            <el-tag :type="enabled ? 'success' : 'info'" effect="plain">
              {{ enabled ? '已启用' : '已停用' }}
            </el-tag>
          </div>
          <div class="summary-hint">来自 GET /api/v1/auth/me</div>
        </el-card>
      </el-col>
      <el-col :xs="24" :sm="12" :lg="6">
        <el-card shadow="never" class="summary-card">
          <div class="summary-label">角色</div>
          <div class="summary-value">{{ roles.length }}</div>
          <div class="summary-hint">账号当前绑定的角色数量</div>
        </el-card>
      </el-col>
      <el-col :xs="24" :sm="12" :lg="6">
        <el-card shadow="never" class="summary-card">
          <div class="summary-label">菜单权限</div>
          <div class="summary-value">{{ menuCount }}</div>
          <div class="summary-hint">/me 返回的菜单树节点数</div>
        </el-card>
      </el-col>
      <el-col :xs="24" :sm="12" :lg="6">
        <el-card shadow="never" class="summary-card">
          <div class="summary-label">接口权限</div>
          <div class="summary-value">{{ permissions.length }}</div>
          <div class="summary-hint">/me 返回的 permissions 数量</div>
        </el-card>
      </el-col>
    </el-row>

    <el-card shadow="never" class="me-card">
      <template #header>
        <div class="card-header">
          <span class="card-title">账号信息</span>
          <el-button
            size="small"
            :icon="Refresh"
            :loading="auth.state.loadingMe"
            @click="refreshMe"
          >
            刷新
          </el-button>
        </div>
      </template>

      <el-descriptions :column="2" border>
        <el-descriptions-item label="用户名">
          {{ me?.username || auth.state.username || '—' }}
        </el-descriptions-item>
        <el-descriptions-item label="显示名">
          {{ me?.displayName || displayName }}
        </el-descriptions-item>
        <el-descriptions-item label="角色">
          <template v-if="roles.length">
            <el-tag
              v-for="role in roles"
              :key="role"
              size="small"
              effect="plain"
              class="tag-item"
            >
              {{ role }}
            </el-tag>
          </template>
          <span v-else class="muted-text">未分配角色</span>
        </el-descriptions-item>
        <el-descriptions-item label="权限标识">
          <div v-if="permissions.length" class="tag-list">
            <el-tag
              v-for="permission in permissions"
              :key="permission"
              size="small"
              type="info"
              effect="plain"
            >
              {{ permission }}
            </el-tag>
          </div>
          <span v-else class="muted-text">无接口权限</span>
        </el-descriptions-item>
      </el-descriptions>
      <p class="me-hint">
        角色、权限与菜单来自 GET /api/v1/auth/me；管理员调整后可在右上角「刷新认证信息」或点击本页「刷新」立即同步。
      </p>
    </el-card>

    <el-card shadow="never" class="shortcut-card">
      <template #header>
        <span class="card-title">快捷入口</span>
      </template>
      <div v-if="shortcuts.length" class="shortcut-list">
        <el-button
          v-for="item in shortcuts"
          :key="item.code || item.id"
          plain
          @click="openMenu(item)"
        >
          {{ item.name }}
        </el-button>
      </div>
      <el-empty v-else description="当前账号暂无可用的快捷入口" :image-size="72" />
    </el-card>
  </div>
</template>

<style scoped>
.dashboard {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.hero-card,
.me-card,
.shortcut-card,
.summary-card {
  border-radius: 10px;
}

.hero {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.hero-title {
  margin: 0 0 8px;
  font-size: 20px;
  font-weight: 600;
}

.hero-desc {
  max-width: 760px;
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  line-height: 1.7;
}

.summary-row {
  row-gap: 16px;
}

.summary-label {
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.summary-value {
  margin: 8px 0 6px;
  font-size: 22px;
  font-weight: 600;
  word-break: break-all;
}

.summary-hint {
  color: var(--el-text-color-placeholder);
  font-size: 12px;
  line-height: 1.5;
}

.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.card-title {
  font-size: 15px;
  font-weight: 600;
}

.tag-item {
  margin-right: 6px;
}

.tag-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  max-height: 132px;
  overflow-y: auto;
}

.me-hint {
  margin: 12px 0 0;
  color: var(--el-text-color-placeholder);
  font-size: 12px;
  line-height: 1.6;
}

.shortcut-list {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
</style>
