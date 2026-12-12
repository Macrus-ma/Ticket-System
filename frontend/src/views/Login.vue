<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { authApi } from '../api/auth'
import { describeRequestError } from '../api/http'
import { useAuth } from '../composables/useAuth'

const router = useRouter()
const route = useRoute()
const { setSession } = useAuth()

const mode = ref('login')
const loginType = ref('mobile')
const showPassword = ref(false)
const submitting = ref(false)
const errorMessage = ref('')
const successMessage = ref('')

const form = reactive({
  identifier: '',
  password: '',
  confirmPassword: '',
  nickName: '',
  captchaCode: ''
})

const captcha = reactive({
  id: '',
  image: '',
  loading: false,
  error: ''
})

const isEmailMode = computed(() => loginType.value === 'email')
const isRegisterMode = computed(() => mode.value === 'register')
const identifierLabel = computed(() => (isEmailMode.value ? '邮箱' : '手机号'))
const identifierPlaceholder = computed(() =>
  isEmailMode.value ? '请输入邮箱地址' : '请输入 11 位手机号'
)
const captchaImageSrc = computed(() => {
  if (!captcha.image) {
    return ''
  }
  return captcha.image.startsWith('data:') ? captcha.image : `data:image/png;base64,${captcha.image}`
})

const emailPattern = /^[^\s@]+@[^\s@]+\.[^\s@]+$/
const mobilePattern = /^1[3-9]\d{9}$/

onMounted(() => {
  loadCaptcha()
})

async function loadCaptcha() {
  captcha.loading = true
  captcha.error = ''
  try {
    const data = await authApi.getCaptcha()
    captcha.id = data?.captchaId || ''
    captcha.image = data?.imageBase64 || ''
    if (!captcha.id) {
      captcha.error = '验证码响应缺少 captchaId，请检查用户服务。'
    }
  } catch (error) {
    captcha.id = ''
    captcha.image = ''
    captcha.error = describeRequestError(error, '验证码加载失败，请点击图片重试。')
  } finally {
    captcha.loading = false
  }
}

function switchMode(nextMode) {
  if (mode.value === nextMode) {
    return
  }
  mode.value = nextMode
  errorMessage.value = ''
  successMessage.value = ''
  form.password = ''
  form.confirmPassword = ''
  form.captchaCode = ''
  loadCaptcha()
}

function switchLoginType(type) {
  if (loginType.value === type) {
    return
  }
  loginType.value = type
  form.identifier = ''
  form.captchaCode = ''
  errorMessage.value = ''
}

function validateForm() {
  const identifier = form.identifier.trim()
  if (!identifier) {
    return `请输入${identifierLabel.value}。`
  }
  if (isEmailMode.value && !emailPattern.test(identifier)) {
    return '邮箱格式不正确，请检查后重试。'
  }
  if (!isEmailMode.value && !mobilePattern.test(identifier)) {
    return '手机号格式不正确，请输入 11 位大陆手机号。'
  }
  if (!form.password) {
    return '请输入密码。'
  }
  if (isRegisterMode.value && (form.password.length < 8 || form.password.length > 32)) {
    return '密码长度需为 8-32 位。'
  }
  if (isRegisterMode.value && form.password !== form.confirmPassword) {
    return '两次输入的密码不一致。'
  }
  if (isRegisterMode.value && !captcha.id) {
    return '验证码加载失败，请点击验证码图片重试。'
  }
  if (isRegisterMode.value && form.captchaCode.trim().length < 4) {
    return '请输入图形验证码。'
  }
  return ''
}

function buildCaptchaPayload() {
  // 登录接口的验证码字段是可选的，没填就不传，避免把空串当成一次无效校验。
  if (!captcha.id || !form.captchaCode.trim()) {
    return {}
  }
  return {
    captchaId: captcha.id,
    captchaCode: form.captchaCode.trim()
  }
}

async function handleSubmit() {
  if (submitting.value) {
    return
  }
  errorMessage.value = ''
  successMessage.value = ''

  const validationMessage = validateForm()
  if (validationMessage) {
    errorMessage.value = validationMessage
    return
  }

  submitting.value = true
  const identifier = form.identifier.trim()
  const identifierKey = isEmailMode.value ? 'email' : 'mobile'

  try {
    if (isRegisterMode.value) {
      await authApi.register({
        [identifierKey]: identifier,
        password: form.password,
        nickName: form.nickName.trim() || undefined,
        captchaId: captcha.id,
        captchaCode: form.captchaCode.trim()
      })
      successMessage.value = '注册成功，请使用刚注册的账号登录。'
      mode.value = 'login'
      form.password = ''
      form.confirmPassword = ''
      form.captchaCode = ''
      await loadCaptcha()
      return
    }

    const loginResult = await authApi.login({
      // 后端统一用 account 接收“手机号或邮箱”，登录接口不再区分 mobile/email 字段
      account: identifier,
      password: form.password,
      ...buildCaptchaPayload()
    })
    setSession(loginResult)
    const redirect = safeRedirect(route.query.redirect)
    await router.replace(redirect)
  } catch (error) {
    errorMessage.value = describeRequestError(error, '登录失败，请稍后重试。')
    form.captchaCode = ''
    // 验证码一次性使用，失败后刷新可以减少用户重复试错的成本。
    loadCaptcha()
  } finally {
    submitting.value = false
  }
}

function safeRedirect(value) {
  if (typeof value === 'string' && value.startsWith('/') && !value.startsWith('//')) {
    return value
  }
  return '/programs'
}
</script>

<template>
  <div class="auth-page">
    <section class="auth-stage">
      <div class="auth-stage-glow" aria-hidden="true"></div>
      <div class="auth-stage-content">
        <RouterLink class="brand brand-inverse" to="/programs">
          <span class="brand-mark" aria-hidden="true">T</span>
          <span class="brand-copy">
            <strong>票务中心</strong>
            <small>TICKET SYSTEM</small>
          </span>
        </RouterLink>

        <div class="auth-hero-copy">
          <p class="eyebrow light">LIVE · THEATRE · EXPERIENCE</p>
          <h1>把期待留给现场，<br />把复杂交给系统。</h1>
          <p>
            浏览城市演出、选择场次与座位、管理实名购票人，
            也可以直接问 AI 助手“最近有什么好看的”。
          </p>
        </div>

        <div class="ticket-stub" aria-hidden="true">
          <span class="ticket-stub-label">ADMIT ONE</span>
          <strong>NO. 2026 · 1209</strong>
          <span class="ticket-stub-dash"></span>
          <span>线上选座 · 实时余票 · 安全支付</span>
        </div>

        <div class="auth-stage-points">
          <span>三态座位图</span>
          <span>订单实时状态</span>
          <span>AI 智能导购</span>
        </div>
      </div>
    </section>

    <section class="auth-panel">
      <div class="auth-card">
        <div class="segmented" role="tablist" aria-label="登录或注册">
          <button
            type="button"
            class="segmented-item"
            :class="{ active: mode === 'login' }"
            role="tab"
            :aria-selected="mode === 'login'"
            @click="switchMode('login')"
          >
            登录
          </button>
          <button
            type="button"
            class="segmented-item"
            :class="{ active: mode === 'register' }"
            role="tab"
            :aria-selected="mode === 'register'"
            @click="switchMode('register')"
          >
            注册
          </button>
        </div>

        <div class="auth-card-heading">
          <h2>{{ isRegisterMode ? '创建你的账号' : '欢迎回来' }}</h2>
          <p>{{ isRegisterMode ? '注册后即可实名购票与查看订单。' : '登录后继续选座、下单和管理订单。' }}</p>
        </div>

        <div v-if="errorMessage" class="alert alert-error" role="alert">
          <span class="alert-mark">!</span>
          <span>{{ errorMessage }}</span>
        </div>
        <div v-if="successMessage" class="alert alert-success" role="status">
          <span class="alert-mark">✓</span>
          <span>{{ successMessage }}</span>
        </div>

        <form class="auth-form" novalidate @submit.prevent="handleSubmit">
          <div class="auth-type-switch" role="tablist" aria-label="账号类型">
            <button
              type="button"
              class="text-tab"
              :class="{ active: loginType === 'mobile' }"
              role="tab"
              :aria-selected="loginType === 'mobile'"
              @click="switchLoginType('mobile')"
            >
              手机号
            </button>
            <button
              type="button"
              class="text-tab"
              :class="{ active: loginType === 'email' }"
              role="tab"
              :aria-selected="loginType === 'email'"
              @click="switchLoginType('email')"
            >
              邮箱
            </button>
          </div>

          <label class="field">
            <span>{{ identifierLabel }}</span>
            <input
              v-model="form.identifier"
              :type="isEmailMode ? 'email' : 'tel'"
              :inputmode="isEmailMode ? 'email' : 'numeric'"
              :placeholder="identifierPlaceholder"
              :autocomplete="isEmailMode ? 'email' : 'tel'"
              maxlength="80"
            />
          </label>

          <label class="field">
            <span>密码</span>
            <span class="password-input">
              <input
                v-model="form.password"
                :type="showPassword ? 'text' : 'password'"
                :placeholder="isRegisterMode ? '8-32 位密码' : '请输入密码'"
                :autocomplete="isRegisterMode ? 'new-password' : 'current-password'"
                maxlength="32"
              />
              <button
                type="button"
                class="text-action"
                :aria-label="showPassword ? '隐藏密码' : '显示密码'"
                @click="showPassword = !showPassword"
              >
                {{ showPassword ? '隐藏' : '显示' }}
              </button>
            </span>
          </label>

          <label v-if="isRegisterMode" class="field">
            <span>确认密码</span>
            <input
              v-model="form.confirmPassword"
              type="password"
              placeholder="请再次输入密码"
              autocomplete="new-password"
              maxlength="32"
            />
          </label>

          <label v-if="isRegisterMode" class="field">
            <span>昵称 <small class="field-hint">选填</small></span>
            <input
              v-model="form.nickName"
              type="text"
              placeholder="给自己取一个好记的昵称"
              autocomplete="nickname"
              maxlength="50"
            />
          </label>

          <div class="field">
            <span class="field-label-row">
              <span>图形验证码 <small v-if="!isRegisterMode" class="field-hint">登录时选填</small></span>
              <button
                v-if="captcha.error"
                type="button"
                class="text-action"
                @click="loadCaptcha"
              >
                重新加载
              </button>
            </span>
            <div class="captcha-row">
              <input
                v-model="form.captchaCode"
                type="text"
                placeholder="请输入图中字符"
                autocomplete="off"
                maxlength="8"
              />
              <button
                type="button"
                class="captcha-image"
                :disabled="captcha.loading"
                aria-label="点击刷新图形验证码"
                @click="loadCaptcha"
              >
                <img v-if="captchaImageSrc" :src="captchaImageSrc" alt="图形验证码" />
                <span v-else>{{ captcha.loading ? '加载中…' : '点击重试' }}</span>
              </button>
            </div>
            <span v-if="captcha.error" class="field-error">{{ captcha.error }}</span>
          </div>

          <button class="btn btn-primary btn-block auth-submit" type="submit" :disabled="submitting">
            <span v-if="submitting" class="spinner spinner-small" aria-hidden="true"></span>
            {{ submitting ? '处理中…' : isRegisterMode ? '注册账号' : '登录' }}
          </button>

          <p class="auth-footnote">
            {{ isRegisterMode ? '已有账号？' : '还没有账号？' }}
            <button
              type="button"
              class="link-button"
              @click="switchMode(isRegisterMode ? 'login' : 'register')"
            >
              {{ isRegisterMode ? '直接登录' : '立即注册' }}
            </button>
          </p>
        </form>

        <p class="auth-service-note">
          登录遇到问题？请确认用户服务、Redis 与网关均已启动，或检查浏览器控制台中的接口错误。
        </p>
      </div>
    </section>
  </div>
</template>
