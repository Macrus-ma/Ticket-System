import { defineConfig } from '@playwright/test'

// 禁止在未启动隔离环境时把购票请求发往开发网关。
if (!/^http:\/\/127\.0\.0\.1:\d+$/.test(process.env.TICKET_GATEWAY_URL || '') ||
    !process.env.BROWSER_BUYER_PASSWORD || !process.env.BROWSER_RECEIPT) {
  throw new Error('请通过 Maven -Pintegration verify -Dit.test=BrowserPurchaseIT 运行隔离购票测试')
}

const baseURL = 'http://localhost:5173'

export default defineConfig({
  testDir: './e2e',
  timeout: 90_000,
  expect: { timeout: 15_000 },
  workers: 1,
  forbidOnly: true,
  reporter: 'list',
  use: {
    baseURL,
    browserName: 'chromium',
    screenshot: 'only-on-failure'
  },
  webServer: {
    command: 'npm run dev -- --host localhost --strictPort',
    url: baseURL,
    env: { VITE_API_BASE_URL: '/api' },
    reuseExistingServer: false
  }
})
