import { computed, reactive } from 'vue'
import { authApi } from '../api/auth'
import { clearAuthStorage } from '../api/http'

clearAuthStorage()

const state = reactive({ role: 'USER', user: null })
const isLoggedIn = computed(() => Boolean(state.user))
const isAdmin = computed(() => isLoggedIn.value && state.role === 'ADMIN')
const displayName = computed(() => state.user?.nickName || state.user?.nickname || '用户')

let initialized = false
let restoring

function setSession(user) {
  state.user = user
  state.role = user?.role || 'USER'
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
        if (error.status === 401 || error.code === 40100 || error.code === 40101) {
          setSession(null)
        }
      })
      .finally(() => { restoring = undefined })
  }
  return restoring
}

async function logout() {
  try {
    await authApi.logout()
  } catch (error) {
    if (error.status !== 401 && error.code !== 40100 && error.code !== 40101) {
      throw error
    }
  }
  setSession(null)
}

export function useAuth() {
  return { state, isLoggedIn, isAdmin, displayName, setSession, restoreSession, logout }
}
