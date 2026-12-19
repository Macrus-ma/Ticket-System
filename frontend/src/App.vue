<script setup>
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { Bell, Search, Sparkles, UserRound, X } from '@lucide/vue'
import { RouterLink, RouterView, useRoute, useRouter } from 'vue-router'
import { useAuth } from './composables/useAuth'
import { useNotifications } from './composables/useNotifications'
import { describeRequestError } from './api/http'

const route = useRoute()
const router = useRouter()
const { state, isLoggedIn, isAdmin, isChecker, displayName, logout } = useAuth()
const { state: notificationState, connect: connectNotifications, disconnect: disconnectNotifications } =
  useNotifications()

const userInitial = computed(() => {
  const name = displayName.value || 'U'
  return name.slice(0, 1).toUpperCase()
})

const keyword = ref('')
const searchOpen = ref(false)
const searchInput = ref(null)

async function toggleSearch() {
  searchOpen.value = !searchOpen.value
  if (searchOpen.value) {
    await nextTick()
    searchInput.value?.focus()
  }
}

watch(() => route.fullPath, () => {
  searchOpen.value = false
  keyword.value = route.name === 'programs' && typeof route.query.keyword === 'string'
    ? route.query.keyword.trim().slice(0, 100)
    : ''
}, { immediate: true })

async function searchPrograms() {
  const { categoryId, cityId, sort } = route.name === 'programs' ? route.query : {}
  searchOpen.value = false
  await router.push({
    name: 'programs',
    query: { categoryId, cityId, sort, keyword: keyword.value.trim() || undefined }
  })
  window.scrollTo({ top: 0 })
}

const logoutError = ref('')
const loggingOut = ref(false)

watch(isLoggedIn, (loggedIn) => {
  if (loggedIn) {
    connectNotifications()
  } else {
    disconnectNotifications()
  }
}, { immediate: true })

onBeforeUnmount(disconnectNotifications)

async function handleLogout() {
  logoutError.value = ''
  loggingOut.value = true
  try {
    await logout()
    await router.push({ name: 'programs' })
  } catch (error) {
    logoutError.value = describeRequestError(error, '退出失败，请稍后重试。')
  } finally {
    loggingOut.value = false
  }
}
</script>

<template>
  <div class="app-shell">
    <a class="skip-link" href="#main-content">跳到主要内容</a>

    <header class="topbar">
      <div class="topbar-inner">
        <RouterLink class="brand" to="/programs" aria-label="票务中心首页">
          <img src="/ticket.svg" alt="" width="42" height="40" />
          票务中心
        </RouterLink>

        <nav class="main-nav" aria-label="主导航">
          <RouterLink to="/programs" class="nav-link" :class="{ 'nav-current': route.name === 'program-detail' }">
            发现演出
          </RouterLink>
          <RouterLink to="/orders" class="nav-link">我的订单</RouterLink>
          <RouterLink to="/tickets" class="nav-link">我的票夹</RouterLink>
          <RouterLink to="/ai-chat" class="nav-link"><Sparkles :size="17" />AI 助手</RouterLink>
          <RouterLink v-if="isAdmin" to="/admin" class="nav-link">管理后台</RouterLink>
          <RouterLink v-if="isAdmin" to="/admin/tickets" class="nav-link">票务管理</RouterLink>
          <RouterLink v-if="isAdmin" to="/admin/knowledge" class="nav-link">知识库管理</RouterLink>
          <RouterLink v-if="isAdmin || isChecker" to="/checker" class="nav-link">核销台</RouterLink>
          <RouterLink v-if="isAdmin" to="/monitor" class="nav-link">监控中心</RouterLink>
          <RouterLink v-if="isAdmin" to="/admin/pay-reconcile" class="nav-link">支付对账</RouterLink>
        </nav>

        <form id="nav-search" class="nav-search" :class="{ expanded: searchOpen }" role="search" aria-label="搜索演出" @submit.prevent="searchPrograms">
          <button type="submit" aria-label="搜索"><Search :size="19" /></button>
          <input ref="searchInput" v-model="keyword" aria-label="演出关键词" type="search" maxlength="100" placeholder="搜索演出、场馆或城市" />
          <button v-if="keyword" type="button" aria-label="清空搜索" @click="keyword = ''; searchPrograms()">
            <X :size="16" />
          </button>
        </form>

        <div class="account-area">
          <button
            class="search-toggle" type="button" aria-controls="nav-search"
            :aria-label="searchOpen ? '收起搜索' : '展开搜索'" :aria-expanded="searchOpen"
            @click="toggleSearch"
          >
            <X v-if="searchOpen" :size="20" />
            <Search v-else :size="20" />
          </button>
          <template v-if="isLoggedIn">
            <RouterLink
              :to="{ name: 'notifications' }"
              class="notification-entry"
              :aria-label="notificationState.unreadCount > 0
                ? `通知中心，${notificationState.unreadCount} 条未读`
                : '通知中心'"
              :title="notificationState.unreadCount > 0
                ? `${notificationState.unreadCount} 条未读通知`
                : '通知中心'"
            >
              <Bell :size="18" />
              <span v-if="notificationState.unreadCount > 0" class="notification-badge">
                {{ notificationState.unreadCount > 99 ? '99+' : notificationState.unreadCount }}
              </span>
            </RouterLink>
            <span class="avatar" aria-hidden="true">{{ userInitial }}</span>
            <span class="account-name" :title="displayName">{{ displayName }}</span>
            <span v-if="isAdmin" class="role-chip">管理员</span>
            <span v-else-if="isChecker" class="role-chip">核销员</span>
            <button type="button" class="btn btn-ghost btn-sm" :disabled="loggingOut" @click="handleLogout">
              {{ loggingOut ? '退出中…' : '退出' }}
            </button>
          </template>
          <template v-else>
            <RouterLink v-if="route.name !== 'login'" class="btn btn-primary login-entry" to="/login">
              <UserRound :size="17" />登录 / 注册
            </RouterLink>
          </template>
        </div>
      </div>
    </header>

    <main id="main-content" class="app-main" tabindex="-1">
      <p v-if="state.sessionError" class="app-notice alert alert-error" role="alert">{{ state.sessionError }}</p>
      <p v-if="logoutError" class="app-notice alert alert-error" role="alert">{{ logoutError }}</p>
      <RouterView :key="route.path" />
    </main>

    <footer class="site-footer">
      <span>票务中心</span>
      <span>演出购票演示平台</span>
    </footer>
  </div>
</template>
