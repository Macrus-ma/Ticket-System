import { computed, reactive } from 'vue'
import { authApi } from '../api/auth'
import { ROLE_KEY, TOKEN_KEY, USER_KEY, clearAuthStorage } from '../api/http'

function readUser() {
  try {
    const raw = localStorage.getItem(USER_KEY)
    return raw ? JSON.parse(raw) : null
  } catch {
    return null
  }
}

/** 登录响应偶尔只有 token，此时从 JWT 的 role claim 兜底，避免刷新后管理员菜单消失。 */
function decodeTokenPayload(token) {
  if (!token) {
    return null
  }
  try {
    const payloadPart = token.split('.')[1]
    if (!payloadPart) {
      return null
    }
    const normalized = payloadPart.replace(/-/g, '+').replace(/_/g, '/')
    const padded = normalized.padEnd(normalized.length + ((4 - (normalized.length % 4)) % 4), '=')
    return JSON.parse(atob(padded))
  } catch {
    return null
  }
}

function decodeRoleFromToken(token) {
  const payload = decodeTokenPayload(token)
  return payload?.role || payload?.claims?.role || ''
}

/**
 * 本地过期 token 会让路由守卫误以为仍登录，进而把用户从 /login 弹回业务页；
 * 启动时直接丢弃过期 token，让 401 清理逻辑从干净状态开始。
 */
function readStoredToken() {
  try {
    const token = localStorage.getItem(TOKEN_KEY) || ''
    if (!token) {
      return ''
    }
    const payload = decodeTokenPayload(token)
    if (payload?.exp && Number(payload.exp) * 1000 <= Date.now()) {
      clearAuthStorage()
      return ''
    }
    return token
  } catch {
    return ''
  }
}

const storedToken = readStoredToken()

const state = reactive({
  token: storedToken,
  role: (() => {
    try {
      return localStorage.getItem(ROLE_KEY) || decodeRoleFromToken(storedToken) || 'USER'
    } catch {
      return 'USER'
    }
  })(),
  user: readUser()
})

const isLoggedIn = computed(() => Boolean(state.token))
const isAdmin = computed(() => String(state.role || '').toUpperCase() === 'ADMIN')
const displayName = computed(
  () => state.user?.nickName || state.user?.mobile || state.user?.email || '已登录用户'
)

function setSession(loginResult) {
  const token = loginResult?.token || loginResult?.accessToken || ''
  if (!token) {
    throw new Error('登录响应缺少 token，无法保存登录态。')
  }
  const user = loginResult?.user && typeof loginResult.user === 'object' ? loginResult.user : null
  const role = String(
    loginResult?.role || user?.role || decodeRoleFromToken(token) || 'USER'
  ).toUpperCase()

  state.token = token
  state.role = role
  state.user = user

  try {
    localStorage.setItem(TOKEN_KEY, token)
    localStorage.setItem(ROLE_KEY, role)
    if (user) {
      localStorage.setItem(USER_KEY, JSON.stringify(user))
    } else {
      localStorage.removeItem(USER_KEY)
    }
  } catch {
    // 存储失败不影响当前标签页使用，但刷新后会退出登录
  }

  return { token, role, user }
}

function clearSession() {
  clearAuthStorage()
  state.token = ''
  state.role = 'USER'
  state.user = null
}

async function logout() {
  try {
    if (state.token) {
      await authApi.logout()
    }
  } catch {
    // 服务端会话删除失败也要清本地，否则用户会卡在“退不出去”的状态里
  } finally {
    clearSession()
  }
}

export function useAuth() {
  return {
    state,
    isLoggedIn,
    isAdmin,
    displayName,
    setSession,
    clearSession,
    logout
  }
}
