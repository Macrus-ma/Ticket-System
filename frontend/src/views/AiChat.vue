<script setup>
import { Activity, BookOpen, Sparkles, Ticket } from '@lucide/vue'
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { agentApi } from '../api/agent'
import { describeRequestError } from '../api/http'
import { useAuth } from '../composables/useAuth'
import { formatDateTime, formatMoney } from '../utils/format'

const { isLoggedIn } = useAuth()

const assistants = [
  {
    type: 4,
    icon: Sparkles,
    name: '智能助手',
    tagline: '规则问答 · 票务查询 · 订单操作',
    description: '统一入口：先查规则和你的票务信息；下单、改签、退票会在你确认后执行。',
    suggestions: ['帮我查一下我的票夹', '退票手续费怎么算？', '帮我看看最近一笔订单']
  },
  {
    type: 1,
    icon: Ticket,
    name: '贴心助手',
    tagline: '找演出 · 查票档 · 订单助手',
    description: '用自然语言找演出、查余票，也可以让它帮你创建或查询订单。',
    suggestions: ['最近有什么好看的演出？', '帮我查一下我的最新订单', '周末适合带孩子看什么？']
  },
  {
    type: 2,
    icon: BookOpen,
    name: '规则助手',
    tagline: '购票规则 · 退改说明',
    description: '基于项目知识库回答实名购票、支付、取消与退款等规则问题。',
    suggestions: ['购票最多可以买几张？', '订单超时未支付会怎样？', '怎么申请退款？']
  },
  {
    type: 3,
    icon: Activity,
    name: '运维助手',
    tagline: '服务健康 · 指标 · 日志',
    description: '查看微服务健康状态、JVM 指标与日志摘要；MCP 不可用时自动回退本地工具。',
    suggestions: ['现在各个服务健康吗？', '看一下订单服务最近的错误日志', 'JVM 堆内存使用情况如何？']
  }
]

const activeType = ref(4)
const sessions = reactive({
  4: { chatId: '', messages: [] },
  1: { chatId: '', messages: [] },
  2: { chatId: '', messages: [] },
  3: { chatId: '', messages: [] }
})
const errors = reactive({ 1: '', 2: '', 3: '', 4: '' })
const draft = ref('')
const streamingType = ref(null)
const abortController = ref(null)
const messageListRef = ref(null)
const inputRef = ref(null)

const models = ref([])
const modelsLoading = ref(false)
const modelsError = ref('')
const selectedModel = ref('')

const mcpStatus = ref(null)
const mcpLoading = ref(false)
const mcpError = ref('')
const mcpLoaded = ref(false)

const preferences = ref([])
const preferencesLoading = ref(false)
const preferencesError = ref('')
const preferenceDraft = ref('')
const preferenceSubmitting = ref(false)
const preferenceDeletingId = ref('')

let messageSeed = 0

const currentAssistant = computed(
  () => assistants.find((assistant) => assistant.type === activeType.value) || assistants[0]
)
const currentSession = computed(() => sessions[activeType.value])
const isStreamingCurrent = computed(() => streamingType.value === activeType.value)
const isBusy = computed(() => streamingType.value !== null)
const selectedModelInfo = computed(
  () => models.value.find((model) => String(model.id) === String(selectedModel.value)) || null
)
const mcpFacts = computed(() => {
  if (!mcpStatus.value || typeof mcpStatus.value !== 'object') {
    return []
  }
  const labels = {
    clients: 'MCP 客户端',
    initializedClients: '已初始化客户端',
    toolCount: '已加载工具',
    lastError: '最近一次错误',
    retryCooldownMs: '失败冷却（毫秒）'
  }
  return Object.entries(mcpStatus.value).map(([key, value]) => ({
    key,
    label: labels[key] || key,
    value: formatMcpValue(value)
  }))
})

onMounted(() => {
  loadModels()
  if (isLoggedIn.value) {
    loadPreferences()
  }
})

onBeforeUnmount(() => {
  abortController.value?.abort()
})

watch(activeType, (type) => {
  if (type === 3) {
    loadMcpStatus()
  }
  nextTick(() => {
    scrollToBottom()
    inputRef.value?.focus()
  })
})

async function loadModels() {
  modelsLoading.value = true
  modelsError.value = ''
  try {
    const data = await agentApi.listModels()
    models.value = Array.isArray(data) ? data : []
    if (!selectedModel.value) {
      const preferred =
        models.value.find((model) => model.defaultModel && model.available !== false) ||
        models.value.find((model) => model.available !== false) ||
        models.value[0]
      selectedModel.value = preferred?.id || ''
    }
  } catch (error) {
    modelsError.value = describeRequestError(
      error,
      '模型列表加载失败，将使用服务端默认模型。'
    )
  } finally {
    modelsLoading.value = false
  }
}

async function loadMcpStatus() {
  if (mcpLoading.value) {
    return
  }
  mcpLoading.value = true
  mcpError.value = ''
  try {
    mcpStatus.value = await agentApi.getMcpStatus()
    mcpLoaded.value = true
  } catch (error) {
    mcpError.value = describeRequestError(error, 'MCP 状态加载失败，请确认 Agent 服务已启动。')
  } finally {
    mcpLoading.value = false
  }
}

function switchAssistant(type) {
  if (type === activeType.value) {
    return
  }
  activeType.value = type
}

function messageId(role) {
  messageSeed += 1
  return `${role}-${Date.now()}-${messageSeed}`
}

function createAssistantMessage({ content = '', streaming = true } = {}) {
  return reactive({
    id: messageId('assistant'),
    role: 'assistant',
    content,
    streaming,
    progressLabel: '',
    confirmation: null,
    traceId: '',
    feedbackRating: null,
    feedbackSubmitted: false,
    feedbackSubmitting: false,
    feedbackError: ''
  })
}

async function sendMessage() {
  if (!isLoggedIn.value || streamingType.value !== null) {
    return
  }
  const text = draft.value.trim()
  if (!text) {
    return
  }

  const type = activeType.value
  const session = sessions[type]
  const assistant = currentAssistant.value
  errors[type] = ''

  session.messages.push({
    id: messageId('user'),
    role: 'user',
    content: text
  })
  const reply = createAssistantMessage()
  session.messages.push(reply)
  draft.value = ''
  streamingType.value = type
  scrollIfActive(type)

  const controller = new AbortController()
  abortController.value = controller

  try {
    await agentApi.streamChat({
      type,
      message: text,
      chatId: session.chatId,
      model: selectedModel.value,
      signal: controller.signal,
      onMessage(chunk) {
        reply.progressLabel = ''
        reply.content += chunk
        scrollIfActive(type)
      },
      onProgress(payload) {
        if (payload?.label) {
          reply.progressLabel = payload.label
          scrollIfActive(type)
        }
      },
      onConfirmation(payload) {
        reply.progressLabel = ''
        if (!payload?.confirmationId) {
          return
        }
        reply.confirmation = {
          ...payload,
          status: 'pending',
          submitting: false
        }
        scrollIfActive(type)
      },
      onDone(payload) {
        if (payload?.chatId) {
          session.chatId = payload.chatId
        }
        if (payload?.traceId) {
          reply.traceId = payload.traceId
        }
        if (!reply.content && payload?.answer) {
          reply.content = payload.answer
        }
        reply.progressLabel = ''
        reply.streaming = false
        scrollIfActive(type)
      }
    })

    if (!reply.content && !reply.confirmation) {
      reply.content = '（服务端没有返回文字内容，请换个问法或稍后再试。）'
    }
    reply.streaming = false
  } catch (error) {
    if (error?.name === 'AbortError') {
      if (reply.streaming) {
        reply.content = reply.content
          ? `${reply.content}\n\n[已停止生成]`
          : '已停止生成。'
      }
    } else {
      errors[type] = describeRequestError(
        error,
        `与${assistant.name}通信失败，请确认 Agent 服务与网关已启动。`
      )
      if (!reply.content) {
        reply.content = '这次没有收到回复，请稍后重试。'
      }
    }
    reply.progressLabel = ''
    reply.streaming = false
  } finally {
    reply.progressLabel = ''
    if (streamingType.value === type) {
      streamingType.value = null
      abortController.value = null
    }
    scrollIfActive(type)
    nextTick(() => inputRef.value?.focus())
  }
}

function stopStream() {
  abortController.value?.abort()
}

function confirmationStatusLabel(confirmation) {
  switch (confirmation.status) {
    case 'pending':
      return '待确认'
    case 'submitting':
      return '处理中…'
    case 'approved':
      return '已确认'
    case 'rejected':
      return '已取消'
    case 'failed':
      return '处理失败'
    default:
      return ''
  }
}

function confirmationExpiry(confirmation) {
  if (!confirmation?.expiresAt) {
    return '—'
  }
  return formatDateTime(new Date(confirmation.expiresAt))
}

async function confirmAction(message, session, type) {
  const confirmation = message.confirmation
  if (!confirmation || confirmation.status !== 'pending' || streamingType.value !== null) {
    return
  }
  confirmation.status = 'submitting'
  confirmation.submitting = true
  errors[type] = ''
  session.messages.push({
    id: messageId('user'),
    role: 'user',
    content: '已确认'
  })
  const reply = createAssistantMessage()
  session.messages.push(reply)
  streamingType.value = type
  scrollIfActive(type)

  const controller = new AbortController()
  abortController.value = controller
  try {
    await agentApi.approveConfirmation(confirmation.confirmationId, {
      signal: controller.signal,
      onMessage(chunk) {
        reply.progressLabel = ''
        reply.content += chunk
        scrollIfActive(type)
      },
      onProgress(payload) {
        if (payload?.label) {
          reply.progressLabel = payload.label
          scrollIfActive(type)
        }
      },
      onDone(payload) {
        if (payload?.chatId) {
          session.chatId = payload.chatId
        }
        if (payload?.traceId) {
          reply.traceId = payload.traceId
        }
        if (!reply.content && payload?.answer) {
          reply.content = payload.answer
        }
        reply.progressLabel = ''
        reply.streaming = false
        scrollIfActive(type)
      }
    })
    confirmation.status = 'approved'
    confirmation.submitting = false
    if (!reply.content) {
      reply.content = '已提交操作，请稍后到「我的订单」查看最终结果。'
    }
    reply.progressLabel = ''
    reply.streaming = false
  } catch (error) {
    confirmation.submitting = false
    if (error?.name === 'AbortError') {
      confirmation.status = 'failed'
      if (reply.streaming) {
        reply.content = reply.content ? `${reply.content}\n\n[已停止生成]` : '已停止生成。'
      }
    } else {
      confirmation.status = 'failed'
      errors[type] = describeRequestError(error, '确认操作失败，请稍后重试。')
      if (!reply.content) {
        reply.content = '确认操作失败或确认单已失效，请重新发起操作。'
      }
    }
    reply.progressLabel = ''
    reply.streaming = false
  } finally {
    reply.progressLabel = ''
    if (streamingType.value === type) {
      streamingType.value = null
      abortController.value = null
    }
    scrollIfActive(type)
    nextTick(() => inputRef.value?.focus())
  }
}

async function cancelAction(message, session, type) {
  const confirmation = message.confirmation
  if (!confirmation || confirmation.status !== 'pending' || streamingType.value !== null) {
    return
  }
  confirmation.status = 'submitting'
  confirmation.submitting = true
  errors[type] = ''
  try {
    await agentApi.rejectConfirmation(confirmation.confirmationId)
    confirmation.status = 'rejected'
    session.messages.push({
      id: messageId('user'),
      role: 'user',
      content: '已取消'
    })
    session.messages.push(
      createAssistantMessage({ content: '已取消本次操作，不会执行下单或占用库存。', streaming: false })
    )
  } catch (error) {
    confirmation.status = 'pending'
    errors[type] = describeRequestError(error, '取消操作失败，请稍后重试。')
  } finally {
    confirmation.submitting = false
    scrollIfActive(type)
  }
}

async function submitFeedback(message, session, rating) {
  if (!message || message.feedbackSubmitting || message.feedbackSubmitted) {
    return
  }
  const chatId = session.chatId
  if (!chatId) {
    return
  }
  message.feedbackSubmitting = true
  message.feedbackError = ''
  try {
    await agentApi.submitFeedback({ chatId, traceId: message.traceId || '', rating })
    message.feedbackRating = rating
    message.feedbackSubmitted = true
  } catch (error) {
    message.feedbackError = describeRequestError(error, '反馈提交失败，请稍后重试。')
  } finally {
    message.feedbackSubmitting = false
  }
}

async function loadPreferences() {
  if (!isLoggedIn.value || preferencesLoading.value) {
    return
  }
  preferencesLoading.value = true
  preferencesError.value = ''
  try {
    const data = await agentApi.listPreferences()
    preferences.value = Array.isArray(data) ? data : []
  } catch (error) {
    preferencesError.value = describeRequestError(error, '偏好加载失败，请稍后重试。')
  } finally {
    preferencesLoading.value = false
  }
}

async function addPreference() {
  if (!isLoggedIn.value || preferenceSubmitting.value) {
    return
  }
  const content = preferenceDraft.value.trim()
  if (!content) {
    return
  }
  preferenceSubmitting.value = true
  preferencesError.value = ''
  try {
    const created = await agentApi.addPreference(content)
    if (created?.id) {
      preferences.value = [...preferences.value.filter(item => item.id !== created.id), created]
    }
    preferenceDraft.value = ''
  } catch (error) {
    preferencesError.value = describeRequestError(error, '偏好保存失败，请稍后重试。')
  } finally {
    preferenceSubmitting.value = false
  }
}

async function deletePreference(id) {
  if (!id || preferenceDeletingId.value) {
    return
  }
  preferenceDeletingId.value = id
  preferencesError.value = ''
  try {
    await agentApi.deletePreference(id)
    preferences.value = preferences.value.filter(item => item.id !== id)
  } catch (error) {
    preferencesError.value = describeRequestError(error, '偏好删除失败，请稍后重试。')
  } finally {
    preferenceDeletingId.value = ''
  }
}

function sendSuggestion(text) {
  if (isBusy.value) {
    return
  }
  draft.value = text
  sendMessage()
}

function handleComposerKeydown(event) {
  // 中文输入法选词时按 Enter 不应发送消息，isComposing 用来区分候选确认与真正提交。
  if (event.key !== 'Enter' || event.shiftKey || event.isComposing) {
    return
  }
  event.preventDefault()
  sendMessage()
}

function scrollIfActive(type) {
  if (activeType.value !== type) {
    return
  }
  nextTick(scrollToBottom)
}

function scrollToBottom() {
  const element = messageListRef.value
  if (element) {
    element.scrollTop = element.scrollHeight
  }
}

function formatMcpValue(value) {
  if (value === null || value === undefined || value === '') {
    return '—'
  }
  if (typeof value === 'object') {
    return JSON.stringify(value)
  }
  return String(value)
}

function modelOptionLabel(model) {
  const parts = [model.model || model.id || '未命名模型']
  if (model.defaultModel) {
    parts.push('默认')
  }
  if (model.available === false) {
    parts.push('未配置 Key，会回退默认')
  }
  return parts.join(' · ')
}
</script>

<template>
  <section class="page-shell page-shell-chat">
    <div class="page-hero">
      <div>
        <h1><Sparkles :size="30" />AI 助手</h1>
        <p class="page-lead">
          查询演出与订单，了解购票规则，或查看服务运行状态。
        </p>
      </div>
    </div>

    <div class="assistant-tabs" role="tablist" aria-label="选择 AI 助手">
      <button
        v-for="assistant in assistants"
        :key="assistant.type"
        type="button"
        class="assistant-tab"
        :class="{ active: activeType === assistant.type }"
        role="tab"
        :aria-selected="activeType === assistant.type"
        @click="switchAssistant(assistant.type)"
      >
        <component :is="assistant.icon" :size="22" />
        <span class="assistant-tab-copy">
          <strong>{{ assistant.name }}</strong>
          <small>{{ assistant.tagline }}</small>
        </span>
        <span v-if="streamingType === assistant.type" class="live-dot" aria-label="正在回答"></span>
      </button>
    </div>

    <div class="chat-layout">
      <section class="chat-panel" aria-label="AI 对话">
        <header class="chat-panel-head">
          <div>
            <h2>{{ currentAssistant.name }}</h2>
            <p>{{ currentAssistant.description }}</p>
          </div>
          <span v-if="streamingType !== null" class="streaming-pill">
            <span class="live-dot"></span>
            {{ isStreamingCurrent ? '正在回答' : `${assistants.find((item) => item.type === streamingType)?.name}正在回答` }}
          </span>
        </header>

        <div ref="messageListRef" class="chat-messages" aria-live="polite">
          <div v-if="currentSession.messages.length === 0" class="chat-empty">
            <Sparkles class="empty-icon" :size="36" />
            <h3>想问{{ currentAssistant.name }}什么？</h3>
            <div class="suggestion-list">
              <button
                v-for="suggestion in currentAssistant.suggestions"
                :key="suggestion"
                type="button"
                class="suggestion-chip"
                :disabled="isBusy"
                @click="sendSuggestion(suggestion)"
              >
                {{ suggestion }}
              </button>
            </div>
          </div>

          <div
            v-for="message in currentSession.messages"
            :key="message.id"
            class="chat-message"
            :class="message.role === 'user' ? 'chat-message-user' : 'chat-message-assistant'"
          >
            <span class="chat-avatar" aria-hidden="true">
              {{ message.role === 'user' ? '我' : 'AI' }}
            </span>
            <div class="message-bubble">
              <div class="message-meta">
                <span>{{ message.role === 'user' ? '你' : currentAssistant.name }}</span>
                <span v-if="message.streaming" class="message-streaming">生成中…</span>
              </div>
              <div
                v-if="message.streaming && message.progressLabel"
                class="message-progress"
                role="status"
              >
                <span class="message-progress-dot" aria-hidden="true"></span>
                <span class="message-progress-label">{{ message.progressLabel }}</span>
              </div>
              <div
                v-if="message.confirmation"
                class="confirmation-card"
                role="group"
                aria-label="写操作确认"
              >
                <div class="confirmation-head">
                  <strong>需要你确认</strong>
                  <span class="confirmation-status">{{ confirmationStatusLabel(message.confirmation) }}</span>
                </div>
                <ul class="confirmation-items">
                  <li v-for="(item, index) in message.confirmation.items || []" :key="index">
                    <template v-if="item.toolName === 'createOrder'">
                      <strong>{{ item.programTitle || '下单' }}</strong>
                      <span>{{ item.categoryName || '票档待定' }} × {{ item.quantity || 0 }} 张</span>
                      <span>购票人：{{ (item.buyerNames || []).join('、') || '—' }}</span>
                      <span>预估金额：{{ formatMoney(item.totalAmount) }}</span>
                    </template>
                    <template v-else>
                      <strong>{{ item.toolName }}</strong>
                      <span>确认后才执行，执行结果会写入会话。</span>
                    </template>
                  </li>
                </ul>
                <small class="confirmation-expiry">
                  有效期至 {{ confirmationExpiry(message.confirmation) }}；确认单只能使用一次，价格或库存以下单结果为准。
                </small>
                <div v-if="message.confirmation.status === 'pending'" class="confirmation-actions">
                  <button
                    type="button"
                    class="btn btn-primary btn-sm"
                    :disabled="isBusy"
                    @click="confirmAction(message, currentSession, activeType)"
                  >
                    确认执行
                  </button>
                  <button
                    type="button"
                    class="btn btn-ghost btn-sm"
                    :disabled="isBusy"
                    @click="cancelAction(message, currentSession, activeType)"
                  >
                    取消
                  </button>
                </div>
              </div>
              <template v-else>
                <div class="message-content">{{ message.content }}<span v-if="message.streaming" class="typing-caret" aria-hidden="true"></span></div>
                <div
                  v-if="message.streaming && !message.content && !message.progressLabel"
                  class="typing-dots"
                  aria-label="正在生成回答"
                >
                  <span></span><span></span><span></span>
                </div>
              </template>
              <div
                v-if="message.role === 'assistant' && !message.streaming && currentSession.chatId"
                class="feedback-row"
              >
                <template v-if="message.feedbackSubmitted">
                  <span class="feedback-done">
                    已反馈：{{ message.feedbackRating === 1 ? '有用' : '没用' }}
                  </span>
                </template>
                <template v-else>
                  <span>这个回答有帮助吗？</span>
                  <button
                    type="button"
                    class="feedback-btn"
                    :disabled="message.feedbackSubmitting"
                    @click="submitFeedback(message, currentSession, 1)"
                  >
                    有用
                  </button>
                  <button
                    type="button"
                    class="feedback-btn"
                    :disabled="message.feedbackSubmitting"
                    @click="submitFeedback(message, currentSession, -1)"
                  >
                    没用
                  </button>
                  <span v-if="message.feedbackError" class="feedback-error">
                    {{ message.feedbackError }}
                  </span>
                </template>
              </div>
            </div>
          </div>
        </div>

        <div v-if="errors[activeType]" class="alert alert-error chat-alert" role="alert">
          <span class="alert-mark">!</span>
          <span>{{ errors[activeType] }}</span>
          <button type="button" class="alert-close" aria-label="关闭提示" @click="errors[activeType] = ''">×</button>
        </div>

        <form class="chat-composer" @submit.prevent="sendMessage">
          <label class="sr-only" for="chat-input">输入消息</label>
          <textarea
            id="chat-input"
            ref="inputRef"
            v-model="draft"
            rows="2"
            maxlength="2000"
            :disabled="isBusy"
            :placeholder="isBusy ? '上一轮回答还在生成…' : `对${currentAssistant.name}说点什么，Enter 发送，Shift+Enter 换行`"
            @keydown="handleComposerKeydown"
          ></textarea>
          <div class="composer-foot">
            <span class="composer-hint">
              {{ draft.length }} / 2000
              <span v-if="errors[activeType]"> · 发送失败后可直接重试</span>
            </span>
            <div class="composer-actions">
              <button
                v-if="isStreamingCurrent"
                type="button"
                class="btn btn-danger-ghost btn-sm"
                @click="stopStream"
              >
                停止生成
              </button>
              <button
                type="submit"
                class="btn btn-primary btn-sm"
                :disabled="isBusy || !draft.trim()"
              >
                {{ isStreamingCurrent ? '回答中…' : '发送' }}
              </button>
            </div>
          </div>
        </form>
      </section>

      <aside class="chat-sidebar">
        <div class="sidebar-card">
          <div class="sidebar-card-head">
            <h2>模型</h2>
            <button
              type="button"
              class="text-action"
              :disabled="modelsLoading"
              @click="loadModels"
            >
              {{ modelsLoading ? '加载中…' : '刷新' }}
            </button>
          </div>
          <label class="field field-compact">
            <span>选择模型</span>
            <select v-model="selectedModel" :disabled="modelsLoading">
              <option value="">跟随服务端默认模型</option>
              <option v-for="model in models" :key="model.id" :value="model.id">
                {{ modelOptionLabel(model) }}
              </option>
            </select>
          </label>
          <p v-if="modelsError" class="sidebar-note text-warning">{{ modelsError }}</p>
          <p v-else-if="selectedModelInfo" class="sidebar-note">
            当前选择：{{ selectedModelInfo.model || selectedModelInfo.id }}
            <span v-if="selectedModelInfo.available === false">（未配置 Key，将自动回退）</span>
          </p>
          <p v-else class="sidebar-note">未选择模型时，由服务端使用默认配置。</p>
        </div>

        <div class="sidebar-card">
          <div class="sidebar-card-head">
            <h2>会话</h2>
            <span class="status-dot" :class="{ live: isStreamingCurrent }"></span>
          </div>
          <dl class="sidebar-facts">
            <div>
              <dt>当前助手</dt>
              <dd>{{ currentAssistant.name }}</dd>
            </div>
            <div>
              <dt>消息数</dt>
              <dd>{{ currentSession.messages.length }}</dd>
            </div>
            <div>
              <dt>chatId</dt>
              <dd class="chat-id-value">{{ currentSession.chatId || '新会话（发送后生成）' }}</dd>
            </div>
          </dl>
          <p class="sidebar-note">切换助手不会丢掉各自会话，chatId 会随下一次消息继续提交。</p>
        </div>

        <div v-if="isLoggedIn" class="sidebar-card">
          <div class="sidebar-card-head">
            <h2>我的偏好</h2>
            <button type="button" class="text-action" :disabled="preferencesLoading" @click="loadPreferences">
              {{ preferencesLoading ? '读取中…' : '刷新' }}
            </button>
          </div>
          <form class="preference-form" @submit.prevent="addPreference">
            <label class="sr-only" for="preference-input">新增偏好</label>
            <textarea
              id="preference-input"
              v-model="preferenceDraft"
              rows="2"
              maxlength="200"
              placeholder="例如：优先靠中排座位，避免周末场次"
            ></textarea>
            <button
              type="submit"
              class="btn btn-primary btn-sm"
              :disabled="preferenceSubmitting || !preferenceDraft.trim()"
            >
              {{ preferenceSubmitting ? '保存中…' : '添加' }}
            </button>
          </form>
          <p v-if="preferencesError" class="sidebar-note text-warning">{{ preferencesError }}</p>
          <p v-else-if="!preferencesLoading && preferences.length === 0" class="sidebar-note">
            暂无保存的偏好。可在这里填写你希望助手记住的偏好。
          </p>
          <ul v-else class="preference-list">
            <li v-for="item in preferences" :key="item.id" class="preference-item">
              <div>
                <span>{{ item.content }}</span>
                <small>到期：{{ formatDateTime(item.expiresAt) }}</small>
              </div>
              <button
                type="button"
                class="text-action text-danger"
                :disabled="preferenceDeletingId === item.id"
                @click="deletePreference(item.id)"
              >
                {{ preferenceDeletingId === item.id ? '删除中…' : '删除' }}
              </button>
            </li>
          </ul>
          <p class="sidebar-note">偏好仅当前账号可见，默认 7 天有效；添加或删除会刷新整体有效期。</p>
        </div>

        <div v-if="activeType === 3" class="sidebar-card">
          <div class="sidebar-card-head">
            <h2>MCP 连接</h2>
            <button type="button" class="text-action" :disabled="mcpLoading" @click="loadMcpStatus">
              {{ mcpLoading ? '读取中…' : '刷新' }}
            </button>
          </div>
          <p v-if="mcpError" class="sidebar-note text-warning">{{ mcpError }}</p>
          <p v-else-if="!mcpLoaded && !mcpLoading" class="sidebar-note">打开运维助手时自动读取连接状态。</p>
          <dl v-else-if="mcpFacts.length" class="sidebar-facts">
            <div v-for="fact in mcpFacts" :key="fact.key">
              <dt>{{ fact.label }}</dt>
              <dd>{{ fact.value }}</dd>
            </div>
          </dl>
          <p v-else class="sidebar-note">暂无 MCP 状态数据。</p>
        </div>

        <div class="sidebar-card sidebar-card-tip">
          <h2>使用提示</h2>
          <p>助手回答由模型生成，涉及订单、支付与退款时请以订单页面和服务端状态为准。</p>
          <p>AI 服务未配置模型 Key 时，规则助手会降级返回知识库原文。</p>
        </div>
      </aside>
    </div>
  </section>
</template>

<style scoped>
.confirmation-card {
  display: grid;
  gap: 8px;
  margin-top: 4px;
  padding: 12px 14px;
  border: 1px solid var(--line-strong);
  border-radius: var(--radius-sm);
  background: var(--surface-alt);
  color: var(--ink);
}

.confirmation-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.confirmation-status {
  color: var(--muted);
  font-size: 12px;
}

.confirmation-items {
  display: grid;
  gap: 6px;
  margin: 0;
  padding-left: 18px;
}

.confirmation-items li {
  display: grid;
  gap: 2px;
}

.confirmation-items span {
  color: var(--ink-soft);
  font-size: 13px;
}

.confirmation-expiry {
  color: var(--muted);
  font-size: 12px;
}

.confirmation-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.feedback-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-top: 8px;
  color: var(--muted);
  font-size: 12px;
}

.feedback-btn {
  padding: 3px 10px;
  border: 1px solid var(--line);
  border-radius: 999px;
  background: var(--surface);
  color: var(--ink-soft);
  font-size: 12px;
  cursor: pointer;
}

.feedback-btn:hover:not(:disabled) {
  border-color: var(--line-strong);
  background: var(--surface-alt);
}

.feedback-btn:disabled {
  opacity: 0.55;
  cursor: default;
}

.feedback-done {
  color: var(--muted);
  font-size: 12px;
}

.feedback-error {
  color: var(--danger);
  font-size: 12px;
}

.preference-form {
  display: grid;
  gap: 8px;
}

.preference-form textarea {
  width: 100%;
  min-height: 64px;
  padding: 9px 11px;
  border: 1px solid var(--line-strong);
  border-radius: 10px;
  background: var(--surface);
  color: var(--ink);
  font-size: 13px;
  line-height: 1.5;
  resize: vertical;
}

.preference-form textarea:focus {
  outline: 0;
  border-color: var(--primary);
  box-shadow: 0 0 0 2px var(--primary-soft);
}

.preference-list {
  display: grid;
  gap: 8px;
  margin: 10px 0 0;
  padding: 0;
  list-style: none;
}

.preference-item {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 8px;
  padding: 8px 10px;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: var(--surface-alt);
}

.preference-item > div {
  display: grid;
  gap: 3px;
  min-width: 0;
}

.preference-item span {
  color: var(--ink);
  font-size: 12px;
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.preference-item small {
  color: var(--muted);
  font-size: 10px;
}
</style>
