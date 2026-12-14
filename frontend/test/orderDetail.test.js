import test from 'node:test'
import assert from 'node:assert/strict'
import { loadCreatedOrder } from '../src/api/orderDetail.js'

const pending = { orderNumber: '123', pending: true }

test('同步落单只查询一次详情', async () => {
  const detail = { orderNumber: '123', status: 1, pending: false }
  const api = { getOrder: async () => detail }
  assert.equal(await loadCreatedOrder(api, '123', new AbortController().signal), detail)
})

test('异步建单只轮询状态，确认成功后再读取一次详情', async () => {
  const calls = []
  const detail = { orderNumber: '123', status: 1, pending: false, items: [{}] }
  const api = {
    getOrder: async () => {
      calls.push('detail')
      return calls.length === 1 ? pending : detail
    },
    getStatus: async () => {
      calls.push('status')
      return calls.length === 2 ? pending : { ...pending, pending: false, status: 1 }
    }
  }
  assert.equal(await loadCreatedOrder(api, '123', new AbortController().signal), detail)
  assert.deepEqual(calls, ['detail', 'status', 'status', 'detail'])
})

test('建单失败停止轮询，保留业务失败原因', async () => {
  const failure = { ...pending, pending: false, failureCode: 40903, failureReason: '余票不足' }
  const api = { getOrder: async () => pending, getStatus: async () => failure }
  assert.equal(await loadCreatedOrder(api, '123', new AbortController().signal), failure)
})

test('关闭详情时取消后续轮询', async () => {
  const controller = new AbortController()
  const api = { getOrder: async () => pending }
  const result = loadCreatedOrder(api, '123', controller.signal)
  await Promise.resolve()
  controller.abort()
  await assert.rejects(result, { name: 'AbortError' })
})

test('无权查看的订单不会重试', async () => {
  let attempts = 0
  const error = Object.assign(new Error('无权查看'), { status: 200, code: 40300 })
  const api = {
    async getOrder() {
      attempts++
      throw error
    }
  }
  await assert.rejects(loadCreatedOrder(api, '123', new AbortController().signal), error)
  assert.equal(attempts, 1)
})
