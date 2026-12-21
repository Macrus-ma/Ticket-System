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
  // 第一次下单实际到达网关并成功，故意丢弃回包，校验重试能找回同一订单。
  const attempts = []
  let originalOrder
  await page.route('**/api/order/orders', async route => {
    if (route.request().method() !== 'POST') return route.continue()
    attempts.push(route.request().postDataJSON())
    if (attempts.length > 1) return route.continue()
    const response = await route.fetch()
    const result = await response.json()
    expect(result.code).toBe(0)
    originalOrder = result.data.orderNumber
    await route.abort('failed')
  })
  await page.getByRole('button', { name: '提交订单', exact: true }).click()

  const details = page.getByRole('dialog', { name: '订单详情' })
  await expect(details).toBeVisible()
  const order = new URL(page.url()).searchParams.get('created')
  expect(attempts).toHaveLength(2)
  expect(attempts[0].clientToken).toBeTruthy()
  expect(attempts[1]).toEqual(attempts[0])
  expect(order).toBe(originalOrder)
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
