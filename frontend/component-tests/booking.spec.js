import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { routeLocationKey, routerKey } from 'vue-router'
import { ApiRequestError } from '../src/api/http'
import { authApi } from '../src/api/auth'
import { orderApi } from '../src/api/order'
import { programApi } from '../src/api/program'
import { userApi } from '../src/api/user'
import { useAuth } from '../src/composables/useAuth'
import Login from '../src/views/Login.vue'
import ProgramDetail from '../src/views/ProgramDetail.vue'

enableAutoUnmount(afterEach)

const programId = '9007199254740993'
const buyerId = '9007199254740995'
const router = { replace: vi.fn(), push: vi.fn() }
const global = {
  provide: {
    [routeLocationKey]: { params: { id: programId }, query: {} },
    [routerKey]: router
  },
  stubs: { RouterLink: RouterLinkStub }
}

beforeEach(() => {
  vi.clearAllMocks()
  useAuth().setSession(null)
  vi.spyOn(authApi, 'getCaptcha').mockResolvedValue({ captchaId: 'c1', imageBase64: 'image' })
})

it('登录失败清空验证码并保留账号，格式错误时不提交', async () => {
  const login = vi.spyOn(authApi, 'login').mockRejectedValue(new Error('账号或密码错误'))
  const page = mount(Login, { global })
  await flushPromises()
  const account = page.get('input[type=tel]')
  await account.setValue('123')
  await page.get('form').trigger('submit')
  expect(page.get('[role=alert]').text()).toContain('手机号格式不正确')
  expect(login).not.toHaveBeenCalled()
  await account.setValue('13900000001')
  await page.get('#account-password').setValue('test-input')
  await page.get('#account-captcha').setValue('ABCD')
  await page.get('form').trigger('submit')
  await flushPromises()
  expect(login).toHaveBeenCalledWith(expect.objectContaining({ captchaCode: 'ABCD', captchaId: 'c1' }))
  expect(authApi.getCaptcha).toHaveBeenCalledTimes(2)
  expect(page.get('#account-captcha').element.value).toBe('')
  expect(account.element.value).toBe('13900000001')
  expect(router.replace).not.toHaveBeenCalled()
  expect(useAuth().isLoggedIn.value).toBe(false)
})

async function mountBooking() {
  useAuth().setSession({ role: 'USER' })
  vi.stubGlobal('IntersectionObserver', class {
    observe() {}
    disconnect() {}
  })
  vi.spyOn(programApi, 'getProgram').mockResolvedValue({ id: programId, title: '演出', status: 1 })
  vi.spyOn(programApi, 'listShowTimes').mockResolvedValue([{ id: '3001', status: 1 }])
  vi.spyOn(programApi, 'listTicketCategories').mockResolvedValue([
    { id: '2001', status: 1, remainStock: 1, price: 99 },
    { id: '2002', status: 1, remainStock: 0, price: 120 },
    { id: '2003', status: 1, remainStock: 1, price: 180 }
  ])
  vi.spyOn(programApi, 'getSeatMap').mockResolvedValue({ seats: [] })
  vi.spyOn(userApi, 'listTicketUsers').mockResolvedValue([{ id: buyerId, name: '测试购票人' }])
  const page = mount(ProgramDetail, { global })
  await flushPromises()
  await page.get('.buyer-card input').setValue(true)
  return page
}

it('验证码过期再试复用同一个订单凭据，雪花 ID 不丢精度', async () => {
  const create = vi.spyOn(orderApi, 'createOrder')
    .mockRejectedValueOnce({ code: 42901 })
    .mockRejectedValueOnce({ code: 40104 })
    .mockResolvedValueOnce({ orderNumber: '1234' })
  const page = await mountBooking()
  await page.get('.btn-lg').trigger('click')
  await flushPromises()
  for (const code of ['ABCD', 'WXYZ']) {
    const input = page.get('.modal-backdrop input')
    await input.setValue(code)
    await input.trigger('keyup.enter')
    await flushPromises()
    if (code === 'ABCD') expect(page.text()).toContain('验证码错误或已过期')
  }
  expect(create).toHaveBeenCalledTimes(3)
  const [first, retry, last] = create.mock.calls.map(([payload]) => payload)
  expect(first).toMatchObject({ programId, ticketUserIds: [buyerId], seatMode: 'AUTO' })
  expect(first.clientToken).toBeTruthy()
  expect(retry).toEqual({ ...first, captchaId: 'c1', captchaCode: 'ABCD' })
  expect(last).toEqual({ ...first, captchaId: 'c1', captchaCode: 'WXYZ' })
  expect(router.push).toHaveBeenCalledWith({ name: 'orders', query: { created: '1234' } })
})

it('请求进行中禁止重复下单，网络重试复用凭据，改票档后更换凭据', async () => {
  const first = Promise.withResolvers()
  const create = vi.spyOn(orderApi, 'createOrder').mockReturnValueOnce(first.promise)
    .mockRejectedValue(new Error('连接中断'))
  const page = await mountBooking()
  const submit = page.get('.btn-lg')
  const categories = page.findAll('.category-card')
  expect(categories[1].element.disabled).toBe(true)
  await submit.trigger('click')
  expect(submit.element.disabled).toBe(true)
  await submit.trigger('click')
  expect(create).toHaveBeenCalledTimes(1)
  first.reject(new Error('连接中断'))
  await flushPromises()
  await submit.trigger('click')
  await flushPromises()
  await categories[2].trigger('click')
  await flushPromises()
  await submit.trigger('click')
  await flushPromises()
  const [original, retry, changed] = create.mock.calls.map(([payload]) => payload)
  expect(retry).toEqual(original)
  expect(changed.categoryId).toBe('2003')
  expect(changed.clientToken).not.toBe(original.clientToken)
  expect(router.push).not.toHaveBeenCalled()
})

it('下单超时只补发一次，同一请求恢复原订单，等待时禁止双击', async () => {
  const initial = Promise.withResolvers()
  const create = vi.spyOn(orderApi, 'createOrder').mockReturnValueOnce(initial.promise)
    .mockResolvedValueOnce({ orderNumber: '7654' })
  const page = await mountBooking()
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
  try {
    const submit = page.get('.btn-lg')
    await submit.trigger('click')
    await vi.advanceTimersByTimeAsync(3100)
    expect(submit.text()).toContain('正在确认订单')
    expect(create).toHaveBeenCalledTimes(1)
    initial.reject(new ApiRequestError('超时', { cause: new DOMException('timeout', 'TimeoutError') }))
    await vi.advanceTimersByTimeAsync(10)
    expect(submit.text()).toContain('正在重试原订单')
    expect(submit.element.disabled).toBe(true)
    await vi.advanceTimersByTimeAsync(1600)
    expect(create).toHaveBeenCalledTimes(2)
    expect(create.mock.calls[1][0]).toEqual(create.mock.calls[0][0])
    expect(create.mock.calls[1][1]).not.toBe(create.mock.calls[0][1])
    expect(router.push).toHaveBeenCalledWith({ name: 'orders', query: { created: '7654' } })
  } finally {
    vi.useRealTimers()
  }
})

it('连续两次网关超时后停止重试，提示核对订单', async () => {
  const create = vi.spyOn(orderApi, 'createOrder').mockRejectedValue(new ApiRequestError('超时', { status: 504 }))
  const page = await mountBooking()
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
  try {
    await page.get('.btn-lg').trigger('click')
    await vi.advanceTimersByTimeAsync(65000)
    expect(create).toHaveBeenCalledTimes(2)
    expect(page.text()).toContain('暂未确认下单结果')
    expect(router.push).not.toHaveBeenCalled()
  } finally {
    vi.useRealTimers()
  }
})

it('售罄时不自动重试', async () => {
  const create = vi.spyOn(orderApi, 'createOrder').mockRejectedValue(
    new ApiRequestError('余票不足', { status: 200, code: 40903 })
  )
  const page = await mountBooking()
  await page.get('.btn-lg').trigger('click')
  await flushPromises()
  expect(page.text()).toContain('余票不足')
  expect(create).toHaveBeenCalledTimes(1)
})
