import { API_BASE_URL, http } from './http'

export const notificationApi = {
  list({ page = 1, size = 10 } = {}) {
    return http.get('/notification/notifications', { query: { page, size } })
  },

  unreadCount() {
    return http.get('/notification/notifications/unread-count')
  },

  markRead(id) {
    return http.post(`/notification/notifications/${encodeURIComponent(id)}/read`, undefined)
  },

  markAllRead() {
    return http.post('/notification/notifications/read-all', undefined)
  },

  getPreferences() {
    return http.get('/notification/preferences')
  },

  updatePreferences(preferences) {
    return http.put('/notification/preferences', preferences)
  }
}

export function notificationStreamUrl() {
  return `${API_BASE_URL}/notification/notifications/stream`
}
