import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { installBrowserShim } from '@/test/browserShim'

/**
 * 长请求超时覆盖（L4）：导出、大查询、同步、血缘/采集/物化/质量执行等
 * 必须显式使用 LONG_REQUEST_TIMEOUT_MS（120s），而不是默认 30s。
 */

function createFetchMock() {
  return vi.fn<typeof fetch>()
}

let fetchMock: ReturnType<typeof createFetchMock>

beforeEach(() => {
  vi.resetModules()
  installBrowserShim()
  fetchMock = createFetchMock()
  fetchMock.mockImplementation(
    (_input, init) =>
      new Promise<Response>((_resolve, reject) => {
        const signal = init?.signal
        if (!signal) {
          return
        }
        const fail = (): void => {
          reject(signal.reason ?? new DOMException('This operation was aborted', 'AbortError'))
        }
        if (signal.aborted) {
          fail()
          return
        }
        signal.addEventListener('abort', fail, { once: true })
      }),
  )
  vi.stubGlobal('fetch', fetchMock)
  vi.useFakeTimers()
  vi.setSystemTime(new Date('2026-12-31T12:00:00Z'))
})

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('api 长请求显式使用 120s 超时', () => {
  it('导出/长查询/同步/血缘/采集/物化/质量执行等：30s 不中止，120s 超时并给出明确文案', async () => {
    const analytics = await import('@/api/analytics')
    const market = await import('@/api/market')
    const governance = await import('@/api/governance')

    const cases: Array<{ name: string; call: () => Promise<unknown> }> = [
      { name: 'queryDataset', call: () => analytics.queryDataset('ds-1', { fields: [] }) },
      {
        name: 'exportDatasetCsv',
        call: () => analytics.exportDatasetCsv('ds-1', { fields: [] }),
      },
      {
        name: 'queryCube',
        call: () => analytics.queryCube('cube-1', { dimensions: [], measures: [] }),
      },
      { name: 'queryProduct', call: () => market.queryProduct('product-1', {}) },
      { name: 'exportProductCsv', call: () => market.exportProductCsv('product-1', {}) },
      { name: 'testDataSource', call: () => governance.testDataSource(1) },
      { name: 'syncDataSource', call: () => governance.syncDataSource(1) },
      { name: 'getAssetLineage', call: () => governance.getAssetLineage('asset-1') },
      { name: 'getColumnLineage', call: () => governance.getColumnLineage('column-1') },
      { name: 'runCollection', call: () => governance.runCollection('collection-1') },
      { name: 'buildWideTable', call: () => governance.buildWideTable('model-1') },
      { name: 'runQualityRule', call: () => governance.runQualityRule(1) },
      { name: 'runQualityChecks', call: () => governance.runQualityChecks({}) },
    ]

    for (const entry of cases) {
      const before = fetchMock.mock.calls.length
      const pending = entry.call()
      const assertion = expect(pending, entry.name).rejects.toMatchObject({
        status: 0,
        message: expect.stringContaining('请求超时（已等待 120 秒）'),
      })

      // 越过默认 30s：长请求仍应等待。
      await vi.advanceTimersByTimeAsync(30_000)
      const call = fetchMock.mock.calls[before]
      expect(call, `${entry.name} 应发起请求`).toBeDefined()
      expect(call?.[1]?.signal?.aborted, `${entry.name} 在 30s 时不应中止`).toBe(false)

      // 到 120s：必须超时。
      await vi.advanceTimersByTimeAsync(90_000)
      expect(call?.[1]?.signal?.aborted, `${entry.name} 在 120s 时应中止`).toBe(true)
      await assertion
    }

    expect(fetchMock).toHaveBeenCalledTimes(cases.length)
  })
})
