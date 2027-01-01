/**
 * 前端加载竞态保护（M12）：只允许「最新一次请求」的结果、错误与收尾更新页面状态。
 * 旧请求迟到时直接丢弃，避免翻页/筛选/切换抽屉时旧响应覆盖新数据或提前结束 loading。
 */
export interface LatestRequest {
  /** 开始一次新请求并返回令牌；此前未完成的请求全部失效。 */
  begin(): number
  /** 该令牌是否仍是当前最新请求。 */
  isCurrent(token: number): boolean
  /** 使所有在途请求失效（关闭抽屉/卸载页面等场景；调用方需自行收尾 loading 状态）。 */
  invalidate(): void
}

export function createLatestRequest(): LatestRequest {
  let current = 0
  return {
    begin(): number {
      current += 1
      return current
    },
    isCurrent(token: number): boolean {
      return token === current
    },
    invalidate(): void {
      current += 1
    },
  }
}

export interface LatestHandlers<T> {
  /** 最新请求开始时同步调用（通常在此时设置 loading=true 并清空错误）。 */
  onStart?: () => void
  /** 仅当本次请求仍是最新时调用。 */
  onSuccess: (value: T) => void
  /** 仅当本次请求仍是最新且失败时调用。 */
  onError?: (error: unknown) => void
  /** 仅当本次请求仍是最新时调用（成功或失败后；用于 loading=false）。 */
  onSettled?: () => void
}

/**
 * 在「最新请求」保护下执行一次异步加载。
 * 返回 true 表示本次请求仍是最新并已执行 onSuccess/onError；false 表示已被更新的请求取代。
 */
export async function runLatest<T>(
  request: LatestRequest,
  handlers: LatestHandlers<T>,
  task: () => Promise<T>,
): Promise<boolean> {
  const token = request.begin()
  handlers.onStart?.()
  try {
    const value = await task()
    if (!request.isCurrent(token)) {
      return false
    }
    handlers.onSuccess(value)
    return true
  } catch (error) {
    if (!request.isCurrent(token)) {
      return false
    }
    handlers.onError?.(error)
    return true
  } finally {
    if (request.isCurrent(token)) {
      handlers.onSettled?.()
    }
  }
}
