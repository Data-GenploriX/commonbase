import { ElMessage } from 'element-plus'

import { HttpError } from '@/api/http'

/**
 * 统一的操作失败提示。401 已由全局处理清理会话并跳转登录页，不再重复弹出。
 */
export function showErrorMessage(error: unknown, fallback = '操作失败'): void {
  if (error instanceof HttpError && error.status === 401) {
    return
  }
  ElMessage.error(error instanceof Error && error.message ? error.message : fallback)
}

/** 读取错误提示文本（不弹提示），用于页面内联展示。 */
export function errorText(error: unknown, fallback = '操作失败'): string {
  return error instanceof Error && error.message ? error.message : fallback
}
