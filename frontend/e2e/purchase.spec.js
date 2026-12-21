import { expect, test } from '@playwright/test'
import { writeFile } from 'node:fs/promises'

test('登录、选座、支付并在票夹中找到新票', async ({ page }) => {
  await page.goto('/login')
  await page.getByRole('tab', { name: '邮箱' }).click()
  await page.getByPlaceholder('请输入邮箱地址').fill(process.env.BROWSER_BUYER_EMAIL)
  await page.locator('#account-password').fill(process.env.BROWSER_BUYER_PASSWORD)
  await page.getByRole('button', { name: '登录', exact: true }).click()

  await page.locator('.program-card[href^="/programs/1001"]').click()
  await page.locator('.showtime-chip').first().click()
  await page.locator('.category-card').filter({ hasText: '看台票' }).click()
  await page.getByRole('button', { name: /^A-01，/ }).click()
  await page.locator('.buyer-card').filter({ hasText: 'Fixture 1' }).click()
  await page.getByRole('button', { name: '提交订单', exact: true }).click()

  const details = page.getByRole('dialog', { name: '订单详情' })
  await expect(details).toBeVisible()
  const order = new URL(page.url()).searchParams.get('created')
  expect(order).toMatch(/^\d{4,64}$/)
  await expect(details).toContainText(order)
  await details.getByRole('button', { name: '去支付' }).click()
  await page.getByRole('button', { name: '模拟支付成功' }).click()
  await expect(page.getByText(/Mock 支付回调已受理/)).toBeVisible()
  await details.getByRole('button', { name: '关闭订单详情' }).click()

  await page.getByRole('link', { name: '我的票夹' }).click()
  const ticket = page.locator('.ticket-card')
  // 支付完成与出票不在同一个事务中，允许票夹晚于回调可见。
  await expect(async () => {
    await page.getByRole('button', { name: '刷新票夹' }).click()
    await expect(ticket).toHaveCount(1, { timeout: 1000 })
  }).toPass({ timeout: 35_000, intervals: [500, 1000, 2000] })
  await expect(ticket).toContainText('可入场')
  await expect(ticket).toContainText('Test-01排-01座')
  const code = (await ticket.locator('.order-number').innerText()).replace(/^票码\s*/, '')
  expect(code).toMatch(/^[A-Z0-9]{16}$/)
  await writeFile(process.env.BROWSER_RECEIPT, JSON.stringify({ order, code }), { flag: 'wx' })
})
