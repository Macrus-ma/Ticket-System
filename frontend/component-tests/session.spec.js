import { expect, it, vi } from 'vitest'
import { authApi } from '../src/api/auth'
import { useAuth } from '../src/composables/useAuth'

it('会话恢复复用请求，服务异常后可重试，失效的会话清除管理权限', async () => {
  const auth = useAuth()
  const me = vi.spyOn(authApi, 'me')
    .mockRejectedValueOnce({ status: 503, message: '会话服务暂不可用' })
    .mockResolvedValueOnce({ role: 'ADMIN' })
  const first = auth.restoreSession()
  expect(auth.restoreSession()).toBe(first)
  await expect(first).rejects.toMatchObject({ status: 503 })
  expect(auth.state.sessionError).toBeTruthy()
  await auth.restoreSession()
  expect(me).toHaveBeenCalledTimes(2)
  expect(auth.isAdmin.value).toBe(true)
  expect(auth.state.sessionError).toBe('')
  vi.spyOn(authApi, 'logout').mockRejectedValueOnce({ status: 401 })
  await auth.logout()
  expect(auth.isLoggedIn.value).toBe(false)
  expect(auth.isAdmin.value).toBe(false)
})
