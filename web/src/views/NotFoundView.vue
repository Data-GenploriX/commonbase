<script setup lang="ts">
import { useRouter } from 'vue-router'

import { useAuth } from '@/stores/auth'

const router = useRouter()
const auth = useAuth()

function goHome(): void {
  void router.replace(auth.isAuthenticated() ? { name: 'dashboard' } : { name: 'login' })
}
</script>

<template>
  <div class="not-found">
    <el-result icon="warning" title="404" sub-title="页面不存在或已被移动">
      <template #extra>
        <el-button type="primary" @click="goHome">返回首页</el-button>
      </template>
    </el-result>
  </div>
</template>

<style scoped>
.not-found {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 100vh;
  padding: 24px;
}
</style>
