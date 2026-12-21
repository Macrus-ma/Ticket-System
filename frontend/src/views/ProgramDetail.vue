<script setup>
import { ArrowLeft, ArrowRight, CalendarDays, Check, MapPin, TicketCheck } from '@lucide/vue'
import '../assets/booking.css'
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { ApiRequestError, describeRequestError } from '../api/http'
import { authApi } from '../api/auth'
import { orderApi } from '../api/order'
import { programApi } from '../api/program'
import { userApi } from '../api/user'
import ProgramArtwork from '../components/ProgramArtwork.vue'
import { useAuth } from '../composables/useAuth'
import { formatDateTime, formatMoney, formatPriceRange } from '../utils/format'

const route = useRoute()
const router = useRouter()
const { isLoggedIn, state: authState } = useAuth()

// 雪花 ID 必须按字符串流转，Number 会改末位，导致请求打到不存在的节目。
const programId = computed(() => String(route.params.id || ''))
const programListLocation = computed(() => ({ name: 'programs', query: route.query }))
const program = ref(null)
const seatSection = ref(null)
const buyerSection = ref(null)
const checkoutSection = ref(null)
const checkoutVisible = ref(false)
const categoryLoading = ref(false)
const categories = ref([])
const showTimes = ref([])
const selectedShowTimeId = ref('')
const selectedCategoryId = ref(null)
const seatMap = ref(null)
const seatLoading = ref(false)
const seatError = ref('')
const selectedSeatNos = ref([])
const seatMode = ref('SPECIFIC')
const quantity = ref(1)

const ticketUsers = ref([])
const ticketUsersLoading = ref(false)
const ticketUsersError = ref('')
const selectedTicketUserIds = ref([])
const showTicketUserForm = ref(false)
const ticketUserSubmitting = ref(false)
const ticketUserError = ref('')
const ticketUserForm = reactive({
  name: '',
  idType: 1,
  idNumber: '',
  mobile: ''
})

const pageLoading = ref(true)
const pageError = ref('')
const noticeMessage = ref('')
const actionError = ref('')
const submitting = ref(false)
const clientToken = ref(createClientToken())
const captchaOpen = ref(false)
const captchaLoading = ref(false)
const captchaError = ref('')
const captchaImage = ref('')
const captchaId = ref('')
const captchaCode = ref('')
const captchaVerifying = ref(false)
const captchaImageSrc = computed(() => {
  if (!captchaImage.value) return ''
  return captchaImage.value.startsWith('data:')
    ? captchaImage.value
    : `data:image/png;base64,${captchaImage.value}`
})
let lastOrderPayload = ''
let seatRequest = 0
let showRequest = 0

const currentCategory = computed(
  () =>
    categories.value.find((category) => String(category.id) === String(selectedCategoryId.value)) ||
    null
)
const currentShowTime = computed(
  () =>
    showTimes.value.find((item) => String(item.id) === String(selectedShowTimeId.value)) ||
    showTimes.value[0] ||
    null
)
const availableStock = computed(() => {
  const stock = Number(currentCategory.value?.remainStock)
  return Number.isFinite(stock) ? Math.max(0, stock) : 6
})
const isProgramOffSale = computed(() => Number(program.value?.status) === 2)
const isSoldOut = computed(
  () =>
    isProgramOffSale.value ||
    (Boolean(currentCategory.value) &&
      (availableStock.value <= 0 || Number(currentCategory.value?.status) === 0))
)
const maxQuantity = computed(() => Math.max(1, Math.min(6, availableStock.value || 1)))
const totalAmount = computed(() => Number(currentCategory.value?.price || 0) * quantity.value)
const selectedSeatCount = computed(() => selectedSeatNos.value.length)

// 页面底部的确认区进入视口后，收起手机快捷栏，避免遮住提交按钮。
watch(checkoutSection, (section, _, onCleanup) => {
  if (!section) return
  const observer = new IntersectionObserver(([entry]) => {
    checkoutVisible.value = entry.isIntersecting
  })
  observer.observe(section)
  onCleanup(() => observer.disconnect())
})

const nextStep = computed(() => {
  if (seatMode.value === 'SPECIFIC' && selectedSeatCount.value < quantity.value) {
    return { label: '去选座', section: seatSection.value }
  }
  if (selectedTicketUserIds.value.length < quantity.value) {
    return { label: '选择购票人', section: buyerSection.value }
  }
  return null
})

function goToStep(section) {
  if (!section) return
  section.focus({ preventScroll: true })
  const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches
  section.scrollIntoView({ block: 'start', behavior: reducedMotion ? 'instant' : 'smooth' })
}

const seatRows = computed(() => {
  const seats = Array.isArray(seatMap.value?.seats) ? seatMap.value.seats : []
  const rowCount = Math.max(
    Number(seatMap.value?.rows) || 0,
    ...seats.map((seat) => Number(seat.rowNo) || 0),
    0
  )
  const columnCount = Math.max(
    Number(seatMap.value?.seatsPerRow) || 0,
    ...seats.map((seat) => Number(seat.colNo) || 0),
    0
  )
  if (!rowCount || !columnCount) {
    return []
  }

  const seatIndex = new Map(
    seats.map((seat) => [`${Number(seat.rowNo)}-${Number(seat.colNo)}`, seat])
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

const seatGridStyle = computed(() => ({
  '--seat-columns': String(
    Math.max(1, Number(seatMap.value?.seatsPerRow) || seatRows.value[0]?.cells.length || 1)
  )
}))

onMounted(loadPage)

async function loadPage() {
  pageLoading.value = true
  pageError.value = ''
  actionError.value = ''

  if (!/^\d+$/.test(programId.value)) {
    pageError.value = '节目 ID 不正确，请返回列表重新选择。'
    pageLoading.value = false
    return
  }

  try {
    const [detail, times] = await Promise.all([
      programApi.getProgram(programId.value),
      programApi.listShowTimes(programId.value)
    ])
    program.value = detail
    showTimes.value = times
    const firstAvailable = times.find(time => Number(time.status) !== 0) || times[0]
    await Promise.all([selectShowTime(firstAvailable), loadTicketUsers()])
  } catch (error) {
    pageError.value = describeRequestError(error, '演出详情加载失败，请确认节目服务已启动。')
  } finally {
    pageLoading.value = false
  }
}

async function selectShowTime(showTime) {
  if (!showTime || String(showTime.id) === String(selectedShowTimeId.value)) {
    return
  }
  if (Number(showTime.status) === 0) {
    noticeMessage.value = '该场次已停售，请选择其他场次。'
    return
  }

  const id = String(showTime.id)
  const request = ++showRequest
  categoryLoading.value = true
  selectedShowTimeId.value = id
  categories.value = []
  selectedCategoryId.value = null
  seatMap.value = null
  selectedSeatNos.value = []
  seatLoading.value = false
  seatError.value = ''
  actionError.value = ''
  ++seatRequest

  try {
    const loaded = await programApi.listTicketCategories(programId.value, id)
    if (request !== showRequest) {
      return
    }
    categoryLoading.value = false
    categories.value = loaded
    const available = loaded.find((category) => Number(category.status) !== 0 && Number(category.remainStock) > 0)
    selectedCategoryId.value = available?.id ?? loaded[0]?.id ?? null
    setQuantity(quantity.value)
    if (currentCategory.value) {
      await loadSeatMap()
    }
  } catch (error) {
    if (request === showRequest) {
      categoryLoading.value = false
      actionError.value = describeRequestError(error, '该场次票档加载失败。')
    }
  }
}

const weekday = new Intl.DateTimeFormat('zh-CN', { weekday: 'short' })

function showTimeLabel(showTime) {
  const date = new Date(String(showTime.showTime).replace(' ', 'T'))
  const time = Number.isNaN(date.getTime())
    ? formatDateTime(showTime.showTime)
    : formatDateTime(date).replace(' ', ' ' + weekday.format(date) + '\u00a0')
  return showTime.name ? `${showTime.name} · ${time}` : time
}

async function loadSeatMap() {
  seatMap.value = null
  selectedSeatNos.value = []
  seatError.value = ''
  if (!currentCategory.value) {
    return
  }

  const request = ++seatRequest
  seatLoading.value = true
  try {
    const data = await programApi.getSeatMap(programId.value, currentCategory.value.id, selectedShowTimeId.value)
    if (request !== seatRequest) {
      return
    }
    if (data && Array.isArray(data.seats) && data.seats.length > 0) {
      seatMap.value = data
      seatMode.value = 'SPECIFIC'
    } else {
      seatMode.value = 'AUTO'
      seatError.value = '当前票档暂未开放可视化座位图，已切换为自动配座。'
    }
  } catch (error) {
    if (request !== seatRequest) {
      return
    }
    seatMode.value = 'AUTO'
    seatError.value = `${describeRequestError(
      error,
      '座位图加载失败'
    )} 可继续使用自动配座完成下单。`
  } finally {
    if (request === seatRequest) {
      seatLoading.value = false
    }
  }
}

function selectCategory(category) {
  if (Number(category.status) === 0) {
    noticeMessage.value = '该票档已停售，请选择其他票档。'
    return
  }
  if (Number(category.remainStock) <= 0) {
    noticeMessage.value = '该票档余票不足，请选择其他票档。'
    return
  }
  if (String(category.id) === String(selectedCategoryId.value)) {
    return
  }
  selectedCategoryId.value = category.id
  setQuantity(quantity.value)
  loadSeatMap()
}

function setQuantity(nextValue) {
  const next = Math.max(1, Math.min(maxQuantity.value, Number(nextValue) || 1))
  quantity.value = next
  if (selectedSeatNos.value.length > next) {
    selectedSeatNos.value = selectedSeatNos.value.slice(0, next)
  }
  if (selectedTicketUserIds.value.length > next) {
    selectedTicketUserIds.value = selectedTicketUserIds.value.slice(0, next)
  }
}

function adjustQuantity(delta) {
  const next = quantity.value + delta
  if (next > maxQuantity.value) {
    noticeMessage.value = `当前票档最多购买 ${maxQuantity.value} 张。`
    return
  }
  if (next < 1) {
    return
  }
  setQuantity(next)
}

function setSeatMode(mode) {
  if (mode === 'SPECIFIC' && (!seatMap.value || seatMap.value.seats.length === 0)) {
    return
  }
  seatMode.value = mode
  if (mode === 'AUTO') {
    selectedSeatNos.value = []
  }
}

function clearSelectedSeats() {
  selectedSeatNos.value = []
}

function toggleSeat(seat) {
  if (Number(seat.status) !== 0) {
    return
  }
  if (seatMode.value !== 'SPECIFIC') {
    seatMode.value = 'SPECIFIC'
  }

  const index = selectedSeatNos.value.indexOf(seat.seatNo)
  if (index >= 0) {
    selectedSeatNos.value.splice(index, 1)
    return
  }

  if (selectedSeatNos.value.length >= quantity.value) {
    noticeMessage.value = `当前购票数量为 ${quantity.value} 张，最多选择 ${quantity.value} 个座位。`
    return
  }
  selectedSeatNos.value.push(seat.seatNo)
}

function isSeatSelected(seat) {
  return selectedSeatNos.value.includes(seat.seatNo)
}

function seatStatusClass(seat) {
  const status = Number(seat.status)
  if (status === 2) {
    return 'seat-sold'
  }
  if (status === 1) {
    return 'seat-locked'
  }
  return 'seat-free'
}

function seatStatusLabel(seat) {
  const status = Number(seat.status)
  if (status === 2) {
    return '已售'
  }
  if (status === 1) {
    return '锁定'
  }
  return '未售'
}

async function loadTicketUsers() {
  ticketUsersLoading.value = true
  ticketUsersError.value = ''
  try {
    const data = await userApi.listTicketUsers()
    ticketUsers.value = Array.isArray(data) ? data : []
    const validIds = new Set(ticketUsers.value.map((user) => String(user.id)))
    selectedTicketUserIds.value = selectedTicketUserIds.value.filter((id) =>
      validIds.has(String(id))
    )
  } catch (error) {
    ticketUsersError.value = describeRequestError(
      error,
      '购票人加载失败，请确认用户服务已启动并重新登录。'
    )
  } finally {
    ticketUsersLoading.value = false
  }
}

function isTicketUserSelected(userId) {
  return selectedTicketUserIds.value.some((id) => String(id) === String(userId))
}

function toggleTicketUser(userId) {
  const index = selectedTicketUserIds.value.findIndex((id) => String(id) === String(userId))
  if (index >= 0) {
    selectedTicketUserIds.value.splice(index, 1)
    return
  }
  if (selectedTicketUserIds.value.length >= quantity.value) {
    noticeMessage.value = `购票人数量需与购票数量一致，当前最多选择 ${quantity.value} 位。`
    return
  }
  selectedTicketUserIds.value.push(userId)
}

function toggleTicketUserForm() {
  showTicketUserForm.value = !showTicketUserForm.value
  ticketUserError.value = ''
}

function resetTicketUserForm() {
  ticketUserForm.name = ''
  ticketUserForm.idType = 1
  ticketUserForm.idNumber = ''
  ticketUserForm.mobile = ''
  ticketUserError.value = ''
}

async function submitTicketUser() {
  if (ticketUserSubmitting.value) {
    return
  }
  ticketUserError.value = ''

  const name = ticketUserForm.name.trim()
  const idNumber = ticketUserForm.idNumber.trim()
  const mobile = ticketUserForm.mobile.trim()
  if (name.length < 2 || name.length > 50) {
    ticketUserError.value = '姓名长度需为 2-50 个字符。'
    return
  }
  if (!/^[0-9A-Za-z]{6,32}$/.test(idNumber)) {
    ticketUserError.value = '证件号只能包含 6-32 位字母或数字。'
    return
  }
  if (mobile && !/^1[3-9]\d{9}$/.test(mobile)) {
    ticketUserError.value = '联系手机号格式不正确。'
    return
  }

  ticketUserSubmitting.value = true
  try {
    const created = await userApi.createTicketUser({
      name,
      idType: Number(ticketUserForm.idType),
      idNumber,
      mobile
    })
    if (created) {
      ticketUsers.value.unshift(created)
      if (selectedTicketUserIds.value.length < quantity.value) {
        selectedTicketUserIds.value.push(created.id)
      }
    } else {
      await loadTicketUsers()
    }
    resetTicketUserForm()
    showTicketUserForm.value = false
    noticeMessage.value = '购票人已添加，可以继续选择并提交订单。'
  } catch (error) {
    ticketUserError.value = describeRequestError(error, '购票人添加失败，请检查填写内容。')
  } finally {
    ticketUserSubmitting.value = false
  }
}

function validateOrder() {
  if (!isLoggedIn.value) {
    return '登录状态已失效，请重新登录后再下单。'
  }
  if (isProgramOffSale.value) {
    return '该节目已停售，暂时无法提交订单。'
  }
  if (!currentCategory.value) {
    return '请先选择票档。'
  }
  if (isSoldOut.value) {
    return '当前票档已售罄或停售，请选择其他票档。'
  }
  if (Number(currentCategory.value.status) === 0) {
    return '当前票档已停售，请选择其他票档。'
  }
  if (selectedTicketUserIds.value.length !== quantity.value) {
    return `请选择 ${quantity.value} 位购票人，当前已选 ${selectedTicketUserIds.value.length} 位。`
  }
  if (seatMode.value === 'SPECIFIC' && selectedSeatNos.value.length !== quantity.value) {
    return `已选 ${selectedSeatNos.value.length} 个座位，需与购票数量 ${quantity.value} 一致。`
  }
  return ''
}

function isCaptchaChallenge(error) {
  const code = Number(error?.code)
  return code === 42901 || code === 40104
}

const waitingForOrder = ref(false)
const retryingOrder = ref(false)
const pageLifetime = new AbortController()
onBeforeUnmount(() => pageLifetime.abort())

function uncertainOrder(error) {
  return error?.name === 'TimeoutError' ||
    (error instanceof ApiRequestError && (error.cause?.name === 'TimeoutError' ||
      (!error.status && error.cause instanceof TypeError) ||
      [408, 502, 504].includes(error.status)))
}

async function createWithRecovery(payload) {
  const buyer = authState.user
  const active = () => !pageLifetime.signal.aborted && buyer === authState.user &&
    payload.programId === programId.value
  const send = () => orderApi.createOrder(payload, AbortSignal.any([
    pageLifetime.signal, AbortSignal.timeout(30000)
  ]))
  try {
    return await send()
  } catch (error) {
    // 仅重放原始意图。验证码可能已消费，不能自动再次提交。
    if (!uncertainOrder(error) || !payload.clientToken || payload.captchaId || !active()) throw error
    retryingOrder.value = true
    await new Promise(resolve => setTimeout(resolve, 500 + Math.random() * 1000))
    if (!active()) throw error
    return send()
  }
}

async function submitOrder(options = {}) {
  if (submitting.value) return
  actionError.value = ''
  noticeMessage.value = ''
  const validationMessage = validateOrder()
  if (validationMessage) {
    actionError.value = validationMessage
    return
  }

  submitting.value = true
  const slow = setTimeout(() => { waitingForOrder.value = true }, 3000)
  try {
    const payload = {
      programId: programId.value,
      showTimeId: selectedShowTimeId.value,
      categoryId: String(selectedCategoryId.value),
      quantity: quantity.value,
      // Jackson 可以把数字字符串反序列化为 Long，保留字符串才能避免雪花 ID 精度丢失。
      ticketUserIds: [...selectedTicketUserIds.value].map((id) => String(id)),
      seatMode: seatMode.value
    }
    if (seatMode.value === 'SPECIFIC') {
      payload.seatNos = [...selectedSeatNos.value]
    }

    const request = JSON.stringify(payload)
    if (request !== lastOrderPayload) {
      clientToken.value = createClientToken()
      lastOrderPayload = request
    }
    const orderPayload = { ...payload, clientToken: clientToken.value }
    if (options.captcha) {
      orderPayload.captchaId = options.captcha.captchaId
      orderPayload.captchaCode = options.captcha.captchaCode
    }
    const createdOrder = await createWithRecovery(orderPayload)
    // 成功后才换 token：网络抖动重试时沿用旧 token，由后端幂等逻辑挡住重复订单。
    clientToken.value = createClientToken()
    lastOrderPayload = ''
    captchaOpen.value = false
    captchaError.value = ''
    captchaCode.value = ''
    if (createdOrder?.failureCode || createdOrder?.failureReason) {
      actionError.value = createdOrder.failureReason || '下单失败，请重新提交。'
      return
    }
    await router.push({
      name: 'orders',
      query: createdOrder?.orderNumber ? { created: createdOrder.orderNumber } : {}
    })
  } catch (error) {
    if (uncertainOrder(error)) {
      captchaOpen.value = false
      actionError.value = '暂未确认下单结果。请先查看我的订单，或保持购票信息不变在本页重试。'
      return
    }
    if (isCaptchaChallenge(error)) {
      const message = Number(error.code) === 40104 || options.captcha
        ? '验证码错误或已过期，请重新输入后重试。'
        : ''
      captchaOpen.value = true
      await loadCaptcha()
      captchaError.value = message
      return
    }
    if (captchaOpen.value) {
      captchaOpen.value = false
      captchaError.value = ''
      actionError.value = describeRequestError(error, '验证后下单失败，请稍后重试。')
      return
    }
    actionError.value = describeRequestError(
      error,
      '下单失败，请检查票档余票与购票人信息后重试。'
    )
  } finally {
    clearTimeout(slow)
    waitingForOrder.value = false
    retryingOrder.value = false
    submitting.value = false
  }
}

async function loadCaptcha() {
  captchaLoading.value = true
  captchaError.value = ''
  captchaCode.value = ''
  try {
    const captcha = await authApi.getCaptcha()
    captchaId.value = captcha?.captchaId || ''
    captchaImage.value = captcha?.imageBase64 || ''
    if (!captchaId.value || !captchaImage.value) {
      captchaError.value = '验证码加载异常，请点击刷新。'
    }
  } catch (error) {
    captchaError.value = describeRequestError(error, '验证码加载失败，请稍后重试。')
  } finally {
    captchaLoading.value = false
  }
}

async function submitCaptcha() {
  if (captchaVerifying.value || submitting.value) return
  const code = captchaCode.value.trim()
  if (!/^[0-9A-Za-z]{4,6}$/.test(code)) {
    captchaError.value = '请输入图中验证码。'
    return
  }
  if (!captchaId.value) {
    captchaError.value = '验证码已失效，请刷新后重试。'
    return
  }
  captchaVerifying.value = true
  try {
    await submitOrder({ captcha: { captchaId: captchaId.value, captchaCode: code } })
  } finally {
    captchaVerifying.value = false
  }
}

function closeCaptcha() {
  if (captchaVerifying.value || submitting.value) return
  captchaOpen.value = false
  captchaError.value = ''
  captchaCode.value = ''
}

function createClientToken() {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID()
  }
  // 极老的浏览器/非安全上下文没有 randomUUID，退到 getRandomValues，仍避免用时间戳当幂等键。
  const bytes = new Uint8Array(16)
  crypto.getRandomValues(bytes)
  return Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('')
}

function idTypeLabel(idType) {
  return { 1: '身份证', 2: '护照', 3: '港澳通行证' }[Number(idType)] || '其他证件'
}

function categoryName(category) {
  // 部分票档名称末尾已包含单价，价格单独显示时避免重复。
  const name = category.name?.trim() || '普通票'
  const match = name.match(/^(.*\S)\s+([0-9]+(?:\.[0-9]+)?)$/)
  return match && Number(match[2]) === Number(category.price) ? match[1] : name
}

function stockLabel(category) {
  if (Number(category.status) === 0) return '已停售'
  if (category.remainStock == null) return '余票待确认'
  return Number(category.remainStock) > 0 ? '剩余 ' + category.remainStock + ' 张' : '已售罄'
}

function currentSeatLabel() {
  if (seatLoading.value || !currentCategory.value) return '—'
  if (seatMode.value === 'AUTO') {
    return '自动配座'
  }
  return selectedSeatNos.value.length ? selectedSeatNos.value.join('、') : '未选择'
}
</script>

<template>
  <section class="page-shell booking-page">
    <div v-if="pageLoading" class="detail-loading" aria-busy="true">
      <div class="skeleton skeleton-hero"></div>
      <div class="detail-layout">
        <div class="skeleton skeleton-block"></div>
        <div class="skeleton skeleton-block skeleton-block-aside"></div>
      </div>
    </div>

    <div v-else-if="pageError" class="state-block state-block-error" role="alert">
      <div class="state-icon">!</div>
      <h2>演出详情加载失败</h2>
      <p>{{ pageError }}</p>
      <div class="state-actions">
        <button type="button" class="btn btn-primary" @click="loadPage">重新加载</button>
        <RouterLink class="btn btn-ghost" :to="programListLocation">返回演出列表</RouterLink>
      </div>
    </div>

    <template v-else-if="program">
      <header class="detail-hero">
        <ProgramArtwork
          class="detail-poster"
          :program="program"
          featured eager
        />
        <RouterLink class="back-link" :to="programListLocation">
          <ArrowLeft :size="16" /> 返回演出列表
        </RouterLink>
        <div class="detail-info">
          <div class="event-tags">
            <span class="sale-tag" :class="{ closed: isProgramOffSale }">{{ isProgramOffSale ? '已停售' : '在售' }}</span>
            <span>{{ program.categoryName || '演出' }}</span>
            <span v-if="program.subtitle">{{ program.subtitle }}</span>
          </div>
          <h1>{{ program.title }}</h1>
          <div class="event-meta">
            <span><CalendarDays :size="17" />{{ currentShowTime ? showTimeLabel(currentShowTime) : formatDateTime(program.showTime) }}</span>
            <span><MapPin :size="18" />{{ [program.cityName, program.venueName].filter(Boolean).join(' · ') || '场馆待定' }}</span>
          </div>
          <div class="event-price">
            <strong>{{ formatPriceRange(program.minPrice, program.maxPrice, { compact: true }) }}</strong>
            <span>票价区间</span>
          </div>
        </div>
      </header>

      <div v-if="isProgramOffSale" class="alert alert-warning" role="status">
        <span class="alert-mark">!</span>
        <span>该节目已停售，以下信息仅供查看，暂时不能提交新订单。</span>
      </div>
      <div v-if="noticeMessage" class="alert alert-warning" role="status">
        <span class="alert-mark">!</span>
        <span>{{ noticeMessage }}</span>
        <button type="button" class="alert-close" aria-label="关闭提示" @click="noticeMessage = ''">×</button>
      </div>
      <div v-if="actionError" class="alert alert-error" role="alert">
        <span class="alert-mark">!</span>
        <span>{{ actionError }}</span>
        <button type="button" class="alert-close" aria-label="关闭提示" @click="actionError = ''">×</button>
      </div>

      <div class="detail-layout">
        <div class="detail-main">
          <section class="content-card booking-options">
            <h2 class="booking-heading"><span>01</span>选择场次</h2>
            <div v-if="showTimes.length" class="showtime-list">
              <button
                v-for="showTime in showTimes"
                :key="showTime.id"
                type="button"
                class="showtime-chip"
                :disabled="Number(showTime.status) === 0"
                :aria-pressed="String(showTime.id) === String(selectedShowTimeId)"
                @click="selectShowTime(showTime)"
              >
                <span>{{ showTimeLabel(showTime) }}</span>
                <span class="choice-tick"><Check :size="13" :stroke-width="3" /></span>
                <small v-if="Number(showTime.status) === 0">已停售</small>
              </button>
            </div>
            <p v-else class="muted-text">场次信息待补充，将按节目开演时间安排。</p>

            <h2 class="booking-heading"><span>02</span>选择票档</h2>
            <div v-if="categoryLoading" class="skeleton tier-loader" aria-label="正在加载票档"></div>
            <div v-else-if="categories.length === 0" class="empty-inline">
              暂无可用票档，请稍后再试或联系主办方。
            </div>
            <div v-else class="category-list">
              <button
                v-for="category in categories"
                :key="category.id"
                type="button"
                class="category-card"
                :disabled="Number(category.status) === 0 || Number(category.remainStock) <= 0"
                :aria-pressed="String(category.id) === String(selectedCategoryId)"
                @click="selectCategory(category)"
              >
                <span class="category-name">{{ categoryName(category) }}</span>
                <strong class="category-price">{{ formatMoney(category.price, { compact: true }) }}</strong>
                <small>{{ stockLabel(category) }}</small>
                <span class="choice-tick"><Check :size="13" :stroke-width="3" /></span>
              </button>
            </div>
            <div v-if="currentCategory && !isSoldOut" class="ticket-quantity">
              <strong>购票数量</strong>
              <div class="quantity-stepper" aria-label="购票数量">
                <button
                  type="button"
                  :disabled="quantity <= 1"
                  aria-label="减少购票数量"
                  @click="adjustQuantity(-1)"
                >
                  −
                </button>
                <strong>{{ quantity }}</strong>
                <button
                  type="button"
                  :disabled="quantity >= maxQuantity"
                  aria-label="增加购票数量"
                  @click="adjustQuantity(1)"
                >
                  +
                </button>
              </div>
            </div>
          </section>

          <section ref="seatSection" tabindex="-1" class="content-card booking-step">
            <div class="section-heading">
              <h2 class="booking-heading"><span>03</span>选择座位</h2>
              <span v-if="currentCategory" class="muted-text">{{ categoryName(currentCategory) }}</span>
            </div>

            <div v-if="currentCategory && !isSoldOut" class="seat-mode-row">
              <button
                type="button"
                class="text-tab"
                :class="{ active: seatMode === 'SPECIFIC' }"
                :aria-pressed="seatMode === 'SPECIFIC'"
                :disabled="!seatMap"
                @click="setSeatMode('SPECIFIC')"
              >
                指定座位
              </button>
              <button
                type="button"
                class="text-tab"
                :class="{ active: seatMode === 'AUTO' }"
                :aria-pressed="seatMode === 'AUTO'"
                @click="setSeatMode('AUTO')"
              >
                自动配座
              </button>
              <span class="seat-mode-hint">
                {{ seatMode === 'AUTO' ? '系统将优先安排同排连续座位。' : '点击未售座位进行选择。' }}
              </span>
            </div>

            <div v-if="!currentCategory || isSoldOut" class="empty-inline">请先选择可购票档。</div>
            <div v-else-if="seatLoading" class="seat-loading" aria-busy="true">
              正在加载座位图…
            </div>

            <div v-else-if="seatError" class="alert alert-warning" role="status">
              <span class="alert-mark">!</span>
              <span>{{ seatError }}</span>
            </div>

            <div v-else-if="seatMode === 'AUTO'" class="empty-inline">
              将为你自动分配 {{ quantity }} 个座位，具体座位以下单结果为准。
            </div>
            <template v-else-if="seatMap && seatMap.seats.length">
              <div class="seat-legend">
                <span><i class="legend-seat legend-free"></i>未售</span>
                <span><i class="legend-seat legend-locked"></i>锁定</span>
                <span><i class="legend-seat legend-sold"></i>已售</span>
                <span><i class="legend-seat legend-selected"></i>已选</span>
              </div>

              <div class="seat-stage">舞台方向</div>
              <div class="seat-map-scroll">
                <div
                  v-for="row in seatRows"
                  :key="row.rowNo"
                  class="seat-row"
                  :style="seatGridStyle"
                >
                  <span class="seat-row-label">{{ row.rowNo }} 排</span>
                  <div class="seat-row-grid">
                    <template v-for="(seat, cellIndex) in row.cells" :key="seat?.seatNo || `empty-${cellIndex}`">
                      <button
                        v-if="seat"
                        type="button"
                        class="seat"
                        :class="[seatStatusClass(seat), { 'seat-selected': isSeatSelected(seat) }]"
                        :disabled="Number(seat.status) !== 0"
                        :aria-label="`${seat.seatNo}，${seatStatusLabel(seat)}`"
                        :aria-pressed="isSeatSelected(seat)"
                        :title="`${seat.area || ''} ${seat.seatNo} · ${formatMoney(seat.price)}`"
                        @click="toggleSeat(seat)"
                      >
                        {{ seat.colNo }}
                      </button>
                      <span v-else class="seat seat-placeholder" aria-hidden="true"></span>
                    </template>
                  </div>
                </div>
              </div>

              <div class="seat-summary-bar">
                <span>
                  已选座位
                  <strong>{{ selectedSeatCount }} / {{ quantity }}</strong>
                  <template v-if="selectedSeatNos.length">：{{ selectedSeatNos.join('、') }}</template>
                </span>
                <button
                  v-if="selectedSeatNos.length"
                  type="button"
                  class="text-action"
                  @click="clearSelectedSeats"
                >
                  清空已选
                </button>
              </div>
            </template>

            <div v-else class="empty-inline">
              该票档没有可视化座位，可直接使用自动配座提交订单。
            </div>
          </section>

          <section ref="buyerSection" tabindex="-1" class="content-card booking-step">
            <div class="section-heading">
              <h2 class="booking-heading"><span>04</span>购票人</h2>
              <button type="button" class="text-action" @click="toggleTicketUserForm">
                {{ showTicketUserForm ? '收起表单' : '+ 新增购票人' }}
              </button>
            </div>
            <p class="section-hint">
              实名制购票，请选择与购票数量一致（{{ quantity }} 位）的购票人。
            </p>

            <div v-if="ticketUsersError" class="alert alert-warning" role="status">
              <span class="alert-mark">!</span>
              <span>{{ ticketUsersError }}</span>
              <button type="button" class="text-action" @click="loadTicketUsers">重试</button>
            </div>

            <div v-if="ticketUsersLoading" class="empty-inline">正在加载购票人…</div>
            <div v-else-if="ticketUsers.length === 0" class="empty-inline">
              还没有购票人，请先点击「新增购票人」录入实名信息。
            </div>
            <div v-else class="buyer-grid">
              <label
                v-for="user in ticketUsers"
                :key="user.id"
                class="buyer-card"
                :class="{ selected: isTicketUserSelected(user.id) }"
              >
                <input
                  type="checkbox"
                  :checked="isTicketUserSelected(user.id)"
                  :disabled="
                    !isTicketUserSelected(user.id) && selectedTicketUserIds.length >= quantity
                  "
                  @change="toggleTicketUser(user.id)"
                />
                <span class="buyer-avatar" aria-hidden="true">{{ user.name?.slice(0, 1) || '人' }}</span>
                <span class="buyer-main">
                  <strong>{{ user.name }}</strong>
                  <small>{{ idTypeLabel(user.idType) }} · {{ user.idMasked || '证件已脱敏' }}</small>
                  <small v-if="user.mobile">{{ user.mobile }}</small>
                </span>
              </label>
            </div>

            <div v-if="showTicketUserForm" class="inline-form">
              <h3>新增购票人</h3>
              <div class="form-grid form-grid-four">
                <label class="field">
                  <span>姓名</span>
                  <input v-model="ticketUserForm.name" type="text" placeholder="与证件一致" maxlength="50" />
                </label>
                <label class="field">
                  <span>证件类型</span>
                  <select v-model.number="ticketUserForm.idType">
                    <option :value="1">身份证</option>
                    <option :value="2">护照</option>
                    <option :value="3">港澳通行证</option>
                  </select>
                </label>
                <label class="field">
                  <span>证件号</span>
                  <input
                    v-model="ticketUserForm.idNumber"
                    type="text"
                    placeholder="6-32 位字母或数字"
                    maxlength="32"
                    autocomplete="off"
                  />
                </label>
                <label class="field">
                  <span>手机号 <small class="field-hint">选填</small></span>
                  <input
                    v-model="ticketUserForm.mobile"
                    type="tel"
                    placeholder="接收出行通知"
                    maxlength="11"
                  />
                </label>
              </div>
              <div v-if="ticketUserError" class="alert alert-error" role="alert">
                <span class="alert-mark">!</span>
                <span>{{ ticketUserError }}</span>
              </div>
              <div class="form-actions">
                <button
                  type="button"
                  class="btn btn-primary btn-sm"
                  :disabled="ticketUserSubmitting"
                  @click="submitTicketUser"
                >
                  {{ ticketUserSubmitting ? '保存中…' : '保存购票人' }}
                </button>
                <button
                  type="button"
                  class="btn btn-ghost btn-sm"
                  :disabled="ticketUserSubmitting"
                  @click="toggleTicketUserForm"
                >
                  取消
                </button>
              </div>
            </div>
          </section>
          <section v-if="program.description" class="content-card event-description">
            <h2>演出介绍</h2>
            <p>{{ program.description }}</p>
          </section>
        </div>

        <aside ref="checkoutSection" tabindex="-1" class="checkout-column">
          <div class="checkout-card">
            <h2 class="ticket-header">
              <TicketCheck :size="23" />订单确认
              <span class="ticket-barcode" aria-hidden="true"></span>
            </h2>
            <div class="summary-row">
              <span>场次</span>
              <strong>{{ currentShowTime ? showTimeLabel(currentShowTime) : '待确认' }}</strong>
            </div>
            <div class="summary-row">
              <span>票档</span>
              <strong v-if="currentCategory">{{ categoryName(currentCategory) }} · {{ formatMoney(currentCategory.price) }} × {{ quantity }}</strong>
              <strong v-else>未选择</strong>
            </div>
            <div class="summary-row">
              <span>座位</span>
              <strong>{{ currentSeatLabel() }}</strong>
            </div>
            <div class="summary-row">
              <span>购票人</span>
              <strong>{{ selectedTicketUserIds.length }} / {{ quantity }} 位</strong>
            </div>

            <div class="summary-divider"></div>
            <div class="summary-total" aria-live="polite">
              <span>合计<small v-if="currentCategory">（{{ quantity }} 张）</small></span>
              <strong>{{ currentCategory ? formatMoney(totalAmount) : '—' }}</strong>
            </div>

            <button
              type="button"
              class="btn btn-primary btn-block btn-lg"
              :disabled="submitting || pageLoading || seatLoading || isSoldOut || !currentCategory"
              @click="nextStep ? goToStep(nextStep.section) : submitOrder()"
            >
              <span v-if="submitting" class="spinner spinner-small" aria-hidden="true"></span>
              <template v-if="retryingOrder">正在重试原订单…</template>
              <template v-else-if="waitingForOrder">正在确认订单，请勿重复提交…</template>
              <template v-else-if="submitting">提交中…</template>
              <template v-else-if="isProgramOffSale">已停售</template>
              <template v-else-if="categoryLoading">加载票档中…</template>
              <template v-else-if="!currentCategory || isSoldOut">暂无可购票档</template>
              <template v-else-if="seatLoading">加载座位中…</template>
              <template v-else-if="nextStep">
                {{ nextStep.label }} <ArrowRight :size="18" />
              </template>
              <template v-else>提交订单</template>
            </button>
            <p class="checkout-hint">
              提交后请在订单页及时支付，逾期订单将自动取消。
            </p>
          </div>
        </aside>
      </div>

      <div v-if="currentCategory && !isSoldOut && !checkoutVisible" class="booking-dock">
        <div>
          <small>合计 · {{ quantity }} 张</small>
          <strong>{{ formatMoney(totalAmount) }}</strong>
        </div>
        <button
          type="button"
          class="btn btn-primary"
          :disabled="seatLoading || submitting"
          @click="goToStep(nextStep?.section || checkoutSection)"
        >
          {{ nextStep?.label || '核对订单' }} <ArrowRight :size="18" />
        </button>
      </div>

      <div v-if="captchaOpen" class="modal-backdrop" @click.self="closeCaptcha">
        <div class="modal modal-small" role="dialog" aria-modal="true" aria-labelledby="order-captcha-title">
          <div class="modal-head">
            <div>
              <h2 id="order-captcha-title">需要安全验证</h2>
            </div>
            <button type="button" class="icon-button" aria-label="关闭验证码" :disabled="submitting || captchaVerifying" @click="closeCaptcha">×</button>
          </div>
          <p class="modal-text">当前订单触发风控验证，请输入图形验证码后继续提交。</p>
          <div v-if="captchaError" class="alert alert-error" role="alert">
            <span class="alert-mark">!</span>
            <span>{{ captchaError }}</span>
          </div>
          <div class="captcha-panel">
            <div v-if="captchaLoading" class="empty-inline">验证码加载中…</div>
            <button v-else type="button" class="captcha-image" aria-label="刷新验证码" @click="loadCaptcha">
              <img v-if="captchaImageSrc" :src="captchaImageSrc" alt="图形验证码" />
              <span v-else>点击加载</span>
            </button>
            <button type="button" class="btn btn-ghost btn-sm" :disabled="captchaLoading" @click="loadCaptcha">刷新验证码</button>
          </div>
          <label class="field">
            <span>验证码</span>
            <input v-model="captchaCode" type="text" autocomplete="off" maxlength="6" placeholder="请输入图中字符" @keyup.enter="submitCaptcha" />
          </label>
          <div class="modal-actions">
            <button type="button" class="btn btn-primary" :disabled="submitting || captchaVerifying || captchaLoading" @click="submitCaptcha">
              {{ captchaVerifying || submitting ? '验证并提交中…' : '验证并提交订单' }}
            </button>
            <button type="button" class="btn btn-ghost" :disabled="submitting || captchaVerifying" @click="closeCaptcha">取消</button>
          </div>
        </div>
      </div>
    </template>
  </section>
</template>

<style scoped>
.captcha-panel {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 14px 0;
}

.captcha-panel .captcha-image {
  flex: 0 0 124px;
}
</style>
