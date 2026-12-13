<script setup>
import { computed, ref, watch } from 'vue'
import { RouterLink, RouterView, useRoute, useRouter } from 'vue-router'
import { useAuth } from './composables/useAuth'
import { describeRequestError } from './api/http'

const route = useRoute()
const router = useRouter()
const { isLoggedIn, isAdmin, displayName, logout } = useAuth()

const showChatLink = computed(() => isLoggedIn.value)
const userInitial = computed(() => {
  const name = displayName.value || 'U'
  return name.slice(0, 1).toUpperCase()
})

const logoutError = ref('')
const loggingOut = ref(false)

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

// 路由切换后回到页首，长列表进详情时不会停在页面中间。
watch(
  () => route.fullPath,
  () => window.scrollTo({ top: 0, behavior: 'auto' })
)
</script>

<template>
  <div class="app-shell">
    <a class="skip-link" href="#main-content">跳到主要内容</a>

    <header class="topbar">
      <div class="topbar-inner">
        <RouterLink class="brand" to="/programs" aria-label="票务中心首页">
          <span class="brand-mark" aria-hidden="true">T</span>
          <span class="brand-copy">
            <strong>票务中心</strong>
            <small>TICKET SYSTEM</small>
          </span>
        </RouterLink>

        <nav class="main-nav" aria-label="主导航">
          <RouterLink to="/programs" class="nav-link">演出</RouterLink>
          <RouterLink v-if="isLoggedIn" to="/orders" class="nav-link">我的订单</RouterLink>
          <RouterLink v-if="showChatLink" to="/ai-chat" class="nav-link">AI 助手</RouterLink>
          <RouterLink v-if="isAdmin" to="/admin" class="nav-link">管理后台</RouterLink>
          <RouterLink v-if="isAdmin" to="/monitor" class="nav-link">监控中心</RouterLink>
        </nav>

        <div class="account-area">
          <template v-if="isLoggedIn">
            <span class="avatar" aria-hidden="true">{{ userInitial }}</span>
            <span class="account-name" :title="displayName">{{ displayName }}</span>
            <span v-if="isAdmin" class="role-chip">ADMIN</span>
            <button type="button" class="btn btn-ghost btn-sm"  :disabled="loggingOut" @click="handleLogout">退出</button>
          </template>
          <template v-else>
            <RouterLink class="btn btn-primary btn-sm" to="/login">登录 / 注册</RouterLink>
          </template>
        </div>
      </div>
    </header>

    <main id="main-content" class="app-main">
      <p v-if="logoutError" role="alert">{{ logoutError }}</p>
      <RouterView />
    </main>

    <footer class="site-footer">
      <span>票务 + AI Agent 微服务演示前端</span>
      <span class="footer-sep">·</span>
      <span>网关 /api → localhost:8080</span>
    </footer>
  </div>
</template>
