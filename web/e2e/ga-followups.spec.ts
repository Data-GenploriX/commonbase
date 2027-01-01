import { mkdirSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'

import {
  expect,
  request as playwrightRequest,
  test,
  type APIRequestContext,
  type BrowserContext,
  type Page,
} from '@playwright/test'

import {
  ADMIN_PASSWORD,
  ADMIN_USERNAME,
  ALLOW_HTTP_ERROR_CONSOLE,
  ARTIFACT_DIR,
  AUTH_STORAGE_KEY,
  BACKEND_URL,
  BASE_URL,
  E2E_DB_NAME,
  assertSqlFixtureDatabase,
  chooseSelectOption,
  clickUserMenuAction,
  collectResourceIds,
  deleteDataPolicyFixtureRow,
  expectNoConsoleErrors,
  expectPolicyRowCount,
  filterPolicies,
  formItem,
  insertLegacyDataPolicyFixture,
  loginViaUi,
  policyRowByText,
  policyRows,
  readStoredSession,
  screenshot,
  trackPageErrors,
  type ResourceNode,
} from './support/helpers'

/**
 * v1 GA 最终 jar 真实浏览器 E2E（task-91，续 task-86）。
 *
 * 覆盖：
 * - 登录错误密码 401、连续失败 429 限流、正确登录、刷新保持、退出登录；
 * - 前端按 expiresIn 定时过期并跳登录、启动时丢弃已过期会话；
 * - 多标签页登出同步与 token 替换后身份/权限同步（H8）；
 * - 数据策略 M4（GA 引用校验）：真实 user/role/资产夹具；无关联读权限时手输 ID 新建，先用不存在的 DATASET
 *   触发后端 400 并展示表单错误，再切换 TABLE + 真实 LOGICAL_MODEL 资产创建；双击保存只提交一次；
 *   编辑（动作/启用）、删除、SQL 直插的遗留只读行、快速翻页竞态（M12）、只读账号无操作按钮、
 *   撤销读权限后的真实 403 与 /me 刷新；
 * - 用户菜单键盘可访问性（Enter/Space 打开、方向键、Escape 关闭并回焦、键盘刷新/退出）；
 * - 关键页面冒烟无控制台错误。
 *
 * 运行前需启动：最终 GA jar（dev profile + 专用库 commonbase_v1_e2e，端口 18080）与 Vite（15173）。
 * 普通测试数据由管理员 API 创建并清理；只有“遗留只读行”需经 docker exec psql 直接写入专用库
 * （GA 后端会拒绝经 API 写入遗留取值），afterAll 优先 API 删除、失败再 SQL 兜底；E2E 仅允许本地地址。
 */

const RUN_ID = `${Date.now().toString(36)}${Math.random().toString(36).slice(2, 6)}`
const USER_PASSWORD = 'E2e-Pass-123!'
const READER_USERNAME = `e2e_reader_${RUN_ID}`
const EDITOR_USERNAME = `e2e_editor_${RUN_ID}`
const READER_ROLE_CODE = `E2E_READER_${RUN_ID}`.toUpperCase()
const EDITOR_ROLE_CODE = `E2E_EDITOR_${RUN_ID}`.toUpperCase()
/** 不存在的合法 UUID：用于验证 GA 后端“资源不存在”校验与表单错误展示。 */
const MISSING_RESOURCE_UUID = 'ffffffff-ffff-ffff-ffff-ffffffffffff'
const LEGACY_SUBJECT_ID = `tree:${RUN_ID}`
const LEGACY_RESOURCE_ID = `legacy-${RUN_ID}`

let api: APIRequestContext
let apiAdmin: APIRequestContext
let adminContext: BrowserContext
let adminPage: Page
let adminErrors: string[]
let editorContext: BrowserContext
let editorPage: Page
let editorErrors: string[]
let readerContext: BrowserContext
let readerPage: Page
let readerErrors: string[]
let adminToken = ''
let adminDisplayName = ''
const resourceIds = new Map<string, number>()
let readerRoleId = 0
let editorRoleId = 0
let readerUserId = 0
let editorUserId = 0
let legacyPolicyId = 0
let crudPolicyId: number | null = null
/** 通过 /governance/models API 创建的真实 LOGICAL_MODEL 资产（作为 TABLE 策略资源）。 */
let paginationAssetId = ''
let crudAssetId = ''
const createdAssetIds: string[] = []
let sortedPaginationIds: number[] = []
const createdPolicyIds: number[] = []

async function adminCreatePolicy(payload: Record<string, unknown>): Promise<number> {
  const response = await apiAdmin.post('/api/v1/system/data-policies', { data: payload })
  if (response.status() !== 201) {
    throw new Error(`创建数据策略失败: HTTP ${response.status()} ${await response.text()}`)
  }
  const body = (await response.json()) as { id: number }
  createdPolicyIds.push(body.id)
  return body.id
}

async function adminCreateRole(code: string, name: string): Promise<number> {
  const response = await apiAdmin.post('/api/v1/system/roles', {
    data: { code, name, enabled: true },
  })
  if (response.status() !== 201) {
    throw new Error(`创建角色失败: HTTP ${response.status()} ${await response.text()}`)
  }
  return ((await response.json()) as { id: number }).id
}

async function assignRoleResources(roleId: number, ids: number[]): Promise<void> {
  const response = await apiAdmin.put(`/api/v1/system/roles/${roleId}/resources`, {
    data: { resourceIds: ids },
  })
  if (!response.ok()) {
    throw new Error(`分配角色资源失败: HTTP ${response.status()} ${await response.text()}`)
  }
}

async function adminCreateUser(
  username: string,
  displayName: string,
  roleId: number,
): Promise<number> {
  const response = await apiAdmin.post('/api/v1/system/users', {
    data: {
      username,
      password: USER_PASSWORD,
      displayName,
      enabled: true,
      roleIds: [roleId],
    },
  })
  if (response.status() !== 201) {
    throw new Error(`创建用户失败: HTTP ${response.status()} ${await response.text()}`)
  }
  return ((await response.json()) as { id: number }).id
}

/**
 * GA 后端会校验 TABLE 资源必须存在于 gov_asset；这里通过治理模型 API 创建真实的
 * LOGICAL_MODEL 资产作为测试夹具（无需数据源/元数据同步，且可经 API 清理）。
 */
async function adminCreateLogicalAsset(code: string, name: string): Promise<string> {
  const response = await apiAdmin.post('/api/v1/governance/models', {
    data: {
      code,
      name,
      assetType: 'LOGICAL_MODEL',
      description: 'E2E data policy resource fixture',
      enabled: true,
      definitionSql: 'select 1',
      targetSourceId: null,
      targetTableName: null,
      fields: [],
    },
  })
  if (response.status() !== 201) {
    throw new Error(`创建治理资产夹具失败: HTTP ${response.status()} ${await response.text()}`)
  }
  const body = (await response.json()) as { id?: string }
  if (typeof body.id !== 'string' || body.id.length === 0) {
    throw new Error('创建治理资产夹具失败：响应缺少 id')
  }
  createdAssetIds.push(body.id)
  return body.id
}

test.beforeAll(async ({ browser }) => {
  mkdirSync(ARTIFACT_DIR, { recursive: true })

  // 1. 管理员 API 登录与资源树（按编码收集权限资源 ID）。
  api = await playwrightRequest.newContext({ baseURL: BASE_URL })
  const loginResponse = await api.post('/api/v1/auth/login', {
    data: { username: ADMIN_USERNAME, password: ADMIN_PASSWORD },
  })
  if (loginResponse.status() !== 200) {
    throw new Error(
      `管理员 API 登录失败: HTTP ${loginResponse.status()} ${await loginResponse.text()}（E2E 默认使用 dev 引导账号，可用 E2E_ADMIN_USERNAME/E2E_ADMIN_PASSWORD 覆盖）`,
    )
  }
  adminToken = ((await loginResponse.json()) as { token: string }).token
  apiAdmin = await playwrightRequest.newContext({
    baseURL: BASE_URL,
    extraHTTPHeaders: { Authorization: `Bearer ${adminToken}` },
  })

  const meResponse = await apiAdmin.get('/api/v1/auth/me')
  if (!meResponse.ok()) {
    throw new Error(`管理员 /auth/me 失败: HTTP ${meResponse.status()}`)
  }
  const me = (await meResponse.json()) as {
    id: number
    username: string
    displayName: string
    permissions: string[]
  }
  adminDisplayName = me.displayName
  // 遗留行 SQL 夹具必须写入后端实际使用的专用库；配置错误时尽早失败并提示。
  assertSqlFixtureDatabase(ADMIN_USERNAME)

  // 采集最终 jar 的 /actuator/info（commit/version 等版本证据）；失败不阻塞 E2E，但会记录在 run-info 中。
  let actuatorInfo: unknown = null
  let actuatorInfoStatus = 'not-requested'
  try {
    const infoResponse = await fetch(`${BACKEND_URL}/actuator/info`, {
      headers: { Accept: 'application/json', Authorization: `Bearer ${adminToken}` },
    })
    actuatorInfoStatus = String(infoResponse.status)
    if (infoResponse.ok) {
      actuatorInfo = await infoResponse.json()
    }
  } catch (error) {
    actuatorInfoStatus = `error: ${error instanceof Error ? error.message : String(error)}`
  }

  const treeResponse = await apiAdmin.get('/api/v1/system/resources/tree')
  if (!treeResponse.ok()) {
    throw new Error(`读取资源树失败: HTTP ${treeResponse.status()}`)
  }
  const tree = (await treeResponse.json()) as { items: ResourceNode[] }
  for (const [code, id] of collectResourceIds(tree.items)) {
    resourceIds.set(code, id)
  }
  const requiredCodes = [
    'menu:system',
    'menu:system:data-policies',
    'system:policy:read',
    'system:policy:create',
    'system:policy:update',
    'system:policy:delete',
  ]
  const missing = requiredCodes.filter((code) => !resourceIds.has(code))
  if (missing.length > 0) {
    throw new Error(`后端缺少必要资源编码: ${missing.join(', ')}`)
  }
  const idOf = (code: string): number => resourceIds.get(code) as number
  const readerResourceIds = [
    idOf('menu:system'),
    idOf('menu:system:data-policies'),
    idOf('system:policy:read'),
  ]
  const editorResourceIds = [
    ...readerResourceIds,
    idOf('system:policy:create'),
    idOf('system:policy:update'),
    idOf('system:policy:delete'),
  ]

  // 2. 创建测试角色与用户：reader 仅只读；editor 可 CRUD 但没有任何关联读权限（验证手输 ID 回退）。
  readerRoleId = await adminCreateRole(READER_ROLE_CODE, `E2E Reader ${RUN_ID}`)
  editorRoleId = await adminCreateRole(EDITOR_ROLE_CODE, `E2E Editor ${RUN_ID}`)
  await assignRoleResources(readerRoleId, readerResourceIds)
  await assignRoleResources(editorRoleId, editorResourceIds)
  readerUserId = await adminCreateUser(READER_USERNAME, 'E2E Reader', readerRoleId)
  editorUserId = await adminCreateUser(EDITOR_USERNAME, 'E2E Editor', editorRoleId)

  // 3. GA 后端会校验 TABLE 资源存在于 gov_asset：经治理模型 API 创建两个真实资产作为策略资源。
  //    paginationAssetId 用于 25 条分页策略；crudAssetId 用于 UI 新建/编辑/删除策略（两套数据过滤隔离）。
  paginationAssetId = await adminCreateLogicalAsset(
    `e2e_policy_asset_pg_${RUN_ID}`,
    'E2E Policy Asset (pagination)',
  )
  crudAssetId = await adminCreateLogicalAsset(
    `e2e_policy_asset_crud_${RUN_ID}`,
    'E2E Policy Asset (CRUD)',
  )

  // 4. 25 条同主体/同资源策略用于分页与快速翻页竞态。
  const paginationIds: number[] = []
  for (let index = 0; index < 25; index += 1) {
    paginationIds.push(
      await adminCreatePolicy({
        subjectType: 'USER',
        subjectId: String(editorUserId),
        resourceType: 'TABLE',
        resourceId: paginationAssetId,
        action: 'QUERY',
        effect: 'DENY',
        maskType: null,
        enabled: true,
      }),
    )
  }
  sortedPaginationIds = [...paginationIds].sort((a, b) => b - a)

  // 5. 1 条遗留只读行：GA 后端已拒绝 ORG_NODE/PREVIEW/非 UUID 资源，直接 SQL 写入专用库，
  //    以验证前端对存量/历史行的只读展示与 tooltip 原因（不弱化原有覆盖）。
  legacyPolicyId = insertLegacyDataPolicyFixture({
    subjectType: 'ORG_NODE',
    subjectId: LEGACY_SUBJECT_ID,
    resourceType: 'DATASET',
    resourceId: LEGACY_RESOURCE_ID,
    action: 'PREVIEW',
    effect: 'DENY',
    enabled: true,
  })
  createdPolicyIds.push(legacyPolicyId)

  // 6. 三个浏览器上下文：管理员（主页面）、编辑者、只读用户。
  adminContext = await browser.newContext({ baseURL: BASE_URL })
  adminPage = await adminContext.newPage()
  adminErrors = trackPageErrors(adminPage)
  await loginViaUi(adminPage, ADMIN_USERNAME, ADMIN_PASSWORD)
  await expect(adminPage.locator('.user-name')).toHaveText(adminDisplayName)

  editorContext = await browser.newContext({ baseURL: BASE_URL })
  editorPage = await editorContext.newPage()
  editorErrors = trackPageErrors(editorPage)
  await loginViaUi(editorPage, EDITOR_USERNAME, USER_PASSWORD)
  await editorPage.goto('/system/data-policies')
  await expect(editorPage.locator('.page-title')).toHaveText('数据策略')
  await expect(editorPage.locator('.el-table')).toBeVisible()

  readerContext = await browser.newContext({ baseURL: BASE_URL })
  readerPage = await readerContext.newPage()
  readerErrors = trackPageErrors(readerPage)
  await loginViaUi(readerPage, READER_USERNAME, USER_PASSWORD)
  await readerPage.goto('/system/data-policies')
  await expect(readerPage.locator('.page-title')).toHaveText('数据策略')
  await expect(policyRows(readerPage).first()).toBeVisible()

  writeFileSync(
    join(ARTIFACT_DIR, 'run-info.json'),
    JSON.stringify(
      {
        baseUrl: BASE_URL,
        backendUrl: BACKEND_URL,
        database: E2E_DB_NAME,
        startedAt: new Date().toISOString(),
        runId: RUN_ID,
        actuator: { url: `${BACKEND_URL}/actuator/info`, status: actuatorInfoStatus, info: actuatorInfo },
        admin: { username: ADMIN_USERNAME, displayName: adminDisplayName, id: me.id },
        reader: {
          username: READER_USERNAME,
          userId: readerUserId,
          roleId: readerRoleId,
          roleCode: READER_ROLE_CODE,
        },
        editor: {
          username: EDITOR_USERNAME,
          userId: editorUserId,
          roleId: editorRoleId,
          roleCode: EDITOR_ROLE_CODE,
        },
        policies: {
          paginationCount: sortedPaginationIds.length,
          paginationIds: sortedPaginationIds,
          legacyPolicyId,
          legacyFixture: {
            subjectId: LEGACY_SUBJECT_ID,
            resourceId: LEGACY_RESOURCE_ID,
            insertedVia: 'sql',
          },
        },
        assets: { paginationAssetId, crudAssetId },
      },
      null,
      2,
    ),
    'utf8',
  )
})

test.afterAll(async () => {
  // 只清理本 spec 创建的数据；不触碰开发库或其他数据。
  if (apiAdmin) {
    for (const id of createdPolicyIds) {
      try {
        const response = await apiAdmin.delete(`/api/v1/system/data-policies/${id}`)
        if (!response.ok() && id === legacyPolicyId) {
          // 遗留行由 SQL 写入；API 删除失败时（如已被用例删除）以 SQL 兜底，避免残留。
          deleteDataPolicyFixtureRow(id)
        }
      } catch {
        // 已被用例删除或上下文已关闭；遗留行再尝试 SQL 兜底。
        if (id === legacyPolicyId) {
          try {
            deleteDataPolicyFixtureRow(id)
          } catch {
            // best-effort
          }
        }
      }
    }
    for (const assetId of createdAssetIds) {
      try {
        await apiAdmin.delete(`/api/v1/governance/models/${assetId}`)
      } catch {
        // best-effort（策略清理后再删资产；失败不影响其他清理）
      }
    }
    for (const userId of [readerUserId, editorUserId]) {
      if (userId > 0) {
        try {
          await apiAdmin.put(`/api/v1/system/users/${userId}`, {
            data: { displayName: userId === readerUserId ? 'E2E Reader' : 'E2E Editor', enabled: false },
          })
        } catch {
          // best-effort
        }
      }
    }
    for (const roleId of [readerRoleId, editorRoleId]) {
      if (roleId > 0) {
        try {
          await apiAdmin.put(`/api/v1/system/roles/${roleId}`, {
            data: {
              name: roleId === readerRoleId ? `E2E Reader ${RUN_ID}` : `E2E Editor ${RUN_ID}`,
              enabled: false,
            },
          })
        } catch {
          // best-effort
        }
      }
    }
  }
  await adminContext?.close().catch(() => undefined)
  await editorContext?.close().catch(() => undefined)
  await readerContext?.close().catch(() => undefined)
  await apiAdmin?.dispose().catch(() => undefined)
  await api?.dispose().catch(() => undefined)
})

test('登录页：错误密码 401、连续失败触发 429、正确凭据登录并刷新保持', async ({ browser }) => {
  const context = await browser.newContext({ baseURL: BASE_URL })
  const page = await context.newPage()
  const errors = trackPageErrors(page)
  try {
    await page.goto('/login')
    await page.getByPlaceholder('请输入用户名').waitFor()
    await screenshot(page, '01-login')

    const unknownUser = `e2e_unknown_${RUN_ID}`
    const loginButton = page.getByRole('button', { name: '登录', exact: true })
    for (let attempt = 1; attempt <= 5; attempt += 1) {
      await page.getByPlaceholder('请输入用户名').fill(unknownUser)
      await page.getByPlaceholder('请输入密码').fill('Wrong-Pass-123!')
      const [response] = await Promise.all([
        page.waitForResponse(
          (candidate) =>
            candidate.url().endsWith('/api/v1/auth/login') &&
            candidate.request().method() === 'POST',
        ),
        loginButton.click(),
      ])
      expect(response.status(), `第 ${attempt} 次错误密码应返回 401`).toBe(401)
      await expect(page.locator('.login-alert')).toContainText('用户名或密码错误，或账号已被停用')
    }

    // 第 6 次：同一用户名+IP 的失败次数达到阈值 → 429 + Retry-After（后端真实限流）。
    const [blocked] = await Promise.all([
      page.waitForResponse(
        (candidate) =>
          candidate.url().endsWith('/api/v1/auth/login') &&
          candidate.request().method() === 'POST',
      ),
      loginButton.click(),
    ])
    expect(blocked.status()).toBe(429)
    await expect(page.locator('.login-alert')).toContainText(/Too many failed login attempts/i)
    await screenshot(page, '02-login-rate-limited')

    // 正确凭据仍可登录（限流只针对该未知用户名+IP 计数；管理员用户名未被锁定）。
    await page.getByPlaceholder('请输入用户名').fill(ADMIN_USERNAME)
    await page.getByPlaceholder('请输入密码').fill(ADMIN_PASSWORD)
    const [loginResponse] = await Promise.all([
      page.waitForResponse(
        (candidate) =>
          candidate.url().endsWith('/api/v1/auth/login') &&
          candidate.request().method() === 'POST',
      ),
      loginButton.click(),
    ])
    expect(loginResponse.status()).toBe(200)
    await page.waitForURL(/\/dashboard(?:\?|$)/, { timeout: 20_000 })
    await expect(page.locator('.user-name')).toHaveText(adminDisplayName)

    const session = await readStoredSession(page)
    expect(session?.token).toBeTruthy()
    expect(session?.username).toBe(ADMIN_USERNAME)
    expect(session?.expiresAt).toBeGreaterThan(Date.now())
    await screenshot(page, '03-dashboard-admin')

    // 刷新保持：会话从 localStorage 恢复，重新加载 /me 后仍显示管理员身份。
    await page.reload()
    await expect(page.locator('.user-name')).toHaveText(adminDisplayName)
    expect(page.url()).toContain('/dashboard')
    const afterReload = await readStoredSession(page)
    expect(afterReload?.token).toBe(session?.token)
    expect(afterReload?.expiresAt).toBe(session?.expiresAt)
    expectNoConsoleErrors(errors, [ALLOW_HTTP_ERROR_CONSOLE])
  } finally {
    await context.close()
  }
})

test('会话过期：按 expiresIn 定时清理并跳登录；启动时丢弃已过期会话', async ({ browser }) => {
  const context = await browser.newContext({ baseURL: BASE_URL })
  const page = await context.newPage()
  const errors = trackPageErrors(page)
  try {
    await loginViaUi(page, ADMIN_USERNAME, ADMIN_PASSWORD)
    const session = await readStoredSession(page)
    expect(session?.expiresAt).toBeGreaterThan(Date.now())

    // 把持久化会话的到期时间改到约 6 秒后并刷新：/me 成功、页面保持登录，随后由前端定时器到期清理。
    await page.evaluate((key) => {
      const raw = window.localStorage.getItem(key)
      if (!raw) {
        throw new Error('missing persisted session')
      }
      const parsed = JSON.parse(raw) as { expiresAt?: number }
      parsed.expiresAt = Date.now() + 6000
      window.localStorage.setItem(key, JSON.stringify(parsed))
    }, AUTH_STORAGE_KEY)
    const reloadedAt = Date.now()
    await page.reload()
    await page.waitForURL(/\/dashboard(?:\?|$)/, { timeout: 5000 })
    await expect(page.locator('.user-name')).toHaveText(adminDisplayName)
    const redirectElapsed = Date.now() - reloadedAt
    expect(redirectElapsed, '刷新后应保持登录直到定时器到期').toBeLessThan(6000)

    await page.waitForURL(/\/login(?:\?|$)/, { timeout: 15_000 })
    expect(await readStoredSession(page)).toBeNull()
    await expect(page.getByPlaceholder('请输入用户名')).toBeVisible()
    await expect(
      page.locator('.el-message--warning').filter({ hasText: '登录已过期，请重新登录' }),
    ).toBeVisible()
    await screenshot(page, '04-session-expired')

    // 启动时已过期：刷新不再恢复会话，立即回登录页并清理存储。
    await loginViaUi(page, ADMIN_USERNAME, ADMIN_PASSWORD)
    await page.evaluate((key) => {
      const raw = window.localStorage.getItem(key)
      if (!raw) {
        throw new Error('missing persisted session')
      }
      const parsed = JSON.parse(raw) as { expiresAt?: number }
      parsed.expiresAt = Date.now() - 1000
      window.localStorage.setItem(key, JSON.stringify(parsed))
    }, AUTH_STORAGE_KEY)
    await page.reload()
    await page.waitForURL(/\/login(?:\?|$)/, { timeout: 10_000 })
    expect(await readStoredSession(page)).toBeNull()
    await expect(page.getByPlaceholder('请输入用户名')).toBeVisible()
    await expect(
      page.locator('.el-message--warning').filter({ hasText: '登录已过期，请重新登录' }),
    ).toBeVisible()
    await screenshot(page, '05-session-expired-on-load')
    expectNoConsoleErrors(errors)
  } finally {
    await context.close()
  }
})

test('多标签页：登出同步与 token 替换后身份/权限同步（H8）', async ({ browser }) => {
  const context = await browser.newContext({ baseURL: BASE_URL })
  const pageA = await context.newPage()
  const errorsA = trackPageErrors(pageA)
  try {
    await loginViaUi(pageA, ADMIN_USERNAME, ADMIN_PASSWORD)
    await expect(pageA.locator('.user-name')).toHaveText(adminDisplayName)
    const adminSession = await readStoredSession(pageA)
    expect(adminSession?.token).toBeTruthy()

    // 同一上下文的第二个标签页共享 localStorage：直接进入应已登录。
    const pageB = await context.newPage()
    const errorsB = trackPageErrors(pageB)
    await pageB.goto('/dashboard')
    await expect(pageB.locator('.user-name')).toHaveText(adminDisplayName)

    // B 退出登录 → localStorage 移除 → A 通过 storage 事件同步登出并回到登录页。
    await clickUserMenuAction(pageB, '退出登录')
    await pageB.waitForURL(/\/login(?:\?|$)/, { timeout: 15_000 })
    await pageA.waitForURL(/\/login(?:\?|$)/, { timeout: 15_000 })
    expect(await readStoredSession(pageA)).toBeNull()
    expect(await readStoredSession(pageB)).toBeNull()

    // B 登录为 editor → A 仍在登录页，但通过 storage 事件采纳新 token 并刷新 /me。
    await loginViaUi(pageB, EDITOR_USERNAME, USER_PASSWORD)
    await expect(pageB.locator('.user-name')).toHaveText('E2E Editor')

    // 在 A 中做一次 SPA 导航（非整页刷新），验证 A 已实时采纳新 token 与身份，而非依赖刷新重新读存储。
    await pageA.evaluate(() => {
      window.history.pushState({}, '', '/system/data-policies')
      window.dispatchEvent(new PopStateEvent('popstate'))
    })
    await pageA.waitForURL(/\/system\/data-policies$/, { timeout: 15_000 })
    await expect(pageA.locator('.user-name')).toHaveText('E2E Editor')
    await expect(pageA.locator('.page-title')).toHaveText('数据策略')
    await expect(pageA.locator('.el-table')).toBeVisible()

    const sessionA = await readStoredSession(pageA)
    const sessionB = await readStoredSession(pageB)
    expect(sessionA?.token).toBeTruthy()
    expect(sessionA?.token).toBe(sessionB?.token)
    expect(sessionA?.token).not.toBe(adminSession?.token)
    await screenshot(pageA, '06-multi-tab-pageA-editor')
    expectNoConsoleErrors(errorsA)
    expectNoConsoleErrors(errorsB)
  } finally {
    await context.close()
  }
})

test('数据策略 M4：无关联读权限时手输 ID 新建；后端引用校验错误可见；快速双击保存只提交一次', async () => {
  editorErrors.length = 0
  const status = await filterPolicies(editorPage, {
    subjectId: String(editorUserId),
    resourceId: crudAssetId,
  })
  expect(status).toBe(200)
  await expectPolicyRowCount(editorPage, 0)

  await editorPage.getByRole('button', { name: '新建数据策略', exact: true }).click()
  const dialog = editorPage.locator('.el-dialog:visible').last()
  await expect(dialog.locator('.el-dialog__title')).toHaveText('新建数据策略')

  const subjectField = formItem(dialog, '主体 ID')
  const datasetResourceField = formItem(dialog, '资源 ID')
  await expect(subjectField).toContainText('缺少 system:user:read 权限')
  await expect(datasetResourceField).toContainText('缺少 analytics:dataset:read 权限')
  await subjectField.locator('input').first().fill(String(editorUserId))
  await datasetResourceField.locator('input').first().fill(MISSING_RESOURCE_UUID)

  // GA 后端已校验引用存在性：不存在的 DATASET 必须返回 400，页面保留表单并展示后端 message。
  const invalidResponsePromise = editorPage.waitForResponse(
    (candidate) =>
      candidate.request().method() === 'POST' &&
      candidate.url().endsWith('/api/v1/system/data-policies'),
  )
  await dialog.getByRole('button', { name: '保存', exact: true }).click()
  const invalidResponse = await invalidResponsePromise
  expect(invalidResponse.status(), '不存在的 DATASET 应被 GA 后端拒绝').toBe(400)
  const invalidBody = (await invalidResponse.json()) as { error: string; message: string }
  expect(invalidBody.error).toBe('bad_request')
  expect(invalidBody.message).toContain(
    `resource DATASET ${MISSING_RESOURCE_UUID} does not exist`,
  )
  const formErrorAlert = dialog.locator('.el-alert--error')
  await expect(formErrorAlert).toContainText(
    `resource DATASET ${MISSING_RESOURCE_UUID} does not exist`,
  )
  await expect(dialog.locator('.el-dialog__title')).toHaveText('新建数据策略')
  await expect(dialog.getByRole('button', { name: '保存', exact: true })).toBeEnabled()
  await screenshot(editorPage, '07a-editor-validation-error')

  // 改为 TABLE 并手输真实 LOGICAL_MODEL 资产 UUID（editor 缺少 governance:asset:read，仍走手工输入回退）。
  await chooseSelectOption(editorPage, formItem(dialog, '资源类型'), '表/资产（TABLE）')
  const assetResourceField = formItem(dialog, '资源 ID')
  await expect(assetResourceField).toContainText('缺少 governance:asset:read 权限')
  const assetInput = assetResourceField.locator('input').first()
  await expect(assetInput).toHaveAttribute('placeholder', '请输入资产 UUID')
  await assetInput.fill(crudAssetId)
  await expect(formItem(dialog, '主体 ID').locator('input').first()).toHaveValue(String(editorUserId))
  await screenshot(editorPage, '07-editor-create-dialog')

  let postCount = 0
  // 延迟 POST 响应，放大“保存中”窗口，验证保存锁前移后快速双击仍只发一次请求。
  await editorPage.route(/\/api\/v1\/system\/data-policies$/, async (route) => {
    if (route.request().method() === 'POST') {
      postCount += 1
      await new Promise((resolve) => setTimeout(resolve, 500))
    }
    await route.continue()
  })
  try {
    const responsePromise = editorPage.waitForResponse(
      (candidate) =>
        candidate.request().method() === 'POST' &&
        candidate.url().endsWith('/api/v1/system/data-policies'),
    )
    const saveButton = dialog.getByRole('button', { name: '保存', exact: true })
    // 同一任务内连续触发两次 click：第一次提交后保存锁立即生效，第二次不得再进入校验/请求。
    await saveButton.evaluate((element) => {
      const button = element as HTMLButtonElement
      button.click()
      button.click()
    })
    const response = await responsePromise
    expect(response.status()).toBe(201)
    const created = (await response.json()) as {
      id: number
      resourceType: string
      resourceId: string
      action: string
      effect: string
    }
    crudPolicyId = created.id
    createdPolicyIds.push(created.id)
    expect(created).toMatchObject({
      resourceType: 'TABLE',
      resourceId: crudAssetId,
      action: 'QUERY',
      effect: 'DENY',
    })
    expect(postCount, '快速双击只应发出一次 POST').toBe(1)

    await expect(
      editorPage.locator('.el-message--success').filter({ hasText: '数据策略已创建' }),
    ).toBeVisible()
    await expect(dialog).toBeHidden()
    await expectPolicyRowCount(editorPage, 1)
    await expect(policyRowByText(editorPage, `#${created.id}`)).toBeVisible()

    const apiList = await apiAdmin.get('/api/v1/system/data-policies', {
      params: { subjectId: String(editorUserId), resourceId: crudAssetId, page: 1, size: 100 },
    })
    const apiBody = (await apiList.json()) as { total: number; items: Array<{ id: number }> }
    expect(apiBody.total).toBe(1)
    expect(apiBody.items[0]?.id).toBe(created.id)
    await screenshot(editorPage, '08-policy-created')
  } finally {
    await editorPage.unroute(/\/api\/v1\/system\/data-policies$/)
  }
  // 故意提交不存在的资源会得到 400，浏览器会记录一条资源加载错误；除此之外不应有控制台错误。
  expectNoConsoleErrors(editorErrors, [ALLOW_HTTP_ERROR_CONSOLE])
})

test('数据策略 M4：编辑动作与启用状态并全量保存', async () => {
  editorErrors.length = 0
  expect(crudPolicyId).not.toBeNull()
  const id = crudPolicyId as number
  const row = policyRowByText(editorPage, `#${id}`)
  await expect(row).toBeVisible()
  await row.getByRole('button', { name: '编辑', exact: true }).click()

  const dialog = editorPage.locator('.el-dialog:visible').last()
  await expect(dialog.locator('.el-dialog__title')).toHaveText('编辑数据策略')

  await chooseSelectOption(editorPage, formItem(dialog, '动作'), '导出（EXPORT）')
  const switchItem = formItem(dialog, '启用')
  const switchControl = switchItem.locator('[role="switch"]')
  await expect(switchControl).toHaveAttribute('aria-checked', 'true')
  await switchItem.locator('.el-switch').click()
  await expect(switchControl).toHaveAttribute('aria-checked', 'false')
  await screenshot(editorPage, '09-policy-edit-dialog')

  const responsePromise = editorPage.waitForResponse(
    (candidate) =>
      candidate.request().method() === 'PUT' &&
      candidate.url().endsWith(`/api/v1/system/data-policies/${id}`),
  )
  await dialog.getByRole('button', { name: '保存', exact: true }).click()
  const response = await responsePromise
  expect(response.status()).toBe(200)
  const updated = (await response.json()) as {
    action: string
    enabled: boolean
    maskType: string | null
    subjectId: string
    resourceType: string
    resourceId: string
  }
  expect(updated).toMatchObject({
    action: 'EXPORT',
    enabled: false,
    maskType: null,
    subjectId: String(editorUserId),
    resourceType: 'TABLE',
    resourceId: crudAssetId,
  })

  await expect(dialog).toBeHidden()
  await expect(
    editorPage.locator('.el-message--success').filter({ hasText: '数据策略已更新' }),
  ).toBeVisible()
  const updatedRow = policyRowByText(editorPage, `#${id}`)
  await expect(updatedRow).toContainText('导出（EXPORT）')
  await expect(updatedRow.getByText('停用', { exact: true })).toBeVisible()
  await screenshot(editorPage, '10-policy-edited')
  expectNoConsoleErrors(editorErrors)
})

test('数据策略 M4：确认删除并从列表与 API 移除', async () => {
  editorErrors.length = 0
  expect(crudPolicyId).not.toBeNull()
  const id = crudPolicyId as number
  const row = policyRowByText(editorPage, `#${id}`)
  await expect(row).toBeVisible()
  await row.getByRole('button', { name: '删除', exact: true }).click()

  const box = editorPage.locator('.el-message-box')
  await expect(box).toBeVisible()
  await expect(box.locator('.el-message-box__title')).toHaveText('删除数据策略')
  const responsePromise = editorPage.waitForResponse(
    (candidate) =>
      candidate.request().method() === 'DELETE' &&
      candidate.url().endsWith(`/api/v1/system/data-policies/${id}`),
  )
  await box.getByRole('button', { name: '删除', exact: true }).click()
  expect((await responsePromise).status()).toBe(204)
  await expect(
    editorPage.locator('.el-message--success').filter({ hasText: '数据策略已删除' }),
  ).toBeVisible()
  await expectPolicyRowCount(editorPage, 0)
  await screenshot(editorPage, '11-policy-deleted')

  const apiList = await apiAdmin.get('/api/v1/system/data-policies', {
    params: { subjectId: String(editorUserId), resourceId: crudAssetId, page: 1, size: 100 },
  })
  const apiBody = (await apiList.json()) as { total: number }
  expect(apiBody.total).toBe(0)
  expectNoConsoleErrors(editorErrors)
})

test('数据策略 M4：遗留只读行可见、提示原因且不提供编辑/删除', async () => {
  adminErrors.length = 0
  await adminPage.goto('/system/data-policies')
  await expect(adminPage.locator('.page-title')).toHaveText('数据策略')
  const status = await filterPolicies(adminPage, {
    subjectId: LEGACY_SUBJECT_ID,
    resourceId: LEGACY_RESOURCE_ID,
  })
  expect(status).toBe(200)
  await expectPolicyRowCount(adminPage, 1)

  const row = policyRowByText(adminPage, '遗留只读')
  await expect(row).toBeVisible()
  await expect(row.getByText('遗留只读', { exact: true })).toBeVisible()
  await expect(row.getByRole('button', { name: '编辑', exact: true })).toHaveCount(0)
  await expect(row.getByRole('button', { name: '删除', exact: true })).toHaveCount(0)

  await row.getByText('遗留只读', { exact: true }).hover()
  const tooltip = adminPage.getByRole('tooltip').filter({ hasText: '主体类型「ORG_NODE」不受支持' })
  await expect(tooltip).toBeVisible()
  await expect(tooltip).toContainText('动作「PREVIEW」不受支持（仅 QUERY/EXPORT）')
  await expect(tooltip).toContainText('资源 ID 不是标准 UUID')
  await screenshot(adminPage, '12-legacy-readonly')
  expectNoConsoleErrors(adminErrors)
})

test('数据策略 M4：快速翻页时旧响应不覆盖新页（M12 latestRequest）', async () => {
  adminErrors.length = 0
  await adminPage.goto('/system/data-policies')
  await expect(adminPage.locator('.page-title')).toHaveText('数据策略')
  const status = await filterPolicies(adminPage, {
    subjectId: String(editorUserId),
    resourceId: paginationAssetId,
  })
  expect(status).toBe(200)
  await expectPolicyRowCount(adminPage, 20)

  const expectedPage1 = sortedPaginationIds.slice(0, 20).map((id) => `#${id}`)
  const expectedPage2 = sortedPaginationIds.slice(20).map((id) => `#${id}`)
  const codeTexts = async (): Promise<string[]> =>
    (await adminPage.locator('.el-table__body tbody tr .code-text').allTextContents()).map((text) =>
      text.trim(),
    )
  expect(await codeTexts()).toEqual(expectedPage1)

  // Element Plus 第 1 页的文本带前后空格（" 1 "），用无障碍名称定位更稳定。
  const page2Button = adminPage.getByRole('listitem', { name: '第 2 页', exact: true })
  const page1Button = adminPage.getByRole('listitem', { name: '第 1 页', exact: true })
  await expect(page2Button).toBeVisible()

  // 仅延迟第 2 页 GET；第 1 页快速返回，模拟旧响应迟到。
  await adminPage.route('**/api/v1/system/data-policies*', async (route) => {
    const request = route.request()
    if (request.method() === 'GET' && new URL(request.url()).searchParams.get('page') === '2') {
      await new Promise((resolve) => setTimeout(resolve, 1200))
    }
    await route.continue()
  })
  try {
    const isPage2 = (url: string): boolean => {
      try {
        return new URL(url).searchParams.get('page') === '2'
      } catch {
        return false
      }
    }
    const page2Request = adminPage.waitForRequest(
      (request) => request.method() === 'GET' && isPage2(request.url()),
    )
    const page2Response = adminPage.waitForResponse((response) => isPage2(response.url()))
    await page2Button.click()
    await page2Request

    const page1Response = adminPage.waitForResponse(
      (response) =>
        response.request().method() === 'GET' &&
        new URL(response.url()).searchParams.get('page') === '1',
    )
    await page1Button.click()
    expect((await page1Response).status()).toBe(200)
    expect((await page2Response).status()).toBe(200)

    // 两页响应均已返回；迟到的第 2 页响应不得覆盖已回到的第 1 页。
    await expect(adminPage.locator('.el-pager li.is-active')).toHaveText('1')
    await expect.poll(codeTexts).toEqual(expectedPage1)
    expect(await codeTexts()).not.toEqual(expectedPage2)
    await screenshot(adminPage, '13-pagination-race')
  } finally {
    await adminPage.unroute('**/api/v1/system/data-policies*')
  }
  expectNoConsoleErrors(adminErrors)
})

test('数据策略 M4：只读账号无新建/编辑/删除；撤销读权限后 403 自动刷新并显示无权限', async () => {
  readerErrors.length = 0
  const status = await filterPolicies(readerPage, {
    subjectId: String(editorUserId),
    resourceId: paginationAssetId,
  })
  expect(status).toBe(200)
  await expectPolicyRowCount(readerPage, 20)
  await expect(readerPage.getByRole('button', { name: '新建数据策略', exact: true })).toHaveCount(0)
  const firstRow = policyRows(readerPage).first()
  await expect(firstRow.getByRole('button', { name: '编辑', exact: true })).toHaveCount(0)
  await expect(firstRow.getByRole('button', { name: '删除', exact: true })).toHaveCount(0)
  await screenshot(readerPage, '14-reader-readonly')

  // 撤销 system:policy:read（保留数据策略菜单，确保停留在本页并展示缺少权限说明）。
  const readerResourceIds = [
    resourceIds.get('menu:system') as number,
    resourceIds.get('menu:system:data-policies') as number,
  ]
  await assignRoleResources(readerRoleId, readerResourceIds)

  const forbiddenStatus = await filterPolicies(readerPage, {
    subjectId: String(editorUserId),
    resourceId: paginationAssetId,
  })
  expect(forbiddenStatus, '撤销读权限后查询应返回 403').toBe(403)
  await expect(
    readerPage.locator('.el-alert__title').filter({ hasText: '缺少 system:policy:read 权限' }),
  ).toBeVisible()
  await expect(readerPage.locator('.el-table')).toHaveCount(0)
  await expect(readerPage.getByRole('button', { name: '新建数据策略', exact: true })).toHaveCount(0)
  await screenshot(readerPage, '15-reader-no-permission')

  // 恢复权限；页面认证信息稍后由键盘「刷新认证信息」重新拉取 /me 后恢复列表。
  await assignRoleResources(readerRoleId, [
    ...readerResourceIds,
    resourceIds.get('system:policy:read') as number,
  ])
  expectNoConsoleErrors(readerErrors, [ALLOW_HTTP_ERROR_CONSOLE])
})

test('键盘可访问性：用户菜单 Enter 打开、方向键/Escape、键盘刷新认证信息与退出登录', async () => {
  readerErrors.length = 0
  const trigger = readerPage.locator('#user-menu-trigger')
  const menu = readerPage.locator('#user-menu')
  const refreshItem = menu.getByRole('menuitem', { name: '刷新认证信息', exact: true })
  const logoutItem = menu.getByRole('menuitem', { name: '退出登录', exact: true })

  await trigger.focus()
  await expect(trigger).toBeFocused()
  await readerPage.keyboard.press('Enter')
  await expect(menu).toBeVisible()
  await expect(trigger).toHaveAttribute('aria-expanded', 'true')
  await expect(refreshItem).toBeFocused()

  await readerPage.keyboard.press('ArrowDown')
  await expect(logoutItem).toBeFocused()
  await readerPage.keyboard.press('ArrowUp')
  await expect(refreshItem).toBeFocused()
  await readerPage.keyboard.press('Escape')
  await expect(menu).toBeHidden()
  await expect(trigger).toHaveAttribute('aria-expanded', 'false')
  await expect(trigger).toBeFocused()

  // 重新打开并键盘触发刷新：/me 重新拉取已恢复的 system:policy:read，列表自动恢复。
  await readerPage.keyboard.press('Enter')
  await expect(refreshItem).toBeFocused()
  await screenshot(readerPage, '16-reader-keyboard-menu')
  await readerPage.keyboard.press('Enter')
  await expect(
    readerPage.locator('.el-message--success').filter({ hasText: '已刷新认证信息' }),
  ).toBeVisible()
  await expect(
    readerPage.locator('.el-alert__title').filter({ hasText: '缺少 system:policy:read 权限' }),
  ).toHaveCount(0)
  await expect(readerPage.locator('.el-table')).toBeVisible()
  await expectPolicyRowCount(readerPage, 20)
  await screenshot(readerPage, '17-reader-refreshed')

  // 键盘退出登录：Enter 打开 → ArrowDown 到「退出登录」→ Enter。
  await trigger.focus()
  await readerPage.keyboard.press('Enter')
  await expect(refreshItem).toBeFocused()
  await readerPage.keyboard.press('ArrowDown')
  await expect(logoutItem).toBeFocused()
  await readerPage.keyboard.press('Enter')
  await readerPage.waitForURL(/\/login(?:\?|$)/, { timeout: 15_000 })
  expect(await readStoredSession(readerPage)).toBeNull()
  await expect(readerPage.getByPlaceholder('请输入用户名')).toBeVisible()
  await screenshot(readerPage, '18-reader-keyboard-logout')
  expectNoConsoleErrors(readerErrors)
})

test('关键页面冒烟：无控制台错误与未捕获异常', async () => {
  adminErrors.length = 0
  const routes: Array<{ path: string; title: string }> = [
    { path: '/dashboard', title: '工作台' },
    { path: '/system/users', title: '用户管理' },
    { path: '/system/roles', title: '角色管理' },
    { path: '/system/resources', title: '菜单与权限' },
    { path: '/system/audit', title: '审计日志' },
    { path: '/system/org-trees', title: '组织架构（预留）' },
    { path: '/system/data-policies', title: '数据策略' },
    { path: '/scheduler/tasks', title: '调度任务' },
    { path: '/governance/sources', title: '数据源' },
    { path: '/governance/catalog', title: '资产目录' },
    { path: '/governance/models', title: '模型与宽表' },
    { path: '/governance/collections', title: '数据采集' },
    { path: '/governance/lineage', title: '血缘' },
    { path: '/governance/quality', title: '数据质量' },
    { path: '/analytics/datasets', title: '数据集' },
    { path: '/analytics/explore', title: '自助探索' },
    { path: '/analytics/cubes', title: '多维模型' },
    { path: '/analytics/dashboards', title: '仪表盘' },
    { path: '/market/catalog', title: '产品目录' },
    { path: '/market/products', title: '产品管理' },
    { path: '/market/applications', title: '申请审批' },
    { path: '/market/grants', title: '授权管理' },
  ]

  for (const [index, route] of routes.entries()) {
    await adminPage.goto(route.path)
    await expect(adminPage.locator('.page-title')).toHaveText(route.title)
    // 等待页面数据请求完成并渲染（本地环境通常 < 300ms）。
    await adminPage.waitForTimeout(700)
    await expect(adminPage.locator('.page-title')).toBeVisible()
    const name = route.path.replace(/^\//, '').replace(/\//g, '_')
    await screenshot(adminPage, `smoke-${String(index + 1).padStart(2, '0')}-${name}`, false)
  }
  expectNoConsoleErrors(adminErrors)
})

test('退出登录：清理会话并回到登录页，刷新后不再保持登录', async () => {
  adminErrors.length = 0
  await adminPage.goto('/dashboard')
  await expect(adminPage.locator('.user-name')).toHaveText(adminDisplayName)
  await clickUserMenuAction(adminPage, '退出登录')
  await adminPage.waitForURL(/\/login(?:\?|$)/, { timeout: 15_000 })
  expect(await readStoredSession(adminPage)).toBeNull()
  await expect(adminPage.getByPlaceholder('请输入用户名')).toBeVisible()
  await screenshot(adminPage, '19-admin-logout')
  await adminPage.reload()
  await expect(adminPage.getByPlaceholder('请输入用户名')).toBeVisible()
  expect(adminPage.url()).toContain('/login')
  expectNoConsoleErrors(adminErrors)
})
