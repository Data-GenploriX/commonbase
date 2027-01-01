import { existsSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

import { defineConfig } from '@playwright/test'

/**
 * 真实浏览器 E2E（L4 / M4 / H8）。
 *
 * 运行前提（不由 Playwright 自动启动，避免误连/误改开发库）：
 * 1. 后端：最终 jar，dev profile，指向专用库（如 commonbase_v1_e2e），端口 18080；
 * 2. 前端：Vite dev server（容器内 5173 → 宿主 15173）。
 * 3. 浏览器：默认使用本机 Chrome/Edge（可用 E2E_CHROME_PATH 覆盖）；
 *    不下载 Playwright 自带浏览器。
 *
 * 默认账号为 application-dev.yml 的本地开发引导账号（admin / admin-dev-password），
 * 可用 E2E_ADMIN_USERNAME / E2E_ADMIN_PASSWORD 覆盖。
 */
const configDir = fileURLToPath(new URL('.', import.meta.url))
const artifactDir = process.env.E2E_ARTIFACT_DIR
  ? resolve(configDir, process.env.E2E_ARTIFACT_DIR)
  : join(configDir, 'e2e', 'artifacts')
const baseURL = (process.env.E2E_BASE_URL || 'http://127.0.0.1:15173').replace(/\/+$/, '')

// E2E 会创建/禁用测试用户、角色与数据策略：只允许本地环境运行，防止误操作共享库。
const isLoopback = /^https?:\/\/(127\.0\.0\.1|localhost|\[::1\])(:\d+)?(\/|$)/i.test(baseURL)
if (!isLoopback && process.env.E2E_ALLOW_NON_LOCAL !== '1') {
  throw new Error(
    `E2E 会创建并删除测试数据，仅允许本地地址运行（当前 E2E_BASE_URL=${baseURL}）。` +
      '如确需针对非本地环境，请显式设置 E2E_ALLOW_NON_LOCAL=1 并自行承担数据风险。',
  )
}

const browserCandidates = [
  process.env.E2E_CHROME_PATH,
  'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
  'C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe',
  'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
  'C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe',
].filter((candidate): candidate is string => typeof candidate === 'string' && candidate.length > 0)
const executablePath = browserCandidates.find((candidate) => existsSync(candidate))

export default defineConfig({
  testDir: './e2e',
  testMatch: '**/*.spec.ts',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  timeout: 90_000,
  expect: { timeout: 10_000 },
  reporter: [
    ['list'],
    ['json', { outputFile: join(artifactDir, 'playwright-report.json') }],
  ],
  outputDir: join(artifactDir, 'playwright-output'),
  use: {
    baseURL,
    headless: process.env.E2E_HEADED !== '1',
    viewport: { width: 1440, height: 900 },
    actionTimeout: 15_000,
    navigationTimeout: 30_000,
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
    video: 'off',
    launchOptions: executablePath ? { executablePath } : {},
  },
  projects: [{ name: 'system-chrome' }],
})
