<script setup>
import { CalendarDays, Check, MapPin, Ticket, TicketCheck, X } from '@lucide/vue'
import '../assets/booking.css'
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { describeRequestError } from '../api/http'
import { programApi } from '../api/program'
import { ticketApi } from '../api/ticket'
import {
  TICKET_STATUS_OPTIONS,
  formatDateTime,
  formatMoney,
  ticketStatusMeta
} from '../utils/format'

const activeStatus = ref(null)
const tickets = ref([])
const loading = ref(true)
const listError = ref('')
const noticeMessage = ref('')
const errorMessage = ref('')
const pageInfo = reactive({ page: 1, size: 10, total: 0 })

const qrTicket = ref(null)
const qrLoading = ref(false)
const qrError = ref('')
const qrImage = ref('')

const refundOpen = ref(false)
const refundTicket = ref(null)
const refundQuote = ref(null)
const refundQuoteLoading = ref(false)
const refundQuoteError = ref('')
const refundSubmitting = ref(false)
const refundError = ref('')
const refundResult = ref(null)

const changeOpen = ref(false)
const changeTicket = ref(null)
const changeOptions = ref([])
const changeOptionsLoading = ref(false)
const changeOptionsError = ref('')
const selectedChangeOptionId = ref('')
const changeSeatMap = ref(null)
const changeSeatLoading = ref(false)
const changeSeatError = ref('')
const changeSelectedSeatNo = ref('')
const changeSubmitting = ref(false)
const changeError = ref('')
const changeResult = ref(null)

let listRequest = 0
let pollTimer
let changeSeatRequest = 0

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
const statusLabel = computed(
  () => TICKET_STATUS_OPTIONS.find(option => option.value === activeStatus.value)?.label
)
const qrImageSrc = computed(() => {
  if (!qrImage.value) return ''
  return qrImage.value.startsWith('data:')
    ? qrImage.value
    : `data:image/png;base64,${qrImage.value}`
})
const selectedChangeOption = computed(
  () =>
    changeOptions.value.find(
      option => String(option.showTimeId) === String(selectedChangeOptionId.value)
    ) || null
)
const changeSeatRows = computed(() => {
  const seats = Array.isArray(changeSeatMap.value?.seats) ? changeSeatMap.value.seats : []
  const rowCount = Math.max(
    Number(changeSeatMap.value?.rows) || 0,
    ...seats.map(seat => Number(seat.rowNo) || 0),
    0
  )
  const columnCount = Math.max(
    Number(changeSeatMap.value?.seatsPerRow) || 0,
    ...seats.map(seat => Number(seat.colNo) || 0),
    0
  )
  if (!rowCount || !columnCount) {
    return []
  }
  const seatIndex = new Map(
    seats.map(seat => [`${Number(seat.rowNo)}-${Number(seat.colNo)}`, seat])
  )
  return Array.from({ length: rowCount }, (_, rowIndex) => {
    const rowNo = rowIndex + 1
    return {
      rowNo,
      cells: Array.from({ length: columnCount }, (_, colIndex) => {
        return seatIndex.get(`${rowNo}-${colIndex + 1}`) || null
      })
    }
  })
})
const changeSeatStyle = computed(() => ({
  '--seat-columns': String(
    Math.max(1, Number(changeSeatMap.value?.seatsPerRow) || changeSeatRows.value[0]?.cells.length || 1)
  )
}))

onMounted(loadTickets)

onBeforeUnmount(() => {
  listRequest++
  clearTimeout(pollTimer)
})

async function loadTickets() {
  const currentRequest = ++listRequest
  loading.value = true
  listError.value = ''
  try {
    const data = await ticketApi.listTickets({
      status: activeStatus.value === null ? undefined : activeStatus.value,
      page: pageInfo.page,
      size: pageInfo.size
    })
    if (currentRequest !== listRequest) return
    tickets.value = Array.isArray(data?.records) ? data.records : []
    pageInfo.total = Number(data?.total) || 0
    pageInfo.page = Number(data?.page) || pageInfo.page
    schedulePolling()
  } catch (error) {
    if (currentRequest !== listRequest) return
    tickets.value = []
    pageInfo.total = 0
    listError.value = describeRequestError(error, '暂时无法读取电子票，请稍后重试。')
  } finally {
    if (currentRequest === listRequest) loading.value = false
  }
}

function schedulePolling() {
  clearTimeout(pollTimer)
  if (tickets.value.some(ticket => [3, 5].includes(Number(ticket.status)))) {
    pollTimer = setTimeout(() => {
      if (!loading.value) {
        loadTickets()
      } else {
        schedulePolling()
      }
    }, 5000)
  }
}

function switchStatus(status) {
  if (activeStatus.value === status) return
  activeStatus.value = status
  pageInfo.page = 1
  loadTickets()
}

function goToPage(page) {
  if (page < 1 || page > totalPages.value || page === pageInfo.page || loading.value) return
  pageInfo.page = page
  loadTickets()
}

function isBeforeDeadline(ticket) {
  const showTime = new Date(String(ticket?.showTime || '').replace(' ', 'T')).getTime()
  return Number.isFinite(showTime) && showTime - Date.now() > 2 * 60 * 60 * 1000
}

function canRefund(ticket) {
  return Number(ticket.status) === 1 && isBeforeDeadline(ticket)
}

function canChange(ticket) {
  return (
    Number(ticket.status) === 1 &&
    Number(ticket.changeCount || 0) < 1 &&
    isBeforeDeadline(ticket)
  )
}

function formatFeeRate(rate) {
  const number = Number(rate)
  if (!Number.isFinite(number)) return '—'
  return `${(number * 100).toFixed(number === 0 ? 0 : 0)}%`
}

async function openQr(ticket) {
  qrTicket.value = ticket
  qrLoading.value = true
  qrError.value = ''
  qrImage.value = ''
  try {
    const data = await ticketApi.getQrCode(ticket.ticketCode)
    if (!qrTicket.value) return
    qrImage.value = data?.imageBase64 || ''
    if (!qrImage.value) {
      qrError.value = '二维码内容为空，请稍后重试。'
    }
  } catch (error) {
    if (qrTicket.value) {
      qrError.value = describeRequestError(error, '入场二维码加载失败，请稍后重试。')
    }
  } finally {
    if (qrTicket.value) qrLoading.value = false
  }
}

function closeQr() {
  qrTicket.value = null
  qrError.value = ''
  qrImage.value = ''
}

async function openRefund(ticket) {
  refundOpen.value = true
  refundTicket.value = ticket
  refundQuote.value = null
  refundQuoteError.value = ''
  refundError.value = ''
  refundResult.value = null
  refundQuoteLoading.value = true
  try {
    refundQuote.value = await ticketApi.refundQuote(ticket.ticketCode)
  } catch (error) {
    refundQuoteError.value = describeRequestError(error, '无法读取当前退票手续费，请稍后重试。')
  } finally {
    refundQuoteLoading.value = false
  }
}

function closeRefund() {
  if (refundSubmitting.value) return
  refundOpen.value = false
  refundTicket.value = null
  refundQuote.value = null
  refundQuoteError.value = ''
  refundError.value = ''
  refundResult.value = null
}

async function confirmRefund() {
  if (!refundTicket.value || refundSubmitting.value || refundResult.value) return
  refundSubmitting.value = true
  refundError.value = ''
  try {
    const result = await ticketApi.refundTicket(refundTicket.value.ticketCode)
    refundResult.value = result
    noticeMessage.value =
      Number(result?.status) === 2
        ? '退票成功，退款金额将按支付渠道原路退回。'
        : '退票申请已提交，系统正在处理中。'
    await loadTickets()
  } catch (error) {
    refundError.value = describeRequestError(error, '退票申请失败，请稍后重试。')
  } finally {
    refundSubmitting.value = false
  }
}

async function openChange(ticket) {
  changeOpen.value = true
  changeTicket.value = ticket
  changeOptions.value = []
  changeOptionsError.value = ''
  changeOptionsLoading.value = true
  selectedChangeOptionId.value = ''
  changeSeatMap.value = null
  changeSeatError.value = ''
  changeSelectedSeatNo.value = ''
  changeError.value = ''
  changeResult.value = null
  try {
    const options = await ticketApi.getChangeOptions(ticket.ticketCode)
    changeOptions.value = Array.isArray(options) ? options : []
  } catch (error) {
    changeOptionsError.value = describeRequestError(error, '可改签场次加载失败，请稍后重试。')
  } finally {
    changeOptionsLoading.value = false
  }
}

function closeChange() {
  if (changeSubmitting.value) return
  changeOpen.value = false
  changeTicket.value = null
  changeOptions.value = []
  changeOptionsError.value = ''
  selectedChangeOptionId.value = ''
  changeSeatMap.value = null
  changeSeatError.value = ''
  changeSelectedSeatNo.value = ''
  changeError.value = ''
  changeResult.value = null
  ++changeSeatRequest
}

async function chooseChangeOption(option) {
  selectedChangeOptionId.value = option.showTimeId
  changeSelectedSeatNo.value = ''
  changeSeatMap.value = null
  changeSeatError.value = ''
  changeSeatLoading.value = false
  ++changeSeatRequest
  if (!changeTicket.value?.seatNo) {
    return
  }
  const request = ++changeSeatRequest
  changeSeatLoading.value = true
  try {
    const data = await programApi.getSeatMap(
      changeTicket.value.programId,
      option.categoryId,
      option.showTimeId
    )
    if (request !== changeSeatRequest) return
    changeSeatMap.value = data
    if (!Array.isArray(data?.seats) || data.seats.length === 0) {
      changeSeatError.value = '目标票档暂未开放可视化座位，无法选择改签座位。'
    }
  } catch (error) {
    if (request === changeSeatRequest) {
      changeSeatError.value = describeRequestError(error, '目标场次座位图加载失败，请重试。')
    }
  } finally {
    if (request === changeSeatRequest) {
      changeSeatLoading.value = false
    }
  }
}

function seatStatusClass(seat) {
  const status = Number(seat.status)
  if (status === 2) return 'seat-sold'
  if (status === 1) return 'seat-locked'
  return 'seat-free'
}

function isChangeSeatSelected(seat) {
  return changeSelectedSeatNo.value === seat.seatNo
}

function toggleChangeSeat(seat) {
  if (Number(seat.status) !== 0) return
  changeSelectedSeatNo.value = changeSelectedSeatNo.value === seat.seatNo ? '' : seat.seatNo
}

async function submitChange() {
  if (!changeTicket.value || changeSubmitting.value || changeResult.value) return
  const option = selectedChangeOption.value
  if (!option) {
    changeError.value = '请选择目标场次。'
    return
  }
  if (changeTicket.value.seatNo && !changeSelectedSeatNo.value) {
    changeError.value = '请为目标场次选择一个座位。'
    return
  }
  changeSubmitting.value = true
  changeError.value = ''
  try {
    const payload = { toShowTimeId: option.showTimeId }
    if (changeTicket.value.seatNo) {
      payload.toSeatNos = [changeSelectedSeatNo.value]
    }
    const result = await ticketApi.changeTicket(changeTicket.value.ticketCode, payload)
    changeResult.value = result
    noticeMessage.value =
      Number(result?.status) === 2 ? '改签成功，电子票已更新到新场次。' : '改签申请已提交，系统正在处理中。'
    await loadTickets()
  } catch (error) {
    changeError.value = describeRequestError(error, '改签失败，请稍后重试或选择其他场次。')
  } finally {
    changeSubmitting.value = false
  }
}
</script>

<template>
  <section class="page-shell ticket-page">
    <div class="page-hero">
      <div>
        <h1><Ticket :size="30" />我的票夹</h1>
        <p class="page-lead">查看电子票、入场二维码，办理按票退票与同价改签。</p>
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

    <div class="status-tabs" role="group" aria-label="电子票状态筛选">
      <button
        v-for="option in TICKET_STATUS_OPTIONS"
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

    <div class="ticket-toolbar">
      <span v-if="!loading && !listError" role="status">共 {{ pageInfo.total }} 张电子票</span>
      <button type="button" class="btn btn-ghost btn-sm" :disabled="loading" @click="loadTickets">刷新票夹</button>
    </div>

    <div v-if="loading" class="order-list" aria-busy="true">
      <div v-for="index in 3" :key="index" class="order-card skeleton-order">
        <div class="skeleton skeleton-line skeleton-line-short"></div>
        <div class="skeleton skeleton-line"></div>
        <div class="skeleton skeleton-line skeleton-line-medium"></div>
      </div>
    </div>

    <div v-else-if="listError" class="state-block state-block-error" role="alert">
      <h2>电子票加载失败</h2>
      <p>{{ listError }}</p>
      <button type="button" class="btn btn-primary" @click="loadTickets">重试</button>
    </div>

    <div v-else-if="tickets.length === 0" class="state-block">
      <template v-if="activeStatus !== null">
        <h2>暂无{{ statusLabel }}电子票</h2>
        <button type="button" class="btn btn-ghost" @click="switchStatus(null)">查看全部电子票</button>
      </template>
      <template v-else>
        <Ticket class="empty-icon" :size="44" /><h2>你还没有电子票</h2>
        <p>支付成功后电子票会自动出现在这里。</p>
        <RouterLink class="btn btn-primary" to="/programs">浏览演出</RouterLink>
      </template>
    </div>

    <div v-else class="order-list">
      <article v-for="ticket in tickets" :key="ticket.ticketCode" class="order-card ticket-card">
        <div class="order-card-head">
          <div class="order-heading">
            <p class="order-number">票码 {{ ticket.ticketCode }}</p>
            <h2>{{ ticket.programTitle || '演出电子票' }}</h2>
            <p class="order-subline">
              <CalendarDays :size="15" /> {{ formatDateTime(ticket.showTime) }}
              <span class="dot-sep">·</span>
              <MapPin :size="15" /> {{ ticket.venueName || '场馆待定' }}
            </p>
          </div>
          <span class="status-pill" :class="`tone-${ticketStatusMeta(ticket.status).tone}`">
            {{ ticket.statusDescription || ticketStatusMeta(ticket.status).label }}
          </span>
        </div>

        <div class="order-card-body ticket-facts">
          <div class="order-fact">
            <span>票档 / 座位</span>
            <strong>{{ ticket.categoryName || '—' }} · {{ ticket.seatInfo || '未指定座位' }}</strong>
          </div>
          <div class="order-fact">
            <span>观演人</span>
            <strong>{{ ticket.holderName || '—' }}</strong>
          </div>
          <div class="order-fact">
            <span>票价</span>
            <strong class="order-amount">{{ formatMoney(ticket.price) }}</strong>
          </div>
          <div v-if="Number(ticket.changeCount) > 0" class="order-fact">
            <span>改签</span>
            <strong>已改签 {{ ticket.changeCount }} 次</strong>
          </div>
          <div v-if="[3, 5].includes(Number(ticket.status))" class="order-fact">
            <span>处理状态</span>
            <strong class="text-warning">处理中，页面会自动刷新</strong>
          </div>
        </div>

        <div class="order-card-actions">
          <RouterLink
            class="btn btn-ghost btn-sm"
            :to="{ name: 'orders', query: { created: ticket.orderNumber } }"
          >
            查看订单
          </RouterLink>
          <button
            v-if="Number(ticket.status) === 1"
            type="button"
            class="btn btn-primary btn-sm"
            @click="openQr(ticket)"
          >
            查看入场码
          </button>
          <button
            v-if="canRefund(ticket)"
            type="button"
            class="btn btn-danger-ghost btn-sm"
            @click="openRefund(ticket)"
          >
            申请退票
          </button>
          <button
            v-if="canChange(ticket)"
            type="button"
            class="btn btn-ghost btn-sm"
            @click="openChange(ticket)"
          >
            同价改签
          </button>
        </div>
        <p v-if="Number(ticket.status) === 1 && !isBeforeDeadline(ticket)" class="ticket-deadline-hint">
          已进入开演前 2 小时，停止办理退票与改签。
        </p>
      </article>
    </div>

    <nav v-if="hasPagination" class="pagination" aria-label="电子票分页">
      <button type="button" class="page-button" :disabled="pageInfo.page <= 1 || loading" @click="goToPage(pageInfo.page - 1)">上一页</button>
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
      <button type="button" class="page-button" :disabled="pageInfo.page >= totalPages || loading" @click="goToPage(pageInfo.page + 1)">下一页</button>
    </nav>

    <div v-if="qrTicket" class="modal-backdrop" @click.self="closeQr">
      <div class="modal modal-small" role="dialog" aria-modal="true" aria-labelledby="qr-title">
        <div class="modal-head">
          <div>
            <h2 id="qr-title">入场二维码</h2>
          </div>
          <button type="button" class="icon-button" aria-label="关闭二维码" @click="closeQr">×</button>
        </div>
        <p class="muted-text">票码 {{ qrTicket.ticketCode }}</p>
        <p class="muted-text">{{ qrTicket.programTitle }} · {{ formatDateTime(qrTicket.showTime) }}</p>
        <p class="muted-text">{{ qrTicket.seatInfo || '未指定座位' }} · {{ qrTicket.holderName }}</p>
        <div v-if="qrLoading" class="modal-loading" aria-busy="true"><span class="spinner"></span>正在生成二维码…</div>
        <div v-else-if="qrError" class="alert alert-error" role="alert">
          <span class="alert-mark">!</span><span>{{ qrError }}</span>
        </div>
        <div v-else class="qr-panel">
          <img v-if="qrImageSrc" :src="qrImageSrc" alt="入场二维码" width="240" height="240" />
          <p class="ticket-qr-hint">入场时请向工作人员出示，工作人员会核验姓名与证件后 4 位。</p>
        </div>
      </div>
    </div>

    <div v-if="refundOpen" class="modal-backdrop" @click.self="closeRefund">
      <div class="modal modal-small" role="dialog" aria-modal="true" aria-labelledby="refund-title">
        <div class="modal-head">
          <div>
            <h2 id="refund-title">申请退票</h2>
          </div>
          <button type="button" class="icon-button" aria-label="关闭退票" :disabled="refundSubmitting" @click="closeRefund">×</button>
        </div>
        <template v-if="refundTicket">
          <p class="modal-text">
            {{ refundTicket.programTitle }} · {{ formatDateTime(refundTicket.showTime) }}<br />
            {{ refundTicket.categoryName }} · {{ refundTicket.seatInfo || '未指定座位' }}
          </p>
          <p class="muted-text">
            退票规则：开演前 2 小时截止；距开演 ≥7 天免手续费，48 小时（含）至 7 天收 10%，不足 48 小时收 30%。
          </p>
          <div v-if="refundQuoteLoading" class="empty-inline">正在计算退票手续费…</div>
          <div v-else-if="refundQuoteError" class="alert alert-error" role="alert">
            <span class="alert-mark">!</span><span>{{ refundQuoteError }}</span>
          </div>
          <div v-else-if="refundQuote" class="refund-quote">
            <div class="summary-row"><span>票面金额</span><strong>{{ formatMoney(refundTicket.price) }}</strong></div>
            <div class="summary-row"><span>手续费率</span><strong>{{ formatFeeRate(refundQuote.feeRate) }}</strong></div>
            <div class="summary-row"><span>手续费</span><strong>{{ formatMoney(refundQuote.feeAmount) }}</strong></div>
            <div class="summary-row total"><span>预计退款</span><strong>{{ formatMoney(refundQuote.refundAmount) }}</strong></div>
          </div>
          <div v-if="refundError" class="alert alert-error" role="alert">
            <span class="alert-mark">!</span><span>{{ refundError }}</span>
          </div>
          <div v-if="refundResult" class="alert alert-success" role="status">
            <span class="alert-mark">✓</span>
            <span>
              退款单 {{ refundResult.refundNo }}：{{ refundResult.statusDescription || '已提交' }}，
              手续费 {{ formatMoney(refundResult.feeAmount) }}，实退 {{ formatMoney(refundResult.refundAmount) }}。
            </span>
          </div>
          <div v-if="!refundResult" class="modal-actions">
            <button
              type="button"
              class="btn btn-danger"
              :disabled="refundSubmitting || refundQuoteLoading || !refundQuote"
              @click="confirmRefund"
            >
              {{ refundSubmitting ? '退票处理中…' : '确认申请退票' }}
            </button>
            <button type="button" class="btn btn-ghost" :disabled="refundSubmitting" @click="closeRefund">取消</button>
          </div>
          <div v-else class="modal-actions">
            <button type="button" class="btn btn-primary" @click="closeRefund">完成</button>
          </div>
        </template>
      </div>
    </div>

    <div v-if="changeOpen" class="modal-backdrop" @click.self="closeChange">
      <div class="modal modal-small change-modal" role="dialog" aria-modal="true" aria-labelledby="change-title">
        <div class="modal-head">
          <div>
            <h2 id="change-title">同价改签</h2>
          </div>
          <button type="button" class="icon-button" aria-label="关闭改签" :disabled="changeSubmitting" @click="closeChange">×</button>
        </div>
        <template v-if="changeTicket">
          <p class="modal-text">
            当前：{{ changeTicket.categoryName }} · {{ formatDateTime(changeTicket.showTime) }} ·
            {{ changeTicket.seatInfo || '未指定座位' }}
          </p>
          <p class="muted-text">仅支持同节目、同票档名、同价格的其他场次；每张票只能改签一次，开演前 2 小时截止。</p>

          <div v-if="changeResult" class="change-result">
            <div class="alert" :class="Number(changeResult.status) === 3 ? 'alert-error' : 'alert-success'" role="status">
              <span class="alert-mark">{{ Number(changeResult.status) === 3 ? '!' : '✓' }}</span>
              <span>
                改签{{ changeResult.statusDescription || '已提交' }}：
                {{ changeResult.fromCategoryName }} → {{ changeResult.toCategoryName }}，
                {{ formatDateTime(changeResult.fromShowTime) }} → {{ formatDateTime(changeResult.toShowTime) }}。
              </span>
            </div>
            <div class="modal-actions">
              <button type="button" class="btn btn-primary" @click="closeChange">完成</button>
            </div>
          </div>

          <template v-else>
            <div v-if="changeOptionsLoading" class="empty-inline">正在查询可改签场次…</div>
            <div v-else-if="changeOptionsError" class="alert alert-error" role="alert">
              <span class="alert-mark">!</span><span>{{ changeOptionsError }}</span>
            </div>
            <div v-else-if="changeOptions.length === 0" class="empty-inline">
              暂无可改签场次（需同节目、同票档名、同价格且未停售）。
            </div>
            <template v-else>
              <div class="change-option-list">
                <button
                  v-for="option in changeOptions"
                  :key="option.showTimeId"
                  type="button"
                  class="change-option"
                  :class="{ active: String(selectedChangeOptionId) === String(option.showTimeId) }"
                  :aria-pressed="String(selectedChangeOptionId) === String(option.showTimeId)"
                  @click="chooseChangeOption(option)"
                >
                  <span>{{ formatDateTime(option.showTime) }}</span>
                  <strong>{{ option.categoryName }}</strong>
                  <small>{{ formatMoney(option.price) }}</small>
                </button>
              </div>

              <template v-if="selectedChangeOption && changeTicket.seatNo">
                <h3 class="modal-section-title">选择目标座位</h3>
                <div v-if="changeSeatLoading" class="empty-inline">正在加载目标场次座位图…</div>
                <div v-else-if="changeSeatError" class="alert alert-warning" role="status">
                  <span class="alert-mark">!</span><span>{{ changeSeatError }}</span>
                </div>
                <template v-else-if="changeSeatMap && changeSeatMap.seats?.length">
                  <div class="seat-legend">
                    <span><i class="legend-seat legend-free"></i>未售</span>
                    <span><i class="legend-seat legend-locked"></i>锁定</span>
                    <span><i class="legend-seat legend-sold"></i>已售</span>
                    <span><i class="legend-seat legend-selected"></i>已选</span>
                  </div>
                  <div class="seat-map-scroll change-seat-map">
                    <div v-for="row in changeSeatRows" :key="row.rowNo" class="seat-row" :style="changeSeatStyle">
                      <span class="seat-row-label">{{ row.rowNo }} 排</span>
                      <div class="seat-row-grid">
                        <template v-for="(seat, cellIndex) in row.cells" :key="seat?.seatNo || `empty-${cellIndex}`">
                          <button
                            v-if="seat"
                            type="button"
                            class="seat"
                            :class="[seatStatusClass(seat), { 'seat-selected': isChangeSeatSelected(seat) }]"
                            :disabled="Number(seat.status) !== 0"
                            :aria-label="`${seat.seatNo}，${Number(seat.status) === 0 ? '未售' : '不可选'}`"
                            :aria-pressed="isChangeSeatSelected(seat)"
                            @click="toggleChangeSeat(seat)"
                          >
                            {{ seat.colNo }}
                          </button>
                          <span v-else class="seat seat-placeholder" aria-hidden="true"></span>
                        </template>
                      </div>
                    </div>
                  </div>
                  <p class="muted-text">已选目标座位：{{ changeSelectedSeatNo || '未选择' }}</p>
                </template>
              </template>
              <p v-else-if="selectedChangeOption" class="muted-text">该电子票为无座票，确认目标场次后即可提交改签。</p>
            </template>

            <div v-if="changeError" class="alert alert-error" role="alert">
              <span class="alert-mark">!</span><span>{{ changeError }}</span>
            </div>
            <div class="modal-actions">
              <button
                type="button"
                class="btn btn-primary"
                :disabled="changeSubmitting || !selectedChangeOption || (changeTicket.seatNo && !changeSelectedSeatNo)"
                @click="submitChange"
              >
                <span v-if="changeSubmitting" class="spinner spinner-small" aria-hidden="true"></span>
                {{ changeSubmitting ? '改签处理中…' : '确认改签' }}
              </button>
              <button type="button" class="btn btn-ghost" :disabled="changeSubmitting" @click="closeChange">取消</button>
            </div>
          </template>
        </template>
      </div>
    </div>
  </section>
</template>

<style scoped>
.ticket-toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
  color: var(--muted);
  font-size: 13px;
}

.ticket-facts .order-fact strong {
  overflow-wrap: anywhere;
}

.ticket-deadline-hint {
  margin: 0;
  padding: 0 18px 14px;
  color: var(--muted);
  font-size: 12px;
}

.qr-panel {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding: 8px 0 4px;
}

.qr-panel img {
  width: 220px;
  height: 220px;
  max-width: 100%;
  border: 1px solid var(--line-soft);
  border-radius: 14px;
  background: #fff;
}

.ticket-qr-hint {
  margin: 0;
  color: var(--muted);
  font-size: 12px;
  text-align: center;
}

.refund-quote {
  padding: 10px 0 4px;
}

.refund-quote .summary-row.total {
  color: var(--ink);
  font-weight: 700;
}

.change-option-list {
  display: grid;
  gap: 8px;
  margin: 12px 0;
  max-height: 240px;
  overflow: auto;
}

.change-option {
  display: grid;
  grid-template-columns: 1fr auto;
  gap: 2px 12px;
  align-items: center;
  padding: 10px 12px;
  border: 1px solid var(--line-soft);
  border-radius: 12px;
  background: var(--surface);
  color: var(--ink);
  text-align: left;
  cursor: pointer;
}

.change-option span {
  grid-column: 1 / -1;
  font-size: 13px;
}

.change-option small {
  color: var(--muted);
}

.change-option.active {
  border-color: var(--brand);
  box-shadow: 0 0 0 2px rgba(0, 0, 0, 0.04);
}

.change-seat-map {
  max-height: 260px;
  overflow: auto;
  margin-top: 8px;
}

.change-modal {
  max-height: 88vh;
  overflow: auto;
}
</style>
