import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { useAuth } from '../src/composables/useAuth'
import { agentApi, streamAgentChat } from '../src/api/agent'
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

it('显示流式进度并在答案到达后清除', async () => {
  let release
  const gate = new Promise((resolve) => {
    release = resolve
  })
  vi.spyOn(agentApi, 'streamChat').mockImplementation(async ({ onProgress, onMessage, onDone }) => {
    onProgress({ stage: 'retrieval', label: '正在检索官方规则' })
    await gate
    onMessage('答案')
    onDone({ chatId: 'chat' })
  })

  const page = mount(AiChat)
  await send(page, '问题')

  expect(page.text()).toContain('正在检索官方规则')
  release()
  await flushPromises()
  expect(page.text()).not.toContain('正在检索官方规则')
  expect(page.text()).toContain('答案')
})

it('流式进度在 done 到达时清除', async () => {
  vi.spyOn(agentApi, 'streamChat').mockImplementation(async ({ onProgress, onDone }) => {
    onProgress({ stage: 'judgment', label: '正在核验回答依据' })
    onDone({ chatId: 'chat' })
  })

  const page = mount(AiChat)
  await send(page, '问题')

  expect(page.text()).not.toContain('正在核验回答依据')
})

it('确认续跑时显示进度并在回答到达后清除', async () => {
  let release
  const gate = new Promise((resolve) => {
    release = resolve
  })
  vi.spyOn(agentApi, 'streamChat').mockImplementation(async ({ onConfirmation, onDone }) => {
    onConfirmation({ confirmationId: 'c1', items: [{ toolName: 'createOrder', programTitle: '演出' }] })
    onDone({ chatId: 'chat' })
  })
  vi.spyOn(agentApi, 'approveConfirmation').mockImplementation(async (_, { onProgress, onMessage, onDone }) => {
    onProgress({ stage: 'tool_generation', label: '正在继续执行并生成回答' })
    await gate
    onMessage('已完成')
    onDone({ chatId: 'chat' })
  })

  const page = mount(AiChat)
  await send(page, '帮我买票')
  await page.findAll('.confirmation-actions button')
    .find((button) => button.text() === '确认执行')
    .trigger('click')
  await flushPromises()

  expect(page.text()).toContain('正在继续执行并生成回答')
  release()
  await flushPromises()
  expect(page.text()).not.toContain('正在继续执行并生成回答')
  expect(page.text()).toContain('已完成')
})

it('CRLF 被拆到多个 chunk 时仍能解析 progress 事件', async () => {
  const encoder = new TextEncoder()
  const chunks = [
    encoder.encode('event: progress\r'),
    encoder.encode('\ndata: {"stage":"retrieval","label":"正在检索官方规则"}\r\n\r\n'),
    encoder.encode('event: message\r\ndata: 答案\r\n\r\nevent: done\r\ndata: {"chatId":"chat","traceId":"trace"}\r\n\r\n')
  ]
  const originalFetch = globalThis.fetch
  const onProgress = vi.fn()
  const onMessage = vi.fn()
  const onDone = vi.fn()
  globalThis.fetch = vi.fn().mockResolvedValue({
    ok: true,
    status: 200,
    headers: { get: () => 'text/event-stream' },
    body: new ReadableStream({
      start(controller) {
        chunks.forEach((chunk) => controller.enqueue(chunk))
        controller.close()
      }
    })
  })

  try {
    await streamAgentChat({ type: 2, message: '问题', onProgress, onMessage, onDone })
  } finally {
    globalThis.fetch = originalFetch
  }

  expect(onProgress).toHaveBeenCalledWith({ stage: 'retrieval', label: '正在检索官方规则' })
  expect(onMessage).toHaveBeenCalledWith('答案')
  expect(onDone).toHaveBeenCalledWith({ chatId: 'chat', traceId: 'trace' })
})

it('切换助手标签不会强制聚焦输入框导致页面滚动', async () => {
  const focus = vi.spyOn(HTMLTextAreaElement.prototype, 'focus')
  const page = mount(AiChat)

  try {
    await page.findAll('.assistant-tab')
      .find((button) => button.text().includes('贴心助手'))
      .trigger('click')
    await flushPromises()

    expect(focus).not.toHaveBeenCalled()
  } finally {
    focus.mockRestore()
  }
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
