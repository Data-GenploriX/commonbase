<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { Lock, User } from '@element-plus/icons-vue'

import { useAuth } from '@/stores/auth'
import {
  resolveLoadMeError,
  resolveLoginError,
  resolveLoginRedirect,
} from '@/utils/authFlow'

const route = useRoute()
const router = useRouter()
const auth = useAuth()

const formRef = ref<FormInstance>()
const form = reactive({
  username: '',
  password: '',
})
const submitting = ref(false)
const errorMessage = ref('')

const rules: FormRules = {
  username: [{ required: true, message: '请输入用户名', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }],
}

async function handleSubmit(): Promise<void> {
  const instance = formRef.value
  if (!instance || submitting.value) {
    return
  }

  const valid = await instance.validate().catch(() => false)
  if (!valid) {
    return
  }

  const username = form.username.trim()
  if (!username) {
    ElMessage.warning('请输入用户名')
    return
  }

  errorMessage.value = ''
  submitting.value = true
  try {
    await auth.login(username, form.password)
  } catch (error) {
    errorMessage.value = resolveLoginError(error)
    submitting.value = false
    return
  }

  // 登录后立即加载角色/权限/菜单树，供布局侧边栏与页面权限判断使用。
  let me: Awaited<ReturnType<typeof auth.loadMe>>
  try {
    me = await auth.loadMe()
  } catch (error) {
    // 凭据校验已经通过；/me 的 401 或存储异常不能再误报为「用户名或密码错误」。
    errorMessage.value = resolveLoadMeError(error)
    auth.logout()
    submitting.value = false
    return
  }

  if (!me && !auth.isAuthenticated()) {
    errorMessage.value = '登录状态未能保持，请重新登录'
    submitting.value = false
    return
  }

  if (auth.state.storageWarning) {
    // 浏览器存储不可用导致降级：登录本身成功，但必须明确告知会话只在当前标签页/页面有效。
    ElMessage.warning({ message: auth.state.storageWarning, duration: 8000, showClose: true })
  } else {
    ElMessage.success('登录成功')
  }
  submitting.value = false
  await router.replace(resolveLoginRedirect(route.query.redirect))
}
</script>

<template>
  <div class="login-page">
    <div class="login-panel">
      <header class="login-brand">
        <div class="brand-mark" aria-hidden="true">cb</div>
        <div>
          <h1 class="brand-name">commonbase</h1>
          <p class="brand-sub">通用数据中台</p>
        </div>
      </header>

      <el-card shadow="never" class="login-card">
        <h2 class="login-title">登录</h2>
        <p class="login-desc">
          使用系统数据库账号登录；登录后将根据账号的角色与权限加载可访问的菜单和操作。
        </p>

        <el-alert
          v-if="errorMessage"
          :title="errorMessage"
          type="error"
          :closable="false"
          show-icon
          class="login-alert"
        />

        <el-form
          ref="formRef"
          :model="form"
          :rules="rules"
          label-position="top"
          size="large"
          @submit.prevent
        >
          <el-form-item label="用户名" prop="username">
            <el-input
              v-model="form.username"
              placeholder="请输入用户名"
              :prefix-icon="User"
              autocomplete="username"
              clearable
              @keyup.enter="handleSubmit"
            />
          </el-form-item>
          <el-form-item label="密码" prop="password">
            <el-input
              v-model="form.password"
              type="password"
              placeholder="请输入密码"
              :prefix-icon="Lock"
              autocomplete="current-password"
              show-password
              @keyup.enter="handleSubmit"
            />
          </el-form-item>

          <el-button
            type="primary"
            class="login-submit"
            :loading="submitting"
            @click="handleSubmit"
          >
            登录
          </el-button>
        </el-form>
      </el-card>

      <p class="login-foot">
        commonbase 通用数据中台 · 账号、角色与权限由系统管理统一维护
      </p>
    </div>
  </div>
</template>

<style scoped>
.login-page {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 100vh;
  padding: 24px;
  background: linear-gradient(
    135deg,
    var(--el-color-primary-light-9),
    var(--el-bg-color-page) 55%
  );
}

.login-panel {
  width: 100%;
  max-width: 420px;
}

.login-brand {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 20px;
}

.brand-mark {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 44px;
  height: 44px;
  border-radius: 10px;
  background-color: var(--el-color-primary);
  color: var(--el-color-white);
  font-size: 19px;
  font-weight: 700;
  letter-spacing: 0.5px;
}

.brand-name {
  margin: 0;
  font-size: 22px;
  font-weight: 700;
  letter-spacing: 0.2px;
}

.brand-sub {
  margin: 4px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.login-card {
  border-radius: 12px;
}

.login-card :deep(.el-card__body) {
  padding: 28px 28px 24px;
}

.login-title {
  margin: 0 0 8px;
  font-size: 20px;
}

.login-desc {
  margin: 0 0 20px;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  line-height: 1.6;
}

.login-alert {
  margin-bottom: 16px;
}

.login-submit {
  width: 100%;
  margin-top: 4px;
}

.login-foot {
  margin: 16px 0 0;
  color: var(--el-text-color-placeholder);
  font-size: 12px;
  line-height: 1.7;
  text-align: center;
  word-break: break-word;
}
</style>
