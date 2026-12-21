import { afterEach, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { routeLocationKey } from 'vue-router'
import { orderApi } from '../src/api/order'
import { payApi } from '../src/api/pay'
import { ticketApi } from '../src/api/ticket'
import Orders from '../src/views/Orders.vue'
import Tickets from '../src/views/Tickets.vue'

enableAutoUnmount(afterEach)

function button(page, name) {
  const target = page.findAll('button').find(item => item.text() === name)
  expect(target, name).toBeDefined()
  return target
}

async function orders(order) {
  vi.spyOn(orderApi, 'listOrders').mockResolvedValue({ records: [order], total: 1 })
  const page = mount(Orders, {
    global: {
      provide: { [routeLocationKey]: { query: {} } },
      stubs: { RouterLink: RouterLinkStub }
    }
  })
  await flushPromises()
  return page
}

it('已支付但正在出票的订单展示中间状态，不能再次支付或取消', async () => {
  const page = await orders({ status: 3, statusDesc: '已支付，出票中', orderNumber: '8324' })
  expect(page.get('.order-card').text()).toContain('已支付，出票中')
  expect(page.text()).not.toContain('去支付')
  expect(page.text()).not.toContain('取消订单')
})

it('模拟回调等待期间防止重复支付，失败时允许重试', async () => {
  const callback = Promise.withResolvers()
  const payment = vi.spyOn(payApi, 'mockCallback').mockReturnValueOnce(callback.promise)
  vi.spyOn(orderApi, 'payOrder').mockResolvedValue({ outOrderNo: 'bill', amount: '680.00', channel: 'MOCK' })
  const page = await orders({ status: 1, orderNumber: '8324' })
  await button(page, '去支付').trigger('click')
  await flushPromises()
  const confirm = button(page, '模拟支付成功')
  await confirm.trigger('click')
  expect(confirm.element.disabled).toBe(true)
  await confirm.trigger('click')
  expect(payment).toHaveBeenCalledTimes(1)
  expect(payment).toHaveBeenCalledWith(expect.objectContaining({ amount: 680, outOrderNo: 'bill' }))
  callback.reject(new Error('支付服务不可用'))
  await flushPromises()
  expect(page.get('.modal-backdrop [role=alert]').text()).toContain('支付服务不可用')
  expect(confirm.element.disabled).toBe(false)
})

async function wallet(showTime) {
  vi.spyOn(ticketApi, 'listTickets').mockResolvedValue({
    records: [{ ticketCode: 'T01', status: 1, showTime: showTime.toISOString() }],
    total: 1
  })
  const page = mount(Tickets, { global: { stubs: { RouterLink: RouterLinkStub } } })
  await flushPromises()
  return page
}

it('退票试算失败或改签无票档时不能提交申请', async () => {
  vi.spyOn(ticketApi, 'refundQuote').mockRejectedValue(new Error('试算失败'))
  vi.spyOn(ticketApi, 'getChangeOptions').mockResolvedValue([])
  const page = await wallet(new Date(Date.now() + 86400000))
  await button(page, '申请退票').trigger('click')
  await flushPromises()
  expect(ticketApi.refundQuote).toHaveBeenCalledWith('T01')
  expect(button(page, '确认申请退票').element.disabled).toBe(true)
  await page.get('[aria-label="关闭退票"]').trigger('click')
  await button(page, '改签').trigger('click')
  await flushPromises()
  expect(ticketApi.getChangeOptions).toHaveBeenCalledWith('T01')
  expect(page.text()).toContain('暂无可改签的场次或票档')
  expect(button(page, '确认改签').element.disabled).toBe(true)
})

it('距开演不足两小时隐藏退改签入口', async () => {
  const page = await wallet(new Date(Date.now() + 3600000))
  const ticket = page.get('.ticket-card')
  expect(ticket.text()).toContain('停止办理退票与改签')
  expect(ticket.findAll('button').map(b => b.text())).not.toContain('改签')
  expect(ticket.text()).not.toContain('申请退票')
})
