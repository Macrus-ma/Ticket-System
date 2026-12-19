<script setup>
import { Bell, CheckCheck } from '@lucide/vue'
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { describeRequestError } from '../api/http'
import { notificationApi } from '../api/notification'
import { useNotifications } from '../composables/useNotifications'
import { formatDateTime } from '../utils/format'

const { state: notificationState, refreshUnread } = useNotifications()

const notifications = ref([])
const loading = ref(true)
const listError = ref('')
const actionError = ref('')
const noticeMessage = ref('')
const preferenceError = ref('')
const preferencesLoading = ref(true)
const preferencesSaving = ref(false)
const preferences = reactive({ emailEnabled: true, smsEnabled: true })
const markingAll = ref(false)
const markingId = ref('')
const pageInfo = reactive({ page: 1, size: 10, total: 0 })

let listRequest = 0

const totalPages = computed(() => Math.max(1, Math.ceil(pageInfo.total / pageInfo.size)))
const hasPagination = computed(() => pageInfo.total > pageInfo.size)
const hasUnread = computed(
  () => notificationState.unreadCount > 0 || notifications.value.some(notification => !notification.read)
)
const visiblePages = computed(() => {
  const total = totalPages.value
  const current = pageInfo.page
  const windowSize = 5
  let start = Math.max(1, current - Math.floor(windowSize / 2))
  const end = Math.min(total, start + windowSize - 1)
  start = Math.max(1, end - windowSize + 1)
  return Array.from({ length: end - start + 1 }, (_, index) => start + index)
})

const typeLabels = {
  TICKET_ISSUED: '出票通知',
  TICKET_REFUNDED: '退款通知',
  TICKET_CHANGED: '改签通知'
}

function typeLabel(type) {
  return typeLabels[type] || '系统通知'
}

onMounted(() => {
  loadNotifications()
  loadPreferences()
})

onBeforeUnmount(() => {
  listRequest += 1
})

async function loadNotifications() {
  const currentRequest = ++listRequest
  loading.value = true
  listError.value = ''
  try {
    const data = await notificationApi.list({
      page: pageInfo.page,
      size: pageInfo.size
    })
    if (currentRequest !== listRequest) return
    notifications.value = Array.isArray(data?.records) ? data.records : []
    pageInfo.total = Number(data?.total) || 0
    pageInfo.page = Number(data?.page) || pageInfo.page
  } catch (error) {
    if (currentRequest !== listRequest) return
    notifications.value = []
    pageInfo.total = 0
    listError.value = describeRequestError(error, '暂时无法读取通知，请稍后重试。')
  } finally {
    if (currentRequest === listRequest) loading.value = false
  }
}

async function reloadAll() {
  await loadNotifications()
  refreshUnread().catch(() => {})
}

async function loadPreferences() {
  preferencesLoading.value = true
  preferenceError.value = ''
  try {
    const data = await notificationApi.getPreferences()
    preferences.emailEnabled = Boolean(data?.emailEnabled)
    preferences.smsEnabled = Boolean(data?.smsEnabled)
  } catch (error) {
    preferenceError.value = describeRequestError(error, '暂时无法读取通知偏好，请稍后重试。')
  } finally {
    preferencesLoading.value = false
  }
}

async function savePreferences() {
  if (preferencesLoading.value || preferencesSaving.value) return
  preferencesSaving.value = true
  preferenceError.value = ''
  noticeMessage.value = ''
  try {
    const data = await notificationApi.updatePreferences({
      emailEnabled: preferences.emailEnabled,
      smsEnabled: preferences.smsEnabled
    })
    preferences.emailEnabled = Boolean(data?.emailEnabled)
    preferences.smsEnabled = Boolean(data?.smsEnabled)
    noticeMessage.value = '站外通知偏好已保存，之后产生的新通知按此设置投递。'
  } catch (error) {
    preferenceError.value = describeRequestError(error, '保存通知偏好失败，请稍后重试。')
  } finally {
    preferencesSaving.value = false
  }
}

function goToPage(page) {
  if (page < 1 || page > totalPages.value || page === pageInfo.page || loading.value) {
    return
  }
  pageInfo.page = page
  loadNotifications()
}

async function markRead(notification) {
  if (notification.read || markingId.value) return
  actionError.value = ''
  noticeMessage.value = ''
  markingId.value = notification.id
  try {
    await notificationApi.markRead(notification.id)
    notification.read = true
    noticeMessage.value = '已标记为已读。'
    await refreshUnread().catch(() => {})
  } catch (error) {
    actionError.value = describeRequestError(error, '标记已读失败，请稍后重试。')
  } finally {
    markingId.value = ''
  }
}

async function markAllRead() {
  if (markingAll.value || notificationState.unreadCount === 0) return
  actionError.value = ''
  noticeMessage.value = ''
  markingAll.value = true
  try {
    const count = await notificationApi.markAllRead()
    notifications.value.forEach((notification) => {
      notification.read = true
    })
    noticeMessage.value = `已标记 ${Number(count) || 0} 条通知为已读。`
    await refreshUnread().catch(() => {})
  } catch (error) {
    actionError.value = describeRequestError(error, '全部标记已读失败，请稍后重试。')
  } finally {
    markingAll.value = false
  }
}
</script>

<template>
  <section class="page-shell notification-page">
    <div class="page-hero">
      <div>
        <h1><Bell :size="30" />通知中心</h1>
        <p class="page-lead">出票、退款与改签结果会在这里实时提醒，未读数由服务端 SSE 推送。</p>
      </div>
    </div>

    <div v-if="noticeMessage" class="alert alert-success" role="status">
      <span class="alert-mark">✓</span>
      <span>{{ noticeMessage }}</span>
      <button type="button" class="alert-close" aria-label="关闭提示" @click="noticeMessage = ''">×</button>
    </div>
    <div v-if="actionError" class="alert alert-error" role="alert">
      <span class="alert-mark">!</span>
      <span>{{ actionError }}</span>
      <button type="button" class="alert-close" aria-label="关闭提示" @click="actionError = ''">×</button>
    </div>

    <section class="notification-preferences" aria-labelledby="notification-preferences-title">
      <div class="notification-preferences-head">
        <div>
          <h2 id="notification-preferences-title">站外通知偏好</h2>
          <p>站内信始终接收；邮件和短信开关只影响之后产生的新通知。</p>
        </div>
        <span v-if="preferencesLoading" class="notification-preferences-state">读取中…</span>
      </div>
      <form class="notification-preferences-form" @submit.prevent="savePreferences">
        <label class="preference-check">
          <input v-model="preferences.emailEnabled" type="checkbox" :disabled="preferencesLoading || preferencesSaving">
          <span>邮件通知</span>
        </label>
        <label class="preference-check">
          <input v-model="preferences.smsEnabled" type="checkbox" :disabled="preferencesLoading || preferencesSaving">
          <span>短信通知</span>
        </label>
        <button type="submit" class="btn btn-primary btn-sm" :disabled="preferencesLoading || preferencesSaving">
          {{ preferencesSaving ? '保存中…' : '保存偏好' }}
        </button>
      </form>
      <p v-if="preferenceError" class="preference-error" role="alert">{{ preferenceError }}</p>
    </section>

    <div class="notification-toolbar">
      <span role="status">
        共 {{ pageInfo.total }} 条通知
        <template v-if="notificationState.unreadCount > 0">
          · {{ notificationState.unreadCount }} 条未读
        </template>
      </span>
      <div class="notification-toolbar-actions">
        <button
          type="button"
          class="btn btn-ghost btn-sm"
          :disabled="loading"
          @click="reloadAll"
        >
          刷新
        </button>
        <button
          type="button"
          class="btn btn-primary btn-sm"
          :disabled="!hasUnread || markingAll"
          @click="markAllRead"
        >
          <CheckCheck :size="16" />
          {{ markingAll ? '处理中…' : '全部标为已读' }}
        </button>
      </div>
    </div>

    <div v-if="loading" class="order-list" aria-busy="true">
      <div v-for="index in 3" :key="index" class="order-card skeleton-order">
        <div class="skeleton skeleton-line skeleton-line-short"></div>
        <div class="skeleton skeleton-line"></div>
        <div class="skeleton skeleton-line skeleton-line-medium"></div>
      </div>
    </div>

    <div v-else-if="listError" class="state-block state-block-error" role="alert">
      <h2>通知加载失败</h2>
      <p>{{ listError }}</p>
      <button type="button" class="btn btn-primary" @click="loadNotifications">重试</button>
    </div>

    <div v-else-if="notifications.length === 0" class="state-block">
      <Bell class="empty-icon" :size="44" />
      <h2>暂时没有通知</h2>
      <p>支付成功、退款或改签完成后，相关结果会自动出现在这里。</p>
      <RouterLink class="btn btn-ghost" to="/orders">查看我的订单</RouterLink>
    </div>

    <div v-else class="order-list">
      <article
        v-for="notification in notifications"
        :key="notification.id"
        class="order-card notification-card"
        :class="{ unread: !notification.read }"
      >
        <div class="order-card-head">
          <div class="order-heading">
            <p class="order-number">
              <span v-if="!notification.read" class="unread-dot" aria-hidden="true"></span>
              {{ typeLabel(notification.type) }}
              <template v-if="notification.orderNumber">
                · 订单 {{ notification.orderNumber }}
              </template>
            </p>
            <h2>{{ notification.title }}</h2>
            <p class="order-subline">
              {{ formatDateTime(notification.occurredAt || notification.createTime) }}
            </p>
          </div>
          <span class="status-pill" :class="notification.read ? 'tone-muted' : 'tone-warning'">
            {{ notification.read ? '已读' : '未读' }}
          </span>
        </div>

        <p class="notification-content">{{ notification.content }}</p>

        <div v-if="!notification.read" class="order-card-actions">
          <button
            type="button"
            class="btn btn-ghost btn-sm"
            :disabled="markingId === notification.id"
            @click="markRead(notification)"
          >
            {{ markingId === notification.id ? '处理中…' : '标为已读' }}
          </button>
        </div>
      </article>
    </div>

    <nav v-if="hasPagination" class="pagination" aria-label="通知分页">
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
  </section>
</template>

<style scoped>
.notification-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
  margin: 18px 0;
  color: var(--muted);
}

.notification-preferences {
  margin-top: 18px;
  padding: 16px 18px;
  border: 1px solid var(--line);
  border-radius: 14px;
  background: var(--surface, #fff);
}

.notification-preferences-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.notification-preferences h2 {
  margin: 0 0 4px;
  font-size: 16px;
}

.notification-preferences p {
  margin: 0;
  color: var(--muted);
  line-height: 1.6;
}

.notification-preferences-state {
  color: var(--muted);
  font-size: 13px;
  white-space: nowrap;
}

.notification-preferences-form {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 14px;
  margin-top: 14px;
}

.preference-check {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--ink-soft);
  cursor: pointer;
}

.preference-check input {
  width: 16px;
  height: 16px;
  accent-color: var(--primary);
}

.preference-error {
  margin-top: 12px !important;
  color: #b91c1c !important;
}

.notification-toolbar-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.notification-card.unread {
  border-color: #d9ccff;
  box-shadow: 0 8px 22px rgb(103 56 238 / 8%);
}

.unread-dot {
  display: inline-block;
  width: 8px;
  height: 8px;
  margin-right: 6px;
  border-radius: 50%;
  background: var(--primary);
  vertical-align: 1px;
}

.notification-content {
  margin: 14px 0 0;
  color: var(--ink-soft);
  line-height: 1.8;
  overflow-wrap: anywhere;
  white-space: pre-wrap;
}

.notification-card .order-number {
  font-family: var(--font-sans);
  font-size: 13px;
}
</style>
