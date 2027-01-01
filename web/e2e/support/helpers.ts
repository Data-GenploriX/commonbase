import { execFileSync } from 'node:child_process'
import { mkdirSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

import { expect, type Locator, type Page } from '@playwright/test'

/** e2e/support/helpers.ts → web/ */
const webRoot = resolve(fileURLToPath(new URL('.', import.meta.url)), '..', '..')

export const BASE_URL = (process.env.E2E_BASE_URL || 'http://127.0.0.1:15173').replace(/\/+$/, '')
/** 后端直连地址：仅用于采集 /actuator/info 版本证据（浏览器 UI 始终经 Vite 同源代理 /api）。 */
export const BACKEND_URL = (process.env.E2E_BACKEND_URL || 'http://127.0.0.1:18080').replace(/\/+$/, '')
export const ADMIN_USERNAME = process.env.E2E_ADMIN_USERNAME || 'admin'
export const ADMIN_PASSWORD = process.env.E2E_ADMIN_PASSWORD || 'admin-dev-password'
export const ARTIFACT_DIR = process.env.E2E_ARTIFACT_DIR
  ? resolve(webRoot, process.env.E2E_ARTIFACT_DIR)
  : join(webRoot, 'e2e', 'artifacts')
export const AUTH_STORAGE_KEY = 'commonbase.auth.session'

/**
 * SQL 夹具（仅用于“遗留只读行”）：GA 后端的创建/更新请求会校验引用存在性与枚举，
 * 遗留行不能再经 API 构造，必须绕过校验直接写入专用 E2E 数据库。
 * 因此 E2E 运行环境需要可用的宿主 `docker` 与专用 Postgres 容器；默认值对应本地 compose。
 */
export const E2E_DB_NAME = process.env.E2E_DB_NAME || 'commonbase_v1_e2e'
export const E2E_PSQL_CONTAINER = process.env.E2E_PSQL_CONTAINER || 'commonbase-dev-postgres'
export const E2E_PSQL_USER = process.env.E2E_PSQL_USER || 'commonbase'

export interface StoredSessionSnapshot {
  token: string
  tokenType?: string
  username?: string
  expiresAt?: number
}

/** 保存截图到 E2E_ARTIFACT_DIR/screenshots（默认 web/e2e/artifacts/screenshots）。 */
export async function screenshot(page: Page, name: string, fullPage = true): Promise<void> {
  const target = join(ARTIFACT_DIR, 'screenshots', `${name}.png`)
  mkdirSync(dirname(target), { recursive: true })
  await page.screenshot({ path: target, fullPage, animations: 'disabled' })
}

/** 采集页面控制台 error 与未捕获异常，供测试断言「关键页面无控制台错误」。 */
export function trackPageErrors(page: Page): string[] {
  const errors: string[] = []
  page.on('console', (message) => {
    if (message.type() === 'error') {
      errors.push(`[console] ${message.text()}`)
    }
  })
  page.on('pageerror', (error) => {
    errors.push(`[pageerror] ${error.message}`)
  })
  return errors
}

/**
 * 断言没有未预期的控制台错误。负面用例（401/403/429 的真实 HTTP 失败）由调用方传入允许的
 * 浏览器资源加载错误正则，其余任何 console error / pageerror 都视为失败。
 */
export function expectNoConsoleErrors(errors: string[], allowed: RegExp[] = []): void {
  const unexpected = errors.filter((entry) => !allowed.some((pattern) => pattern.test(entry)))
  expect(unexpected, '页面出现未预期的控制台错误').toEqual([])
}

/** 允许浏览器对真实 400/401/403/429 响应产生的资源加载错误（负面校验用例显式传入）。 */
export const ALLOW_HTTP_ERROR_CONSOLE = /Failed to load resource: the server responded with a status of (400|401|403|429)/

/** 通过登录页完成登录（成功时等待跳转工作台）。 */
export async function loginViaUi(
  page: Page,
  username: string,
  password: string,
): Promise<void> {
  await page.goto('/login')
  await page.getByPlaceholder('请输入用户名').fill(username)
  await page.getByPlaceholder('请输入密码').fill(password)
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await page.waitForURL(/\/dashboard(?:\?|$)/, { timeout: 20_000 })
  await expect(page.locator('.user-name')).toBeVisible()
}

export async function readStoredSession(page: Page): Promise<StoredSessionSnapshot | null> {
  return page.evaluate((key) => {
    const raw = window.localStorage.getItem(key)
    return raw ? (JSON.parse(raw) as StoredSessionSnapshot) : null
  }, AUTH_STORAGE_KEY)
}

/** 在给定表单/对话框范围内按标签文本定位 el-form-item（标签与提示文本均不冲突）。 */
export function formItem(scope: Locator, label: string): Locator {
  return scope.locator('.el-form-item').filter({ hasText: label }).first()
}

/** 打开 el-select 并点击当前可见下拉中的指定选项。 */
export async function chooseSelectOption(
  page: Page,
  selectRoot: Locator,
  optionText: string,
): Promise<void> {
  await selectRoot.locator('.el-select__wrapper').first().click()
  await page
    .locator('.el-select-dropdown__item:visible')
    .filter({ hasText: optionText })
    .first()
    .click()
}

/** 通过用户下拉菜单（点击）执行操作，如 刷新认证信息 / 退出登录。 */
export async function clickUserMenuAction(
  page: Page,
  action: '刷新认证信息' | '退出登录',
): Promise<void> {
  await page.locator('#user-menu-trigger').click()
  await page.locator('#user-menu').getByRole('menuitem', { name: action, exact: true }).click()
}

/**
 * 在数据策略页按主体 ID / 资源 ID 过滤并查询；返回本次查询的 GET 响应。
 * 不强制 200（403 权限回收用例需要读取失败响应）。
 */
export async function filterPolicies(
  page: Page,
  filters: { subjectId?: string; resourceId?: string },
): Promise<number> {
  await page.getByPlaceholder('主体 ID（数字）').fill(filters.subjectId ?? '')
  await page.getByPlaceholder('资源 ID（UUID）').fill(filters.resourceId ?? '')
  const [response] = await Promise.all([
    page.waitForResponse(
      (candidate) =>
        candidate.request().method() === 'GET' &&
        /\/api\/v1\/system\/data-policies(\?|$)/.test(candidate.url()),
    ),
    page.getByRole('button', { name: '查询', exact: true }).click(),
  ])
  return response.status()
}

export function policyRows(page: Page): Locator {
  return page.locator('.el-table__body tbody tr')
}

export function policyRowByText(page: Page, text: string): Locator {
  return policyRows(page).filter({ hasText: text }).first()
}

/** 等待数据策略表格加载到指定行数（0 行时表格显示空状态）。 */
export async function expectPolicyRowCount(page: Page, count: number): Promise<void> {
  if (count === 0) {
    await expect(policyRows(page)).toHaveCount(0)
    await expect(page.locator('.el-table__empty-text')).toBeVisible()
  } else {
    await expect(policyRows(page)).toHaveCount(count)
  }
}

export interface ResourceNode {
  id: number
  code: string
  name: string
  children?: ResourceNode[]
}

/** 把 /system/resources/tree 的树展开为 code → id 映射。 */
export function collectResourceIds(items: ResourceNode[]): Map<string, number> {
  const result = new Map<string, number>()
  const visit = (nodes: ResourceNode[]): void => {
    for (const node of nodes) {
      result.set(node.code, node.id)
      if (node.children && node.children.length > 0) {
        visit(node.children)
      }
    }
  }
  visit(items)
  return result
}

/* ---------------- SQL 夹具（遗留数据策略行 / 数据库对齐校验） ---------------- */

function runPsql(statement: string): string {
  try {
    return execFileSync(
      'docker',
      [
        'exec',
        E2E_PSQL_CONTAINER,
        'psql',
        '-U',
        E2E_PSQL_USER,
        '-d',
        E2E_DB_NAME,
        // -q 抑制 INSERT/UPDATE 命令标签（如 “INSERT 0 1”），-At 只输出结果行；INSERT ... RETURNING id 才能稳定解析。
        '-q',
        '-At',
        '-v',
        'ON_ERROR_STOP=1',
        '-c',
        statement,
      ],
      { encoding: 'utf8', timeout: 20_000, stdio: ['ignore', 'pipe', 'pipe'] },
    ).trim()
  } catch (error) {
    const raw = error as { stderr?: string; message?: string }
    const detail = (raw.stderr || raw.message || String(error)).trim()
    throw new Error(
      `无法通过 docker exec 访问 E2E 数据库（container=${E2E_PSQL_CONTAINER}, db=${E2E_DB_NAME}, user=${E2E_PSQL_USER}）。` +
        'SQL 夹具（遗留数据策略行）需要可用的 Docker 与专用 Postgres 容器；可用 E2E_PSQL_CONTAINER/E2E_DB_NAME/E2E_PSQL_USER 覆盖。' +
        `原始错误：${detail}`,
    )
  }
}

/** 执行 SQL 并返回单值/多行未对齐文本（psql -At）。 */
export function sqlScalar(statement: string): string {
  return runPsql(statement)
}

export function sqlExec(statement: string): void {
  runPsql(statement)
}

export function sqlLiteral(value: string): string {
  return `'${value.replace(/'/g, "''")}'`
}

/**
 * 校验 SQL 夹具目标库与后端实际使用的库一致：管理员必须存在于该库，且策略表已完成迁移。
 * 一旦 E2E_DB_NAME 配错，立即给出明确错误，避免把遗留行写进别的库。
 */
export function assertSqlFixtureDatabase(adminUsername: string): void {
  const adminCount = Number(
    sqlScalar(`SELECT COUNT(*) FROM sys_user WHERE username = ${sqlLiteral(adminUsername)}`),
  )
  if (!Number.isFinite(adminCount) || adminCount < 1) {
    throw new Error(
      `E2E_DB_NAME=${E2E_DB_NAME} 中未找到管理员 ${adminUsername}：SQL 夹具目标库与后端实际使用的库不一致，` +
        '请将 E2E_DB_NAME 指向后端的数据源库（默认 commonbase_v1_e2e）。',
    )
  }
  const policyTableReady = sqlScalar(
    "SELECT to_regclass('public.data_permission_policy') IS NOT NULL",
  )
  if (policyTableReady !== 't') {
    throw new Error(
      `E2E_DB_NAME=${E2E_DB_NAME} 缺少 data_permission_policy 表：数据库未完成迁移或不是 E2E 专用库。`,
    )
  }
}

export interface LegacyPolicyFixtureInput {
  subjectId: string
  resourceId: string
  subjectType?: string
  resourceType?: string
  action?: string
  effect?: string
  enabled?: boolean
  createdBy?: string
}

/**
 * 直接插入一条“遗留只读行”（默认 ORG_NODE + DATASET + 非 UUID 资源 + PREVIEW）。
 * GA 后端的 API 校验会拒绝这些值，因此只用于验证前端对存量/历史数据的只读展示逻辑；
 * 清理时优先走管理员 API 删除，失败再按 id 直接 SQL 删除。
 */
export function insertLegacyDataPolicyFixture(input: LegacyPolicyFixtureInput): number {
  const subjectType = input.subjectType ?? 'ORG_NODE'
  const resourceType = input.resourceType ?? 'DATASET'
  const action = input.action ?? 'PREVIEW'
  const effect = input.effect ?? 'DENY'
  const enabled = input.enabled ?? true
  const createdBy = input.createdBy ?? 'e2e-fixture'
  const statement =
    'INSERT INTO data_permission_policy '
    + '(subject_type, subject_id, resource_type, resource_id, action, effect, mask_type, enabled, created_by, updated_by) '
    + `VALUES (${sqlLiteral(subjectType)}, ${sqlLiteral(input.subjectId)}, ${sqlLiteral(resourceType)}, `
    + `${sqlLiteral(input.resourceId)}, ${sqlLiteral(action)}, ${sqlLiteral(effect)}, NULL, `
    + `${enabled ? 'TRUE' : 'FALSE'}, ${sqlLiteral(createdBy)}, ${sqlLiteral(createdBy)}) RETURNING id`
  const raw = sqlScalar(statement)
  // 即使 psql 输出中夹带命令标签/提示，也只取纯数字结果行（RETURNING id）。
  const numericLine = raw
    .split(/\r?\n/)
    .map((line) => line.trim())
    .find((line) => /^\d+$/.test(line))
  const id = Number(numericLine ?? '')
  if (!Number.isInteger(id) || id <= 0) {
    throw new Error(`SQL 插入遗留数据策略行失败，未返回有效 ID：${raw}`)
  }
  return id
}

export function deleteDataPolicyFixtureRow(id: number): void {
  if (!Number.isInteger(id) || id <= 0) {
    return
  }
  sqlExec(`DELETE FROM data_permission_policy WHERE id = ${id}`)
}
