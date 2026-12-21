import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { useAuth } from '../src/composables/useAuth'
import { agentApi } from '../src/api/agent'
import AiChat from '../src/views/AiChat.vue'

enableAutoUnmount(afterEach)

beforeEach(() => {
  useAuth().setSession({ role: 'USER' })
  vi.spyOn(agentApi, 'listModels').mockResolvedValue([])
  vi.spyOn(agentApi, 'listPreferences').mockResolvedValue([])
  vi.spyOn(agentApi, 'getMcpStatus').mockResolvedValue({})
})

async function send(page, message) {
  await page.get('.chat-composer textarea').setValue(message)
  await page.get('.chat-composer').trigger('submit')
  await flushPromises()
}

it('逐段展示回复，流式中断后保留已收到内容且能在原会话重试', async () => {
  const stream = vi.spyOn(agentApi, 'streamChat')
    .mockImplementationOnce(async ({ onMessage, onDone }) => {
      onMessage('前段')
      onMessage('后段')
      onDone({ chatId: 'chat', traceId: 'trace' })
    })
    .mockImplementationOnce(async ({ onMessage }) => {
      onMessage('未完成片段')
      throw new Error('服务中断')
    })
    .mockImplementationOnce(async ({ onDone }) => onDone({ answer: '重试成功' }))
  const page = mount(AiChat)
  await send(page, '第一次')
  expect(page.text()).toContain('前段后段')
  await send(page, '继续')
  expect(page.text()).toContain('未完成片段')
  expect(page.text()).toContain('服务中断')
  await send(page, '重试')
  expect(stream.mock.calls[2][0].chatId).toBe('chat')
  expect(page.text()).toContain('重试成功')
})

it.each(['确认执行', '取消'])('写操作需用户手动%s，处理后不再显示可点击的确认操作', async action => {
  vi.spyOn(agentApi, 'streamChat').mockImplementation(async ({ onConfirmation, onDone }) => {
    onConfirmation({ confirmationId: 'c1', items: [{ toolName: 'createOrder', programTitle: '演出' }] })
    onDone({ chatId: 'chat' })
  })
  const approve = vi.spyOn(agentApi, 'approveConfirmation').mockImplementation(async (_, { onMessage, onDone }) => {
    onMessage('创建成功')
    onDone({ chatId: 'chat' })
  })
  const reject = vi.spyOn(agentApi, 'rejectConfirmation').mockResolvedValue(undefined)
  const page = mount(AiChat)
  await send(page, '帮我买票')
  expect(approve).not.toHaveBeenCalled()
  expect(reject).not.toHaveBeenCalled()
  expect(page.get('.confirmation-status').text()).toBe('待确认')
  await page.findAll('.confirmation-actions button').find(b => b.text() === action).trigger('click')
  await flushPromises()
  if (action === '确认执行') {
    expect(approve).toHaveBeenCalledExactlyOnceWith('c1', expect.any(Object))
    expect(reject).not.toHaveBeenCalled()
    expect(page.text()).toContain('创建成功')
  } else {
    expect(reject).toHaveBeenCalledExactlyOnceWith('c1')
    expect(approve).not.toHaveBeenCalled()
    expect(page.text()).toContain('不会执行下单或占用库存')
  }
  expect(page.find('.confirmation-actions').exists()).toBe(false)
})
