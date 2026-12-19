import { reactive } from 'vue'
import { describeRequestError } from '../api/http'
import { notificationApi, notificationStreamUrl } from '../api/notification'

const state = reactive({
  unreadCount: 0,
  connected: false,
  error: ''
})

let source = null

function normalizeCount(value) {
  const count = Number(value)
  return Number.isFinite(count) && count > 0 ? Math.floor(count) : 0
}

async function refreshUnread() {
  try {
    const data = await notificationApi.unreadCount()
    state.unreadCount = normalizeCount(data?.count)
    state.error = ''
  } catch (error) {
    state.error = describeRequestError(error, '暂时无法读取未读通知数，请稍后重试。')
    throw error
  }
}

function connect() {
  if (typeof EventSource === 'undefined') {
    state.error = '当前浏览器不支持实时通知，请刷新页面重试。'
    return
  }
  if (source) {
    return
  }
  source = new EventSource(notificationStreamUrl(), { withCredentials: true })
  source.addEventListener('unread', (event) => {
    state.unreadCount = normalizeCount(event.data)
    state.connected = true
    state.error = ''
  })
  source.onopen = () => {
    state.connected = true
    state.error = ''
  }
  source.onerror = () => {
    state.connected = false
    // 浏览器还会自动重连；只有连接彻底关闭时才回退查一次，确认登录态是否仍有效。
    if (source && source.readyState === EventSource.CLOSED) {
      refreshUnread().catch(() => {})
    }
  }
  refreshUnread().catch(() => {})
}

function disconnect() {
  source?.close()
  source = null
  state.unreadCount = 0
  state.connected = false
  state.error = ''
}

export function useNotifications() {
  return { state, connect, disconnect, refreshUnread }
}
