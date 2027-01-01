import { fileURLToPath, URL } from 'node:url'

import { defineConfig } from 'vitest/config'

// 轻量单元测试：只使用 Vitest（node 环境），不引入 Playwright / 组件挂载库 / DOM 环境。
// H8 相关逻辑只依赖 localStorage / sessionStorage 与 window 的 storage 事件，
// 测试在 src/test/browserShim.ts 中提供真实语义的存储与事件替身。
// 注意：在 commonbase-dev-node 容器里 jsdom / happy-dom 模块加载约 104s / 48s，
// 会超过 Vitest worker 的启动上限（60s），因此这里显式使用 node 环境。
export default defineConfig({
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  test: {
    environment: 'node',
    include: ['src/**/*.test.ts'],
    restoreMocks: true,
    unstubGlobals: true,
  },
})
