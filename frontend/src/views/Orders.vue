<script setup>
import { Ticket, Tickets } from '@lucide/vue'
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { RouterLink, useRoute } from 'vue-router'
import { describeRequestError } from '../api/http'
import { orderApi } from '../api/order'
import { loadCreatedOrder } from '../api/orderDetail'
import { payApi } from '../api/pay'
import {
  ORDER_STATUS_OPTIONS,
  formatDateTime,
  formatMoney,
  orderStatusMeta
} from '../utils/format'

const route = useRoute()

const activeStatus = ref(null)
const orders = ref([])
const loading = ref(true)
const listError = ref('')
const errorMessage = ref('')
const noticeMessage = ref('')
const pageInfo = reactive({ page: 1, size: 10, total: 0 })

const detailOpen = ref(false)
const detailLoading = ref(false)
const detailError = ref('')
const selectedOrder = ref(null)
const detailOrderNumber = ref('')

const cancelTarget = ref(null)
const canceling = ref(false)

const payingOrderNumber = ref('')
const payDialog = ref(null)
const payError = ref('')
const mockPaying = ref(false)

const totalPages = computed(() => Math.max(1, Math.ceil(pageInfo.total / pageInfo.size)))
const hasPagination = computed(() => pageInfo.total > pageInfo.size)
const visiblePages = computed(() => {
  const total = totalPages.value
  const current = pageInfo.page
  const windowSize = 5
  let start = Math.max(1, current - Math.floor(windowSize / 2))
  const end = Math.min(total, start + windowSize - 1)
  start = Math.max(1, end - windowSize + 1)
  return Array.from({ length: end - start + 1 }, (_, index) => start + index)
})
const statusLabel = computed(() => ORDER_STATUS_OPTIONS.find(option => option.value === activeStatus.value)?.label)
let listRequest = 0
let detailRequest
let paymentPollTimer = null
let paymentPollRemaining = 0

onBeforeUnmount(() => {
  listRequest++
  detailRequest?.abort()
  stopPaymentReturnPolling()
})

onMounted(() => {
  loadOrders()
  if (route.query.paymentReturn) {
    startPaymentReturnPolling()
  }
  const created = typeof route.query.created === 'string' ? route.query.created : ''
  if (created) {
    noticeMessage.value = `下单请求 ${created} 已受理。`
    loadDetail(created, { retryForAsyncOrder: true })
  }
})

function stopPaymentReturnPolling() {
  if (paymentPollTimer) {
    clearTimeout(paymentPollTimer)
    paymentPollTimer = null
  }
  paymentPollRemaining = 0
}

/**
 * 支付宝同步跳回 /orders?paymentReturn=1 后，异步通知可能晚几秒才落库；
 * 这里短轮询 15 次（每 2 秒）刷新订单列表，约 30 秒后自动停止，不依赖用户手动刷新。
 */
function startPaymentReturnPolling() {
  stopPaymentReturnPolling()
  paymentPollRemaining = 15
  noticeMessage.value = '正在同步支付结果，订单状态会自动刷新。'
  const tick = async () => {
    paymentPollTimer = null
    await loadOrders()
    if (detailOpen.value && selectedOrder.value?.orderNumber) {
      await loadDetail(selectedOrder.value.orderNumber)
    }
    paymentPollRemaining -= 1
    if (paymentPollRemaining > 0) {
      paymentPollTimer = setTimeout(tick, 2000)
    }
  }
  paymentPollTimer = setTimeout(tick, 1000)
}

async function loadOrders() {
  const currentRequest = ++listRequest
  loading.value = true
  listError.value = ''
  try {
    const data = await orderApi.listOrders({
      status: activeStatus.value === null ? undefined : activeStatus.value,
      page: pageInfo.page,
      size: pageInfo.size
    })
    if (currentRequest !== listRequest) return
    orders.value = Array.isArray(data?.records) ? data.records : []
    pageInfo.total = Number(data?.total) || 0
    pageInfo.page = Number(data?.page) || pageInfo.page
  } catch (error) {
    if (currentRequest !== listRequest) return
    orders.value = []
    pageInfo.total = 0
    listError.value = describeRequestError(error, '暂时无法读取订单，请稍后重试。')
  } finally {
    if (currentRequest === listRequest) loading.value = false
  }
}

function switchStatus(status) {
  if (activeStatus.value === status) {
    return
  }
  activeStatus.value = status
  pageInfo.page = 1
  loadOrders()
}

function goToPage(page) {
  if (page < 1 || page > totalPages.value || page === pageInfo.page || loading.value) {
    return
  }
  pageInfo.page = page
  loadOrders()
}

async function loadDetail(orderNumber, options = {}) {
  detailRequest?.abort()
  detailRequest = new AbortController()
  const { signal } = detailRequest
  detailOpen.value = true
  detailLoading.value = true
  detailError.value = ''
  selectedOrder.value = null
  detailOrderNumber.value = orderNumber

  try {
    const detail = options.retryForAsyncOrder
      ? await loadCreatedOrder(orderApi, orderNumber, signal)
      : await orderApi.getOrder(orderNumber, signal)
    if (signal.aborted) return
    selectedOrder.value = detail
    if (options.retryForAsyncOrder && !detail.pending) {
      noticeMessage.value = ''
      if (!detail.failureCode && !detail.failureReason) loadOrders()
    }
  } catch (error) {
    if (!signal.aborted) {
      detailError.value = describeRequestError(error, '订单详情加载失败，请稍后重试。')
    }
  } finally {
    if (!signal.aborted) detailLoading.value = false
  }
}

function closeDetail() {
  detailRequest?.abort()
  detailOpen.value = false
  selectedOrder.value = null
  detailError.value = ''
  detailOrderNumber.value = ''
}

function openCancel(order) {
  cancelTarget.value = order
}

async function confirmCancel() {
  if (!cancelTarget.value || canceling.value) {
    return
  }
  canceling.value = true
  errorMessage.value = ''
  const orderNumber = cancelTarget.value.orderNumber
  try {
    await orderApi.cancelOrder(orderNumber)
    cancelTarget.value = null
    noticeMessage.value = '订单已取消，系统正在释放库存与座位。'
    await loadOrders()
    if (detailOpen.value && selectedOrder.value?.orderNumber === orderNumber) {
      await loadDetail(orderNumber)
    }
  } catch (error) {
    errorMessage.value = describeRequestError(error, '取消订单失败，请刷新后重试。')
  } finally {
    canceling.value = false
  }
}

async function startPay(order) {
  if (payingOrderNumber.value) {
    return
  }
  payingOrderNumber.value = order.orderNumber
  payError.value = ''
  errorMessage.value = ''
  try {
    const payInfo = await orderApi.payOrder(order.orderNumber)
    const info = payInfo || {}
    const mode = isMockPayment(info) ? 'mock' : 'external'
    payDialog.value = {
      order,
      mode,
      info: {
        ...info,
        amount: Number(info.amount ?? order.totalAmount ?? 0)
      }
    }
  } catch (error) {
    errorMessage.value = describeRequestError(error, '创建支付单失败，请稍后重试。')
  } finally {
    payingOrderNumber.value = ''
  }
}

function isMockPayment(info) {
  const channel = String(info?.channel || '').toUpperCase()
  const payUrl = String(info?.payUrl || '')
  return channel === 'MOCK' || /mock/i.test(payUrl)
}

function closePayDialog() {
  if (mockPaying.value) {
    return
  }
  payDialog.value = null
  payError.value = ''
}

async function confirmMockPayment() {
  if (!payDialog.value || mockPaying.value) {
    return
  }
  const { info, order } = payDialog.value
  if (!info.outOrderNo) {
    payError.value = '支付单缺少 outOrderNo，无法触发 Mock 回调，请查看支付服务日志。'
    return
  }

  mockPaying.value = true
  payError.value = ''
  try {
    await payApi.mockCallback({
      outOrderNo: info.outOrderNo,
      tradeNumber: `MOCK-${Date.now()}`,
      amount: Number(info.amount || order.totalAmount || 0)
    })
    payDialog.value = null
    noticeMessage.value = 'Mock 支付回调已受理，订单状态以服务端为准。'
    await loadOrders()
    if (detailOpen.value && selectedOrder.value?.orderNumber === order.orderNumber) {
      await loadDetail(order.orderNumber)
    }
  } catch (error) {
    payError.value = describeRequestError(
      error,
      'Mock 支付回调失败，请确认支付服务已启动后重试。'
    )
  } finally {
    mockPaying.value = false
  }
}

function orderStatusDescription(order) {
  if (order.failureReason) {
    return order.failureReason
  }
  if (order.failureCode) {
    return `下单失败（${order.failureCode}）`
  }
  if (order.pending) {
    return '正在处理下单请求'
  }
  return order.statusDesc || orderStatusMeta(order.status).label
}

function openExternalPayUrl() {
  const payUrl = payDialog.value?.info?.payUrl
  if (payUrl) {
    window.open(payUrl, '_blank', 'noopener,noreferrer')
  }
}
</script>

<template>
  <section class="page-shell">
    <div class="page-hero">
      <div>
        <h1><Tickets :size="30" />我的订单</h1>
        <p class="page-lead">查看购票记录，或处理待支付订单。</p>
      </div>
    </div>

    <div v-if="noticeMessage" class="alert alert-success" role="status">
      <span class="alert-mark">✓</span>
      <span>{{ noticeMessage }}</span>
      <button type="button" class="alert-close" aria-label="关闭提示" @click="noticeMessage = ''">×</button>
    </div>
    <div v-if="errorMessage" class="alert alert-error" role="alert">
      <span class="alert-mark">!</span>
      <span>{{ errorMessage }}</span>
      <button type="button" class="alert-close" aria-label="关闭提示" @click="errorMessage = ''">×</button>
    </div>

    <div class="status-tabs" role="group" aria-label="订单状态筛选">
      <button
        v-for="option in ORDER_STATUS_OPTIONS"
        :key="String(option.value)"
        type="button"
        class="status-tab"
        :class="{ active: activeStatus === option.value }"
        :aria-pressed="activeStatus === option.value"
        @click="switchStatus(option.value)"
      >
        {{ option.label }}
      </button>
    </div>

    <div v-if="!loading && !listError" class="order-results" role="status">
      共 {{ pageInfo.total }} 笔订单
    </div>

    <div v-if="loading" class="order-list" aria-busy="true">
      <div v-for="index in 3" :key="index" class="order-card skeleton-order">
        <div class="skeleton skeleton-line skeleton-line-short"></div>
        <div class="skeleton skeleton-line"></div>
        <div class="skeleton skeleton-line skeleton-line-medium"></div>
      </div>
    </div>

    <div v-else-if="listError" class="state-block state-block-error" role="alert">
      <h2>订单加载失败</h2>
      <p>{{ listError }}</p>
      <button type="button" class="btn btn-primary" @click="loadOrders">重试</button>
    </div>

    <div v-else-if="orders.length === 0" class="state-block">
      <template v-if="activeStatus !== null">
        <h2>暂无{{ statusLabel }}订单</h2>
        <button type="button" class="btn btn-ghost" @click="switchStatus(null)">查看全部订单</button>
      </template>
      <template v-else>
        <Ticket class="empty-icon" :size="44" /><h2>你还没有订单</h2>
        <RouterLink class="btn btn-primary" to="/programs">浏览演出</RouterLink>
      </template>
    </div>

    <div v-else class="order-list">
      <article v-for="order in orders" :key="order.orderNumber" class="order-card">
        <div class="order-card-head">
          <div class="order-heading">
            <p class="order-number">订单号 {{ order.orderNumber }}</p>
            <h2>{{ order.programTitle || '演出订单' }}</h2>
            <p class="order-subline">
              {{ formatDateTime(order.showTime) }}
              <span class="dot-sep">·</span>
              {{ order.venueName || '场馆待定' }}
            </p>
          </div>
          <span class="status-pill" :class="`tone-${orderStatusMeta(order.status).tone}`">
            {{ orderStatusDescription(order) }}
          </span>
        </div>

        <div class="order-card-body">
          <div class="order-fact">
            <span>下单时间</span>
            <strong>{{ formatDateTime(order.createTime) }}</strong>
          </div>
          <div class="order-fact">
            <span>票档 / 数量</span>
            <strong>
              {{ order.items?.[0]?.categoryName || '—' }}
              <template v-if="order.items?.[0]">× {{ order.items[0].quantity }}</template>
            </strong>
          </div>
          <div class="order-fact">
            <span>实付 / 应付</span>
            <strong class="order-amount">{{ formatMoney(order.totalAmount) }}</strong>
          </div>
          <div v-if="order.pending" class="order-fact">
            <span>同步状态</span>
            <strong class="text-warning">订单正在异步落库</strong>
          </div>
        </div>

        <div class="order-card-actions">
          <button type="button" class="btn btn-ghost btn-sm" @click="loadDetail(order.orderNumber)">
            查看详情
          </button>
          <button
            v-if="Number(order.status) === 1"
            type="button"
            class="btn btn-primary btn-sm"
            :disabled="payingOrderNumber === order.orderNumber"
            @click="startPay(order)"
          >
            {{ payingOrderNumber === order.orderNumber ? '创建支付中…' : '去支付' }}
          </button>
          <button
            v-if="Number(order.status) === 1"
            type="button"
            class="btn btn-danger-ghost btn-sm"
            @click="openCancel(order)"
          >
            取消订单
          </button>
        </div>
      </article>
    </div>

    <nav v-if="hasPagination" class="pagination" aria-label="订单分页">
      <button
        type="button"
        class="page-button"
        :disabled="pageInfo.page <= 1 || loading"
        @click="goToPage(pageInfo.page - 1)"
      >
        上一页
      </button>
      <button
        v-for="page in visiblePages"
        :key="page"
        type="button"
        class="page-button"
        :class="{ active: page === pageInfo.page }"
        :aria-current="page === pageInfo.page ? 'page' : undefined"
        :disabled="loading"
        @click="goToPage(page)"
      >
        {{ page }}
      </button>
      <button
        type="button"
        class="page-button"
        :disabled="pageInfo.page >= totalPages || loading"
        @click="goToPage(pageInfo.page + 1)"
      >
        下一页
      </button>
    </nav>

    <div v-if="detailOpen" class="modal-backdrop" @click.self="closeDetail">
      <div class="modal" role="dialog" aria-modal="true" aria-labelledby="order-detail-title">
        <div class="modal-head">
          <div>
            <h2 id="order-detail-title">订单详情</h2>
          </div>
          <button type="button" class="icon-button" aria-label="关闭订单详情" @click="closeDetail">×</button>
        </div>

        <div v-if="detailLoading" class="modal-loading" aria-busy="true">
          <span class="spinner"></span>
          正在读取订单…
        </div>
        <div v-else-if="detailError" class="alert alert-error" role="alert">
          <span class="alert-mark">!</span>
          <span>{{ detailError }}</span>
          <button type="button" class="text-action" @click="loadDetail(detailOrderNumber)">重试</button>
        </div>

        <template v-else-if="selectedOrder">
          <div class="detail-summary">
            <div>
              <p class="muted-text">订单号</p>
              <strong>{{ selectedOrder.orderNumber }}</strong>
            </div>
            <span class="status-pill" :class="`tone-${orderStatusMeta(selectedOrder.status).tone}`">
              {{ orderStatusDescription(selectedOrder) }}
            </span>
          </div>

          <div v-if="selectedOrder.pending" class="modal-actions">
            <button type="button" class="btn btn-ghost" @click="loadDetail(detailOrderNumber, { retryForAsyncOrder: true })">
              刷新订单状态
            </button>
          </div>
        </template>
        <template v-if="selectedOrder?.status != null">
          <h3 class="modal-section-title">{{ selectedOrder.programTitle }}</h3>
          <div class="detail-meta-grid detail-meta-grid-tight">
            <div class="detail-meta-item">
              <span class="detail-meta-label">开演时间</span>
              <strong>{{ formatDateTime(selectedOrder.showTime) }}</strong>
            </div>
            <div class="detail-meta-item">
              <span class="detail-meta-label">场馆</span>
              <strong>{{ selectedOrder.venueName || '—' }}</strong>
            </div>
            <div class="detail-meta-item">
              <span class="detail-meta-label">下单时间</span>
              <strong>{{ formatDateTime(selectedOrder.createTime) }}</strong>
            </div>
            <div class="detail-meta-item">
              <span class="detail-meta-label">支付时间</span>
              <strong>{{ formatDateTime(selectedOrder.payTime) }}</strong>
            </div>
            <div class="detail-meta-item">
              <span class="detail-meta-label">取消时间</span>
              <strong>{{ formatDateTime(selectedOrder.cancelTime) }}</strong>
            </div>
            <div class="detail-meta-item">
              <span class="detail-meta-label">订单金额</span>
              <strong>{{ formatMoney(selectedOrder.totalAmount) }}</strong>
            </div>
            <div v-if="Number(selectedOrder.refundedAmount) > 0 || Number(selectedOrder.refundedTicketCount) > 0" class="detail-meta-item">
              <span class="detail-meta-label">累计退款 / 票数</span>
              <strong>{{ formatMoney(selectedOrder.refundedAmount) }} / {{ selectedOrder.refundedTicketCount || 0 }} 张</strong>
            </div>
          </div>

          <h3 class="modal-section-title">票品明细</h3>
          <div class="mini-table-wrap">
            <table class="mini-table">
              <thead>
                <tr>
                  <th>票档</th>
                  <th>单价</th>
                  <th>数量</th>
                  <th>小计</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="(item, index) in selectedOrder.items || []" :key="index">
                  <td>{{ item.categoryName }}</td>
                  <td>{{ formatMoney(item.price) }}</td>
                  <td>{{ item.quantity }}</td>
                  <td>{{ formatMoney(Number(item.price) * Number(item.quantity)) }}</td>
                </tr>
                <tr v-if="!selectedOrder.items?.length">
                  <td colspan="4" class="table-empty">暂无票品明细</td>
                </tr>
              </tbody>
            </table>
          </div>

          <h3 class="modal-section-title">购票人 / 座位</h3>
          <ul class="ticket-list">
            <li v-for="(ticket, index) in selectedOrder.tickets || []" :key="ticket.ticketUserId || index">
              <span class="buyer-avatar" aria-hidden="true">{{ ticket.name?.slice(0, 1) || '人' }}</span>
              <span class="ticket-person">
                <strong>{{ ticket.name }}</strong>
                <small>{{ ticket.idNumber || '证件已脱敏' }}</small>
              </span>
              <span class="ticket-seat">{{ ticket.seatInfo || '座位待确认' }}</span>
            </li>
            <li v-if="!selectedOrder.tickets?.length" class="table-empty">暂无购票人快照</li>
          </ul>

          <div v-if="Number(selectedOrder.status) === 1" class="modal-actions">
            <button
              type="button"
              class="btn btn-primary"
              :disabled="payingOrderNumber === selectedOrder.orderNumber"
              @click="startPay(selectedOrder)"
            >
              {{ payingOrderNumber === selectedOrder.orderNumber ? '创建支付中…' : '去支付' }}
            </button>
            <button type="button" class="btn btn-danger-ghost" @click="openCancel(selectedOrder)">
              取消订单
            </button>
          </div>
        </template>
      </div>
    </div>

    <div v-if="cancelTarget" class="modal-backdrop" @click.self="cancelTarget = null">
      <div class="modal modal-small" role="dialog" aria-modal="true" aria-labelledby="cancel-title">
        <div class="modal-head">
          <div>
            <h2 id="cancel-title">确认取消订单？</h2>
          </div>
          <button type="button" class="icon-button" aria-label="关闭" @click="cancelTarget = null">×</button>
        </div>
        <p class="modal-text">
          取消后已锁定的库存和座位会被释放，订单状态将变为「已取消」，此操作不可撤销。
        </p>
        <p class="modal-order-number">订单号：{{ cancelTarget.orderNumber }}</p>
        <div class="modal-actions">
          <button type="button" class="btn btn-danger" :disabled="canceling" @click="confirmCancel">
            {{ canceling ? '取消中…' : '确认取消订单' }}
          </button>
          <button type="button" class="btn btn-ghost" :disabled="canceling" @click="cancelTarget = null">
            再想想
          </button>
        </div>
      </div>
    </div>

    <div v-if="payDialog" class="modal-backdrop" @click.self="closePayDialog">
      <div class="modal modal-pay" role="dialog" aria-modal="true" aria-labelledby="pay-title">
        <div class="modal-head">
          <div>
            <h2 id="pay-title">{{ payDialog.mode === 'mock' ? 'Mock 支付确认' : '支付单已创建' }}</h2>
          </div>
          <button type="button" class="icon-button" aria-label="关闭支付窗口" @click="closePayDialog">×</button>
        </div>

        <div v-if="payDialog.mode === 'mock'" class="alert alert-info" role="status">
          <span class="alert-mark">i</span>
          <span>当前为 Mock 支付渠道，用于本地演示。确认后将直接调用模拟回调并完成支付。</span>
        </div>
        <div v-else class="alert alert-info" role="status">
          <span class="alert-mark">i</span>
          <span>支付单已创建，请在新窗口完成支付。若未返回支付地址，请查看支付服务配置。</span>
        </div>

        <div class="pay-facts">
          <div class="summary-row">
            <span>订单号</span>
            <strong>{{ payDialog.order.orderNumber }}</strong>
          </div>
          <div class="summary-row">
            <span>支付单号</span>
            <strong>{{ payDialog.info.outOrderNo || '—' }}</strong>
          </div>
          <div class="summary-row">
            <span>支付渠道</span>
            <strong>{{ payDialog.info.channel || '未知' }}</strong>
          </div>
          <div class="summary-row">
            <span>支付金额</span>
            <strong class="order-amount">{{ formatMoney(payDialog.info.amount) }}</strong>
          </div>
          <div v-if="payDialog.info.payUrl" class="summary-row summary-row-wrap">
            <span>支付地址</span>
            <a :href="payDialog.info.payUrl" target="_blank" rel="noopener noreferrer">
              {{ payDialog.info.payUrl }}
            </a>
          </div>
        </div>

        <div v-if="payError" class="alert alert-error" role="alert">
          <span class="alert-mark">!</span>
          <span>{{ payError }}</span>
        </div>

        <div class="modal-actions">
          <template v-if="payDialog.mode === 'mock'">
            <button type="button" class="btn btn-primary" :disabled="mockPaying" @click="confirmMockPayment">
              <span v-if="mockPaying" class="spinner spinner-small" aria-hidden="true"></span>
              {{ mockPaying ? '回调处理中…' : '模拟支付成功' }}
            </button>
          </template>
          <template v-else-if="payDialog.info.payUrl">
            <button type="button" class="btn btn-primary" @click="openExternalPayUrl">新窗口打开收银台</button>
          </template>
          <button type="button" class="btn btn-ghost" :disabled="mockPaying" @click="closePayDialog">关闭</button>
        </div>
      </div>
    </div>
  </section>
</template>
