import { computed, reactive } from 'vue'
import { authApi } from '../api/auth'
import { clearAuthStorage, describeRequestError, isAuthenticationFailure } from '../api/http'

clearAuthStorage()

const state = reactive({ role: 'USER', user: null, sessionError: '' })
const isLoggedIn = computed(() => Boolean(state.user))
const isAdmin = computed(() => isLoggedIn.value && state.role === 'ADMIN')
const isChecker = computed(() => isLoggedIn.value && state.role === 'CHECKER')
const displayName = computed(() => state.user?.nickName || state.user?.nickname || '用户')

let initialized = false
let restoring

function setSession(user) {
  state.user = user
  state.role = user?.role || 'USER'
  state.sessionError = ''
  initialized = true
}

function restoreSession() {
  if (initialized) {
    return Promise.resolve()
  }
  if (!restoring) {
    restoring = authApi.me()
      .then(setSession)
      .catch(error => {
        if (isAuthenticationFailure(error)) {
          setSession(null)
          return
        }
        state.sessionError = describeRequestError(error, '暂时无法核对登录状态，请稍后重试。')
        throw error
      })
      .finally(() => { restoring = undefined })
  }
  return restoring
}

async function logout() {
  try {
    await authApi.logout()
  } catch (error) {
    if (!isAuthenticationFailure(error)) {
      throw error
    }
  }
  setSession(null)
}

export function useAuth() {
  return { state, isLoggedIn, isAdmin, isChecker, displayName, setSession, restoreSession, logout }
}
