function pad(value: number): string {
  return String(value).padStart(2, '0')
}

/** 把 ISO-8601 时间格式化为本地 `YYYY-MM-DD HH:mm:ss`；空值或非法值安全降级。 */
export function formatDateTime(value: string | null | undefined): string {
  if (!value) {
    return '—'
  }
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) {
    return value
  }
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(
    date.getHours(),
  )}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
}
