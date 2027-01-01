import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import {
  createDataPolicy,
  deleteDataPolicy,
  listDataPolicies,
  updateDataPolicy,
} from '@/api/dataPolicies'
import { HttpError } from '@/api/http'
import type { DataPolicyPayload, DataPolicyView } from '@/types/api'

const COLUMN_ID = '33333333-3333-4333-8333-333333333333'

const payload: DataPolicyPayload = {
  subjectType: 'ROLE',
  subjectId: '2',
  resourceType: 'COLUMN',
  resourceId: COLUMN_ID,
  action: 'QUERY',
  effect: 'MASK',
  maskType: 'PARTIAL',
  enabled: true,
}

const view: DataPolicyView = {
  id: 12,
  ...payload,
  createdBy: 'admin',
  createdAt: '2026-12-31T10:00:00Z',
  updatedBy: 'admin',
  updatedAt: '2026-12-31T10:00:00Z',
}

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'content-type': 'application/json' },
  })
}

function createFetchMock() {
  return vi.fn<typeof fetch>()
}

let fetchMock: ReturnType<typeof createFetchMock>

beforeEach(() => {
  fetchMock = createFetchMock()
  vi.stubGlobal('fetch', fetchMock)
})

afterEach(() => {
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

function lastRequest(): { url: string; method: string; headers: Headers; body: unknown } {
  const call = fetchMock.mock.calls[fetchMock.mock.calls.length - 1]
  expect(call).toBeDefined()
  const [input, init] = call!
  return {
    url: String(input),
    method: init?.method ?? 'GET',
    headers: new Headers(init?.headers),
    body: init?.body,
  }
}

describe('api/dataPolicies 数据策略接口', () => {
  it('列表请求拼接筛选/分页参数并解析 PageResult', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonResponse({ items: [view], total: 1, page: 1, size: 20 }),
    )

    const result = await listDataPolicies({
      subjectType: 'ROLE',
      subjectId: '2',
      resourceType: 'COLUMN',
      resourceId: COLUMN_ID,
      page: 1,
      size: 20,
    })

    expect(result).toEqual({ items: [view], total: 1, page: 1, size: 20 })
    const request = lastRequest()
    expect(request.method).toBe('GET')
    expect(request.url).toBe(
      `/api/v1/system/data-policies?subjectType=ROLE&subjectId=2&resourceType=COLUMN&resourceId=${COLUMN_ID}&page=1&size=20`,
    )
    expect(request.headers.get('Accept')).toBe('application/json')
  })

  it('列表空筛选项被省略且不追加多余参数', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ items: [], total: 0, page: 1, size: 20 }))

    // 页面层会先经 normalizePolicyFilters 归一化；API 层省略空字符串/undefined。
    await listDataPolicies({ subjectType: '', subjectId: '', page: 1, size: 20 })

    const request = lastRequest()
    expect(request.url).toBe('/api/v1/system/data-policies?page=1&size=20')
  })

  it('新建策略 POST 全量请求体并返回创建结果', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse(view, 201))

    const created = await createDataPolicy(payload)

    expect(created).toEqual(view)
    const request = lastRequest()
    expect(request.method).toBe('POST')
    expect(request.url).toBe('/api/v1/system/data-policies')
    expect(request.headers.get('Content-Type')).toBe('application/json')
    expect(JSON.parse(String(request.body))).toEqual(payload)
  })

  it('更新策略 PUT /{id} 发送全量字段（含 enabled）', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonResponse({ ...view, effect: 'DENY', maskType: null, enabled: false }),
    )

    const updated = await updateDataPolicy(12, {
      ...payload,
      resourceType: 'TABLE',
      resourceId: '22222222-2222-4222-8222-222222222222',
      effect: 'DENY',
      maskType: null,
      enabled: false,
    })

    expect(updated.effect).toBe('DENY')
    expect(updated.enabled).toBe(false)
    const request = lastRequest()
    expect(request.method).toBe('PUT')
    expect(request.url).toBe('/api/v1/system/data-policies/12')
    expect(JSON.parse(String(request.body))).toMatchObject({
      subjectType: 'ROLE',
      subjectId: '2',
      resourceType: 'TABLE',
      action: 'QUERY',
      effect: 'DENY',
      maskType: null,
      enabled: false,
    })
  })

  it('删除策略 DELETE /{id}，204 返回 undefined', async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }))

    await expect(deleteDataPolicy(12)).resolves.toBeUndefined()

    const request = lastRequest()
    expect(request.method).toBe('DELETE')
    expect(request.url).toBe('/api/v1/system/data-policies/12')
  })

  it('400 校验失败透传后端的 {error,message} 供表单展示', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonResponse({ error: 'bad_request', message: 'maskType must be empty when effect is DENY' }, 400),
    )

    const error = await createDataPolicy(payload).catch((caught: unknown) => caught)

    expect(error).toBeInstanceOf(HttpError)
    expect(error).toMatchObject({
      status: 400,
      message: 'maskType must be empty when effect is DENY',
      payload: { error: 'bad_request', message: 'maskType must be empty when effect is DENY' },
    })
  })

  it('404 策略不存在透传，供页面刷新列表', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonResponse({ error: 'not_found', message: 'data policy 12 not found' }, 404),
    )

    await expect(deleteDataPolicy(12)).rejects.toMatchObject({
      status: 404,
      message: 'data policy 12 not found',
    })
  })
})
