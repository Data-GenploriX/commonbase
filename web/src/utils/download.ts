/**
 * 浏览器文件下载工具：Blob 通过临时 object URL 触发下载，不经过后端临时文件。
 */

/** 清理文件名中的路径分隔符、控制字符与 Windows 非法字符，空值回退到 fallback。 */
export function safeFileName(value: string | null | undefined, fallback: string): string {
  const raw = (value || '').trim()
  if (!raw) {
    return fallback
  }
  const base = raw.split(/[\\/]/).pop() || fallback
  const cleaned = base.replace(/[<>:"|?*\u0000-\u001f]/g, '_').trim()
  return cleaned || fallback
}

/** 触发浏览器下载 Blob；文件名为空时使用 fallback。 */
export function saveBlob(blob: Blob, filename: string): void {
  const name = safeFileName(filename, 'download')
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = name
  link.rel = 'noopener'
  link.style.display = 'none'
  document.body.appendChild(link)
  link.click()
  link.remove()
  window.setTimeout(() => URL.revokeObjectURL(url), 1500)
}
