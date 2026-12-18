const dateTimeFormatter = new Intl.DateTimeFormat('zh-CN', {
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false
})

/**
 * 后端 LocalDateTime 不带时区，直接按本地时间展示；带时区的 ISO 字符串也交给 Date 处理。
 */
export function formatDateTime(value) {
  if (!value) {
    return '—'
  }
  const date = value instanceof Date ? value : new Date(String(value).replace(' ', 'T'))
  if (Number.isNaN(date.getTime())) {
    return String(value)
  }
  return dateTimeFormatter.format(date)
}

function toFiniteNumber(value) {
  if (value === null || value === undefined || value === '') {
    return null
  }
  const number = Number(value)
  return Number.isFinite(number) ? number : null
}

export function formatMoney(value, { compact = false } = {}) {
  const amount = toFiniteNumber(value)
  if (amount === null) {
    return '¥—'
  }
  return `¥${compact && Number.isInteger(amount) ? amount : amount.toFixed(2)}`
}

export function formatPriceRange(minPrice, maxPrice, { compact = false } = {}) {
  const money = amount => formatMoney(amount, { compact })
  const min = toFiniteNumber(minPrice)
  const max = toFiniteNumber(maxPrice)
  if (min === null && max === null) {
    return '价格待定'
  }
  if (min === null) {
    return money(max)
  }
  if (max === null || Math.abs(max - min) < 0.001) {
    return `${money(min)} 起`
  }
  return `${money(min)} - ${money(max)}`
}

export const ORDER_STATUS_OPTIONS = [
  { value: null, label: '全部' },
  { value: 1, label: '待支付' },
  { value: 2, label: '已取消' },
  { value: 3, label: '已支付' },
  { value: 4, label: '已退款' },
  { value: 5, label: '部分退款' }
]

export function orderStatusMeta(status) {
  switch (Number(status)) {
    case 1:
      return { label: '待支付', tone: 'warning' }
    case 2:
      return { label: '已取消', tone: 'muted' }
    case 3:
      return { label: '已支付', tone: 'success' }
    case 4:
      return { label: '已退款', tone: 'info' }
    case 5:
      return { label: '部分退款', tone: 'warning' }
    default:
      return { label: '未知状态', tone: 'muted' }
  }
}

export const TICKET_STATUS_OPTIONS = [
  { value: null, label: '全部' },
  { value: 1, label: '可入场' },
  { value: 2, label: '已核销' },
  { value: 3, label: '退款中' },
  { value: 4, label: '已退款' },
  { value: 5, label: '改签处理中' }
]

export function ticketStatusMeta(status) {
  switch (Number(status)) {
    case 1:
      return { label: '可入场', tone: 'success' }
    case 2:
      return { label: '已核销', tone: 'muted' }
    case 3:
      return { label: '退款中', tone: 'warning' }
    case 4:
      return { label: '已退款', tone: 'info' }
    case 5:
      return { label: '改签处理中', tone: 'warning' }
    default:
      return { label: '未知状态', tone: 'muted' }
  }
}

export function programStatusMeta(status) {
  return Number(status) === 2
    ? { label: '已停售', tone: 'muted' }
    : { label: '在售', tone: 'success' }
}

export function toDateTimeInputValue(value) {
  if (!value) {
    return ''
  }
  const text = String(value).replace(' ', 'T')
  return text.length >= 16 ? text.slice(0, 16) : text
}

export function normalizeDateTimeForApi(value) {
  if (!value) {
    return null
  }
  const text = String(value)
  // LocalDateTime 需要秒；datetime-local 默认只到分钟。
  if (/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/.test(text)) {
    return `${text}:00`
  }
  return text
}
