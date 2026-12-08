<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { describeRequestError } from '../api/http'
import { orderApi } from '../api/order'
import { programApi } from '../api/program'
import { userApi } from '../api/user'
import { useAuth } from '../composables/useAuth'
import { formatDateTime, formatMoney, formatPriceRange } from '../utils/format'

const route = useRoute()
const router = useRouter()
const { isLoggedIn } = useAuth()

// 雪花 ID 必须按字符串流转，Number 会改末位，导致请求打到不存在的节目。
const programId = computed(() => String(route.params.id || ''))
const program = ref(null)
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
    const [programResult, categoryResult] = await Promise.allSettled([
      programApi.getProgram(programId.value),
      programApi.listTicketCategories(programId.value)
    ])

    if (programResult.status === 'rejected') {
      throw programResult.reason
    }
    program.value = programResult.value

    if (categoryResult.status === 'fulfilled' && Array.isArray(categoryResult.value)) {
      categories.value = categoryResult.value
    } else {
      categories.value = []
      actionError.value = describeRequestError(
        categoryResult.reason,
        '票档加载失败，暂时无法下单，请刷新页面重试。'
      )
    }

    const firstAvailable =
      categories.value.find(
        (category) => Number(category.status) !== 0 && Number(category.remainStock) > 0
      ) || categories.value[0]
    selectedCategoryId.value = firstAvailable?.id ?? null

    await Promise.allSettled([loadShowTimes(), loadTicketUsers()])
    if (currentCategory.value) {
      await loadSeatMap()
    }
  } catch (error) {
    pageError.value = describeRequestError(error, '演出详情加载失败，请确认节目服务已启动。')
  } finally {
    pageLoading.value = false
  }
}

async function loadShowTimes() {
  const fallback = program.value?.showTime
    ? [{ id: 'program-main', showTime: program.value.showTime, name: '主场次', status: 1 }]
    : []

  try {
    const data = await programApi.listShowTimes(programId.value)
    const list = normalizeShowTimes(data)
    showTimes.value = list.length ? list : fallback
  } catch {
    // 新增场次接口尚未部署时不让页面整体失败，退回节目自身的 showTime。
    showTimes.value = fallback
  }

  if (!showTimes.value.some((item) => String(item.id) === String(selectedShowTimeId.value))) {
    selectedShowTimeId.value = showTimes.value[0]?.id ?? ''
  }
}

function normalizeShowTimes(data) {
  const rawList = Array.isArray(data)
    ? data
    : data?.records || data?.list || data?.showTimes || data?.sessions || []
  if (!Array.isArray(rawList)) {
    return []
  }

  return rawList
    .map((raw, index) => {
      const source = typeof raw === 'string' ? { showTime: raw } : raw || {}
      const showTime =
        source.showTime ||
        source.startTime ||
        source.sessionTime ||
        source.time ||
        source.showAt ||
        ''
      return {
        id: source.id ?? source.showTimeId ?? source.sessionId ?? index,
        showTime,
        name: source.name || source.sessionName || source.title || '',
        status: source.status === undefined ? 1 : Number(source.status)
      }
    })
    .filter((item) => Boolean(item.showTime))
}

function selectShowTime(showTime) {
  if (Number(showTime.status) === 0) {
    noticeMessage.value = '该场次已停售，请选择其他场次。'
    return
  }
  selectedShowTimeId.value = showTime.id
}

function showTimeLabel(showTime) {
  const time = formatDateTime(showTime.showTime)
  return showTime.name ? `${showTime.name} · ${time}` : time
}

async function loadSeatMap() {
  seatMap.value = null
  selectedSeatNos.value = []
  seatError.value = ''
  if (!currentCategory.value) {
    return
  }

  seatLoading.value = true
  try {
    const data = await programApi.getSeatMap(programId.value, currentCategory.value.id)
    if (data && Array.isArray(data.seats) && data.seats.length > 0) {
      seatMap.value = data
      seatMode.value = 'SPECIFIC'
    } else {
      seatMode.value = 'AUTO'
      seatError.value = '当前票档暂未开放可视化座位图，已切换为自动配座。'
    }
  } catch (error) {
    seatMode.value = 'AUTO'
    seatError.value = `${describeRequestError(
      error,
      '座位图加载失败'
    )} 可继续使用自动配座完成下单。`
  } finally {
    seatLoading.value = false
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

async function submitOrder() {
  actionError.value = ''
  noticeMessage.value = ''
  const validationMessage = validateOrder()
  if (validationMessage) {
    actionError.value = validationMessage
    return
  }

  submitting.value = true
  try {
    const payload = {
      programId: programId.value,
      categoryId: String(selectedCategoryId.value),
      quantity: quantity.value,
      // Jackson 可以把数字字符串反序列化为 Long，保留字符串才能避免雪花 ID 精度丢失。
      ticketUserIds: [...selectedTicketUserIds.value].map((id) => String(id)),
      clientToken: clientToken.value,
      seatMode: seatMode.value
    }
    if (seatMode.value === 'SPECIFIC') {
      payload.seatNos = [...selectedSeatNos.value]
    }

    const createdOrder = await orderApi.createOrder(payload)
    // 成功后才换 token：网络抖动重试时沿用旧 token，由后端幂等逻辑挡住重复订单。
    clientToken.value = createClientToken()
    await router.push({
      name: 'orders',
      query: createdOrder?.orderNumber ? { created: createdOrder.orderNumber } : {}
    })
  } catch (error) {
    actionError.value = describeRequestError(
      error,
      '下单失败，请检查票档余票与购票人信息后重试。'
    )
  } finally {
    submitting.value = false
  }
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

function currentCategoryLabel() {
  return currentCategory.value?.name || '未选择'
}

function currentSeatLabel() {
  if (seatMode.value === 'AUTO') {
    return '自动配座'
  }
  return selectedSeatNos.value.length ? selectedSeatNos.value.join('、') : '未选择'
}
</script>

<template>
  <section class="page-shell">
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
        <RouterLink class="btn btn-ghost" to="/programs">返回演出列表</RouterLink>
      </div>
    </div>

    <template v-else-if="program">
      <div class="detail-topbar">
        <RouterLink class="back-link" to="/programs"><span aria-hidden="true">←</span> 返回演出列表</RouterLink>
        <span
          class="status-pill"
          :class="program.status === 2 ? 'tone-muted' : 'tone-success'"
        >
          {{ program.status === 2 ? '已停售' : '在售' }}
        </span>
      </div>

      <div class="detail-hero">
        <div class="detail-poster">
          <span class="poster-fallback" aria-hidden="true">{{ program.title?.slice(0, 1) || '演' }}</span>
          <img
            v-if="program.posterUrl"
            :src="program.posterUrl"
            :alt="`${program.title} 海报`"
            @error="$event.currentTarget.hidden = true"
          />
        </div>

        <div class="detail-info">
          <p class="eyebrow">
            {{ program.cityName || '城市待定' }}
            <span class="dot-sep">·</span>
            {{ program.categoryName || '演出' }}
          </p>
          <h1>{{ program.title }}</h1>
          <p v-if="program.subtitle" class="detail-subtitle">{{ program.subtitle }}</p>
          <p v-if="program.description" class="detail-description">{{ program.description }}</p>

          <div class="detail-meta-grid">
            <div class="detail-meta-item">
              <span class="detail-meta-label">开演时间</span>
              <strong>{{ formatDateTime(program.showTime) }}</strong>
            </div>
            <div class="detail-meta-item">
              <span class="detail-meta-label">演出场馆</span>
              <strong>{{ program.venueName || '场馆待定' }}</strong>
            </div>
            <div class="detail-meta-item">
              <span class="detail-meta-label">票价区间</span>
              <strong>{{ formatPriceRange(program.minPrice, program.maxPrice) }}</strong>
            </div>
          </div>
        </div>
      </div>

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
          <section class="content-card">
            <div class="section-heading">
              <div>
                <p class="eyebrow">SESSION</p>
                <h2>选择场次</h2>
              </div>
              <span class="muted-text">请选择计划观看的场次</span>
            </div>
            <div v-if="showTimes.length" class="showtime-list">
              <button
                v-for="showTime in showTimes"
                :key="showTime.id"
                type="button"
                class="showtime-chip"
                :class="{
                  active: String(showTime.id) === String(selectedShowTimeId),
                  disabled: Number(showTime.status) === 0
                }"
                :disabled="Number(showTime.status) === 0"
                @click="selectShowTime(showTime)"
              >
                <span class="showtime-dot" aria-hidden="true"></span>
                {{ showTimeLabel(showTime) }}
                <small v-if="Number(showTime.status) === 0">已停售</small>
              </button>
            </div>
            <p v-else class="muted-text">场次信息待补充，将按节目开演时间安排。</p>
          </section>

          <section class="content-card">
            <div class="section-heading">
              <div>
                <p class="eyebrow">TICKETS</p>
                <h2>选择票档</h2>
              </div>
              <span class="muted-text">余票实时同步</span>
            </div>

            <div v-if="categories.length === 0" class="empty-inline">
              暂无可用票档，请稍后再试或联系主办方。
            </div>
            <div v-else class="category-list">
              <button
                v-for="category in categories"
                :key="category.id"
                type="button"
                class="category-card"
                :class="{
                  active: String(category.id) === String(selectedCategoryId),
                  disabled: Number(category.status) === 0 || Number(category.remainStock) <= 0
                }"
                :disabled="Number(category.status) === 0 || Number(category.remainStock) <= 0"
                @click="selectCategory(category)"
              >
                <span class="category-radio" aria-hidden="true"></span>
                <span class="category-main">
                  <strong>{{ category.name }}</strong>
                  <small>{{ Number(category.status) === 0 ? '已停售' : `剩余 ${category.remainStock ?? 0} 张` }}</small>
                </span>
                <span class="category-price">{{ formatMoney(category.price) }}</span>
              </button>
            </div>
          </section>

          <section class="content-card">
            <div class="section-heading">
              <div>
                <p class="eyebrow">SEATS</p>
                <h2>选择座位</h2>
              </div>
              <span v-if="currentCategory" class="muted-text">{{ currentCategory.name }}</span>
            </div>

            <div class="seat-mode-row">
              <button
                type="button"
                class="text-tab"
                :class="{ active: seatMode === 'SPECIFIC' }"
                :disabled="!seatMap"
                @click="setSeatMode('SPECIFIC')"
              >
                指定座位
              </button>
              <button
                type="button"
                class="text-tab"
                :class="{ active: seatMode === 'AUTO' }"
                @click="setSeatMode('AUTO')"
              >
                自动配座
              </button>
              <span class="seat-mode-hint">
                {{ seatMode === 'AUTO' ? '系统将优先安排同排连续座位。' : '点击未售座位进行选择。' }}
              </span>
            </div>

            <div v-if="seatLoading" class="seat-loading" aria-busy="true">
              正在加载座位图…
            </div>

            <div v-else-if="seatError" class="alert alert-warning" role="status">
              <span class="alert-mark">!</span>
              <span>{{ seatError }}</span>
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

          <section class="content-card">
            <div class="section-heading">
              <div>
                <p class="eyebrow">ATTENDEES</p>
                <h2>购票人</h2>
              </div>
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
        </div>

        <aside class="checkout-column">
          <div class="checkout-card">
            <p class="eyebrow">ORDER SUMMARY</p>
            <h2>订单确认</h2>

            <div class="summary-row">
              <span>票档</span>
              <strong>{{ currentCategoryLabel() }}</strong>
            </div>
            <div class="summary-row">
              <span>场次</span>
              <strong>{{ currentShowTime ? showTimeLabel(currentShowTime) : '待确认' }}</strong>
            </div>
            <div class="summary-row">
              <span>余票</span>
              <strong>{{ currentCategory ? `${availableStock} 张` : '—' }}</strong>
            </div>

            <div class="summary-row summary-row-align">
              <span>数量</span>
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

            <div class="summary-row">
              <span>座位</span>
              <strong>{{ currentSeatLabel() }}</strong>
            </div>
            <div class="summary-row">
              <span>购票人</span>
              <strong>{{ selectedTicketUserIds.length }} / {{ quantity }} 位</strong>
            </div>

            <div class="summary-divider"></div>
            <div class="summary-total">
              <span>合计</span>
              <strong>{{ formatMoney(totalAmount) }}</strong>
            </div>

            <button
              type="button"
              class="btn btn-primary btn-block btn-lg"
              :disabled="submitting || pageLoading || isSoldOut || !currentCategory"
              @click="submitOrder"
            >
              <span v-if="submitting" class="spinner spinner-small" aria-hidden="true"></span>
              {{ submitting ? '提交中…' : '提交订单' }}
            </button>
            <p class="checkout-hint">
              提交后请在订单页完成支付；待支付订单超时后会自动取消，具体时长以后端配置为准。
            </p>
          </div>
        </aside>
      </div>
    </template>
  </section>
</template>
