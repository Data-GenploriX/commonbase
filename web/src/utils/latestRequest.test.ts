import { describe, expect, it, vi } from 'vitest'

import { createLatestRequest, runLatest } from '@/utils/latestRequest'

function deferred<T>(): { promise: Promise<T>; resolve: (value: T) => void; reject: (error: unknown) => void } {
  let resolve!: (value: T) => void
  let reject!: (error: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

describe('latestRequest 请求序号保护', () => {
  it('begin 递增令牌，invalidate 使在途令牌失效', () => {
    const request = createLatestRequest()
    const first = request.begin()
    const second = request.begin()

    expect(request.isCurrent(first)).toBe(false)
    expect(request.isCurrent(second)).toBe(true)

    request.invalidate()
    expect(request.isCurrent(second)).toBe(false)
  })

  it('旧请求迟到时结果被丢弃，不覆盖新请求状态', async () => {
    const request = createLatestRequest()
    const first = deferred<string>()
    const second = deferred<string>()
    const applied: string[] = []
    const settled = vi.fn()

    const firstRun = runLatest(
      request,
      { onSuccess: (value) => applied.push(value), onSettled: settled },
      () => first.promise,
    )
    const secondRun = runLatest(
      request,
      { onSuccess: (value) => applied.push(value), onSettled: settled },
      () => second.promise,
    )

    second.resolve('new')
    await expect(secondRun).resolves.toBe(true)
    expect(applied).toEqual(['new'])
    expect(settled).toHaveBeenCalledTimes(1)

    // 旧请求后返回：不允许覆盖已应用的新状态，也不得再次收尾 loading。
    first.resolve('stale')
    await expect(firstRun).resolves.toBe(false)
    expect(applied).toEqual(['new'])
    expect(settled).toHaveBeenCalledTimes(1)
  })

  it('旧请求失败时错误被丢弃，不调用 onError/onSettled', async () => {
    const request = createLatestRequest()
    const first = deferred<string>()
    const second = deferred<string>()
    const onError = vi.fn()
    const settled = vi.fn()

    const firstRun = runLatest(
      request,
      { onSuccess: () => undefined, onError, onSettled: settled },
      () => first.promise,
    )
    const secondRun = runLatest(
      request,
      { onSuccess: () => undefined, onError, onSettled: settled },
      () => second.promise,
    )

    second.resolve('ok')
    await secondRun
    first.reject(new Error('old failed'))
    await expect(firstRun).resolves.toBe(false)
    expect(onError).not.toHaveBeenCalled()
    expect(settled).toHaveBeenCalledTimes(1)
  })

  it('最新请求失败时调用 onError 且收尾；onStart 在请求完成前同步触发', async () => {
    const request = createLatestRequest()
    const pending = deferred<string>()
    const events: string[] = []

    const run = runLatest(
      request,
      {
        onStart: () => events.push('start'),
        onSuccess: () => events.push('success'),
        onError: (error) => events.push(`error:${(error as Error).message}`),
        onSettled: () => events.push('settled'),
      },
      () => pending.promise,
    )

    expect(events).toEqual(['start'])
    pending.reject(new Error('boom'))
    await expect(run).resolves.toBe(true)
    expect(events).toEqual(['start', 'error:boom', 'settled'])
  })

  it('invalidate 后所有在途请求的结果与收尾都被忽略', async () => {
    const request = createLatestRequest()
    const pending = deferred<string>()
    const onSuccess = vi.fn()
    const onError = vi.fn()
    const onSettled = vi.fn()

    const run = runLatest(
      request,
      { onSuccess, onError, onSettled },
      () => pending.promise,
    )
    request.invalidate()
    pending.resolve('late')

    await expect(run).resolves.toBe(false)
    expect(onSuccess).not.toHaveBeenCalled()
    expect(onError).not.toHaveBeenCalled()
    expect(onSettled).not.toHaveBeenCalled()
  })

  it('连续三次请求只有最后一次生效（乱序返回）', async () => {
    const request = createLatestRequest()
    const calls = [deferred<string>(), deferred<string>(), deferred<string>()]
    const applied: string[] = []

    const runs = calls.map((call) =>
      runLatest(request, { onSuccess: (value) => applied.push(value) }, () => call.promise),
    )

    calls[2].resolve('third')
    calls[0].resolve('first')
    calls[1].resolve('second')

    await expect(Promise.all(runs)).resolves.toEqual([false, false, true])
    expect(applied).toEqual(['third'])
  })
})
