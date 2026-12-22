import {
  API_BASE_URL,
  ApiRequestError,
  buildQueryString,
  handleAuthFailure,
  http
} from './http'

const ASSISTANT_TYPE_NAMES = {
  1: 'assistant',
  2: 'rule',
  3: 'ops',
  4: 'agent'
}

function parseJsonSafe(text) {
  try {
    return JSON.parse(text)
  } catch {
    return undefined
  }
}

/**
 * SSE 的 data 既可能是纯文本 token，也可能是 {content}/{delta}/{answer} JSON，
 * 这里统一抽出可展示文本，避免后端改一层包装就整页空白。
 */
function extractSseText(data) {
  if (!data) {
    return ''
  }
  const trimmed = data.trim()
  if (!trimmed) {
    return ''
  }
  // 普通 token 可能正好是 "123" 或 "true"，不能一律 JSON.parse，否则会被当成数字/布尔值丢掉。
  const looksLikeJson = trimmed.startsWith('{') || trimmed.startsWith('[') || trimmed.startsWith('"')
  if (!looksLikeJson) {
    return data
  }
  const parsed = parseJsonSafe(trimmed)
  if (parsed === undefined) {
    return data
  }
  if (typeof parsed === 'string') {
    return parsed
  }
  if (parsed && typeof parsed === 'object') {
    const candidate =
      parsed.content ?? parsed.delta ?? parsed.answer ?? parsed.message ?? parsed.text ?? parsed.data
    if (typeof candidate === 'string') {
      return candidate
    }
    // 有些实现把最终的完整回答放在 data.answer，消息事件只推增量，这里不重复拼完整答案。
    return ''
  }
  return ''
}

function extractDonePayload(data) {
  if (!data) {
    return null
  }
  const parsed = parseJsonSafe(data)
  if (parsed && typeof parsed === 'object') {
    return parsed.data && typeof parsed.data === 'object' ? parsed.data : parsed
  }
  if (typeof parsed === 'string') {
    return { chatId: parsed }
  }
  return null
}

function dispatchSseBlock(block, handlers) {
  let eventName = 'message'
  const dataLines = []

  for (const line of block.split('\n')) {
    if (!line || line.startsWith(':')) {
      continue
    }
    const separatorIndex = line.indexOf(':')
    const field = separatorIndex === -1 ? line : line.slice(0, separatorIndex)
    let value = separatorIndex === -1 ? '' : line.slice(separatorIndex + 1)
    if (value.startsWith(' ')) {
      value = value.slice(1)
    }
    if (field === 'event') {
      eventName = value
    } else if (field === 'data') {
      dataLines.push(value)
    }
  }

  if (dataLines.length === 0) {
    return
  }

  const rawData = dataLines.join('\n')

  if (eventName === 'done') {
    handlers.onDone?.(extractDonePayload(rawData))
    return
  }

  if (eventName === 'confirmation') {
    const payload = parseJsonSafe(rawData)
    handlers.onConfirmation?.(payload && typeof payload === 'object' ? payload : null)
    return
  }

  if (eventName === 'progress') {
    const payload = parseJsonSafe(rawData)
    handlers.onProgress?.(payload && typeof payload === 'object' ? payload : null)
    return
  }

  if (eventName === 'error') {
    throw new ApiRequestError(extractSseText(rawData) || 'AI 助手处理失败，请稍后重试。')
  }

  if (eventName === 'message' || eventName === '') {
    const text = extractSseText(rawData)
    if (text) {
      handlers.onMessage?.(text)
    }
  }
}

async function consumeEventStream(response, handlers) {
  if (!response.body) {
    throw new ApiRequestError('浏览器未收到可读取的事件流，请重试。')
  }

  const reader = response.body.getReader()
  const decoder = new TextDecoder('utf-8')
  let buffer = ''

  try {
    while (true) {
      const { value, done } = await reader.read()
      if (done) {
        break
      }
      buffer += decoder.decode(value, { stream: true })
      // 统一换行后再按空行切事件；SSE 允许 CRLF，服务端实现也常随代理变化。
      // 保留块尾的 CR，避免 CRLF 被拆到两个 chunk 时误生成空行边界。
      const trailingCarriageReturn = buffer.endsWith('\r')
      const normalized = (trailingCarriageReturn ? buffer.slice(0, -1) : buffer)
        .replace(/\r\n/g, '\n')
        .replace(/\r/g, '\n')
      buffer = trailingCarriageReturn ? `${normalized}\r` : normalized

      let separatorIndex = buffer.indexOf('\n\n')
      while (separatorIndex !== -1) {
        const block = buffer.slice(0, separatorIndex)
        buffer = buffer.slice(separatorIndex + 2)
        dispatchSseBlock(block, handlers)
        separatorIndex = buffer.indexOf('\n\n')
      }
    }

    buffer += decoder.decode()
    buffer = buffer.replace(/\r\n/g, '\n').replace(/\r/g, '\n')
    if (buffer.trim()) {
      dispatchSseBlock(buffer.trim(), handlers)
    }
  } finally {
    reader.releaseLock()
  }
}

async function toApiErrorFromResponse(response, fallbackPrefix) {
  let payload = null
  try {
    const text = await response.text()
    payload = text ? parseJsonSafe(text) : null
  } catch {
    payload = null
  }

  if (response.status === 401 || payload?.code === 40100 || payload?.code === 40101) {
    handleAuthFailure()
    throw new ApiRequestError(payload?.message || '登录已过期，请重新登录。', {
      status: response.status,
      code: payload?.code
    })
  }

  throw new ApiRequestError(
    payload?.message || `${fallbackPrefix}（HTTP ${response.status}），请稍后重试。`,
    { status: response.status, code: payload?.code, traceId: payload?.traceId }
  )
}

async function handleJsonInsteadOfStream(response, handlers) {
  const text = await response.text()
  const payload = text ? parseJsonSafe(text) : null

  if (!payload || typeof payload !== 'object') {
    throw new ApiRequestError('AI 服务返回格式不正确，请检查网关与 Agent 服务日志。')
  }

  if (payload.code === 40100 || payload.code === 40101) {
    handleAuthFailure()
    throw new ApiRequestError(payload.message || '登录已过期，请重新登录。', {
      code: payload.code,
      traceId: payload.traceId
    })
  }

  if (payload.code !== undefined && payload.code !== 0) {
    throw new ApiRequestError(payload.message || 'AI 助手处理失败，请稍后重试。', {
      code: payload.code,
      traceId: payload.traceId
    })
  }

  const answer = payload.data?.answer || payload.data?.content || ''
  if (answer) {
    handlers.onMessage?.(answer)
  }
  handlers.onDone?.({
    chatId: payload.data?.chatId || '',
    answer
  })
}

/**
 * Agent 服务只提供 POST /agent/chat 的 SSE 流（text/event-stream），没有 GET 版本。
 * 这里直接用 POST + fetch 流式读取：请求体 type 用后端枚举的 code（assistant/rule/ops/agent）。
 */
export async function streamAgentChat({
  type = 1,
  message,
  chatId = '',
  model = '',
  onMessage,
  onProgress,
  onConfirmation,
  onDone,
  signal
} = {}) {
  if (!message || !message.trim()) {
    throw new ApiRequestError('请输入要发送的内容。')
  }

  const handlers = { onMessage, onProgress, onConfirmation, onDone }

  let response
  try {
    response = await fetch(`${API_BASE_URL}/agent/chat`, {
      method: 'POST',
      credentials: 'include',
      headers: {
        Accept: 'text/event-stream',
        'Content-Type': 'application/json'
      },
      body: JSON.stringify({
        type: ASSISTANT_TYPE_NAMES[type] || 'assistant',
        chatId: chatId || null,
        message: message.trim(),
        model: model || null
      }),
      signal
    })
  } catch (error) {
    if (error?.name === 'AbortError') {
      throw error
    }
    throw new ApiRequestError('无法连接 AI 助手，请确认网关已启动后重试。', { cause: error })
  }

  if (!response.ok) {
    await toApiErrorFromResponse(response, 'AI 接口请求失败')
  }

  const contentType = response.headers.get('content-type') || ''
  if (!contentType.includes('text/event-stream')) {
    await handleJsonInsteadOfStream(response, handlers)
    return
  }

  await consumeEventStream(response, handlers)
}

/**
 * 用户点击写操作确认卡片后，POST 确认接口直接返回 SSE 续跑流（执行工具 + 最终回答）。
 * 过期/越权等错误会以普通 JSON 返回，复用 handleJsonInsteadOfStream 转换为 ApiRequestError。
 */
export async function streamAgentConfirmation({
  confirmationId,
  onMessage,
  onProgress,
  onDone,
  signal
} = {}) {
  if (!confirmationId) {
    throw new ApiRequestError('确认单编号缺失，请重新发起操作。')
  }

  let response
  try {
    response = await fetch(
      `${API_BASE_URL}/agent/chat/confirmations/${encodeURIComponent(confirmationId)}/approve`,
      {
        method: 'POST',
        credentials: 'include',
        headers: {
          Accept: 'text/event-stream'
        },
        signal
      }
    )
  } catch (error) {
    if (error?.name === 'AbortError') {
      throw error
    }
    throw new ApiRequestError('无法连接 AI 助手，请确认网关已启动后重试。', { cause: error })
  }

  if (!response.ok) {
    await toApiErrorFromResponse(response, '确认操作失败')
  }

  const handlers = { onMessage, onProgress, onDone }
  const contentType = response.headers.get('content-type') || ''
  if (!contentType.includes('text/event-stream')) {
    await handleJsonInsteadOfStream(response, handlers)
    return
  }
  await consumeEventStream(response, handlers)
}

/**
 * 提交单条助手回答的有用/没用反馈。traceId 可选，缺省时由后端按 chatId + userId 解析最近调用链路。
 */
export function submitFeedback({ chatId, traceId = '', rating, comment = '' } = {}) {
  if (!chatId) {
    return Promise.reject(new ApiRequestError('会话编号缺失，无法提交反馈。'))
  }
  if (rating !== 1 && rating !== -1) {
    return Promise.reject(new ApiRequestError('反馈评分只能为有用或没用。'))
  }
  return http.post('/agent/feedback', {
    chatId,
    traceId: traceId || null,
    rating,
    comment: comment || ''
  })
}

export function feedbackCandidates(limit) {
  return http.get('/agent/feedback/candidates', { query: { limit } })
}

export function listPreferences() {
  return http.get('/agent/preferences')
}

export function addPreference(content) {
  return http.post('/agent/preferences', { content })
}

export function deletePreference(id) {
  return http.delete(`/agent/preferences/${encodeURIComponent(id)}`)
}

export const agentApi = {
  listModels() {
    return http.get('/agent/models')
  },

  getMcpStatus() {
    return http.get('/agent/observability/mcp')
  },

  streamChat(options) {
    return streamAgentChat(options)
  },

  approveConfirmation(confirmationId, options = {}) {
    return streamAgentConfirmation({ confirmationId, ...options })
  },

  rejectConfirmation(confirmationId) {
    return http.post(
      `/agent/chat/confirmations/${encodeURIComponent(confirmationId)}/reject`
    )
  },

  submitFeedback(options) {
    return submitFeedback(options)
  },

  feedbackCandidates(limit) {
    return feedbackCandidates(limit)
  },

  listPreferences() {
    return listPreferences()
  },

  addPreference(content) {
    return addPreference(content)
  },

  deletePreference(id) {
    return deletePreference(id)
  }
}
