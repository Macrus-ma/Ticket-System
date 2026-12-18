import test from 'node:test'
import assert from 'node:assert/strict'
import {
  ORDER_STATUS_OPTIONS,
  TICKET_STATUS_OPTIONS,
  orderStatusMeta,
  ticketStatusMeta
} from '../src/utils/format.js'

test('订单状态包含部分退款', () => {
  assert.ok(ORDER_STATUS_OPTIONS.some(option => option.value === 5))
  assert.ok(TICKET_STATUS_OPTIONS.some(option => option.value === 5))
  assert.equal(orderStatusMeta(5).label, '部分退款')
  assert.equal(orderStatusMeta(5).tone, 'warning')
})

test('电子票状态描述覆盖改签中与退款中', () => {
  assert.equal(ticketStatusMeta(3).label, '退款中')
  assert.equal(ticketStatusMeta(5).label, '改签处理中')
})
