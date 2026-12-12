/**
 * 统一 HTTP 入口。
 *
 * 所有页面都通过这里拼 /api 前缀、带 JWT、拆统一响应体，避免每个接口层各写一遍
 * 401 处理与错误提示格式。
 */

export const API_BASE_URL = (import.meta.env.VITE_API_BASE_URL || '/api').replace(/\/+$/, '')

export const TOKEN_KEY = 'ticket_token'
export const ROLE_KEY = 'ticket_role'
export const USER_KEY = 'ticket_user'

let unauthorizedRedirecting = false

export class ApiRequestError extends Error {
  constructor(message, options = {}) {
    super(message)
    this.name = 'ApiRequestError'
    this.code = options.code ?? null
    this.status = options.status ?? null
    this.traceId = options.traceId ?? null
    this.cause = options.cause
  }
}

export function getAuthToken() {
  try {
    return localStorage.getItem(TOKEN_KEY) || ''
  } catch {
    return ''
  }
}

export function getAuthHeaders(extraHeaders = {}) {
  const headers = { ...extraHeaders }
  const token = getAuthToken()
  if (token) {
    headers.Authorization = `Bearer ${token}`
  }
  return headers
}

export function clearAuthStorage() {
  try {
    localStorage.removeItem(TOKEN_KEY)
    localStorage.removeItem(ROLE_KEY)
    localStorage.removeItem(USER_KEY)
  } catch {
    // 隐私模式下 localStorage 可能不可用，登录态本来就只存在内存里，这里无需中断流程
  }
}

/** 401 不仅清本地登录态，还要带 redirect 回来，避免用户重新登录后丢失当前页面。 */
export function redirectToLogin() {
  if (typeof window === 'undefined' || window.location.pathname === '/login') {
    return
  }
  if (unauthorizedRedirecting) {
    return
  }
  unauthorizedRedirecting = true
  const redirect = `${window.location.pathname}${window.location.search}${window.location.hash}`
  window.location.replace(`/login?redirect=${encodeURIComponent(redirect)}`)
}

export function handleAuthFailure() {
  clearAuthStorage()
  redirectToLogin()
}

export function buildQueryString(query) {
  if (!query) {
    return ''
  }
  const params = new URLSearchParams()
  Object.entries(query).forEach(([key, value]) => {
    if (value === undefined || value === null || value === '') {
      return
    }
    if (Array.isArray(value)) {
      value.forEach((item) => {
        if (item !== undefined && item !== null && item !== '') {
          params.append(key, String(item))
        }
      })
      return
    }
    params.append(key, String(value))
  })
  const queryString = params.toString()
  return queryString ? `?${queryString}` : ''
}

function buildUrl(path, query) {
  const normalizedPath = path.startsWith('/') ? path : `/${path}`
  return `${API_BASE_URL}${normalizedPath}${buildQueryString(query)}`
}

/**
 * 后端实体主键是 19 位雪花 ID，超过 Number.MAX_SAFE_INTEGER。
 * 直接用 JSON.parse 会静默改掉末位数字，导致“详情能打开、下单传错 ID”这类很难排查的问题。
 * 这里在解析前只给超安全范围的整数字面量加引号，字符串内的数字不受影响。
 */
function quoteUnsafeJsonIntegers(jsonText) {
  const maxSafeInteger = 9007199254740991n
  let result = ''
  let inString = false
  let escaping = false

  for (let index = 0; index < jsonText.length; index += 1) {
    const char = jsonText[index]

    if (inString) {
      result += char
      if (escaping) {
        escaping = false
      } else if (char === '\\') {
        escaping = true
      } else if (char === '"') {
        inString = false
      }
      continue
    }

    if (char === '"') {
      inString = true
      result += char
      continue
    }

    if (char === '-' || (char >= '0' && char <= '9')) {
      const start = index
      if (char === '-') {
        index += 1
      }
      while (index < jsonText.length && jsonText[index] >= '0' && jsonText[index] <= '9') {
        index += 1
      }

      let isFloatingPoint = false
      if (jsonText[index] === '.') {
        isFloatingPoint = true
        index += 1
        while (index < jsonText.length && jsonText[index] >= '0' && jsonText[index] <= '9') {
          index += 1
        }
      }
      if (jsonText[index] === 'e' || jsonText[index] === 'E') {
        isFloatingPoint = true
        index += 1
        if (jsonText[index] === '+' || jsonText[index] === '-') {
          index += 1
        }
        while (index < jsonText.length && jsonText[index] >= '0' && jsonText[index] <= '9') {
          index += 1
        }
      }

      const token = jsonText.slice(start, index)
      const digits = token.startsWith('-') ? token.slice(1) : token
      let shouldQuote = false
      if (!isFloatingPoint && digits) {
        try {
          shouldQuote = BigInt(digits) > maxSafeInteger
        } catch {
          shouldQuote = false
        }
      }
      result += shouldQuote ? `"${token}"` : token
      index -= 1
      continue
    }

    result += char
  }

  return result
}

async function parseResponseBody(response) {
  if (response.status === 204) {
    return null
  }
  const text = await response.text()
  if (!text) {
    return null
  }
  try {
    return JSON.parse(quoteUnsafeJsonIntegers(text))
  } catch {
    throw new ApiRequestError(
      `服务返回了无法解析的响应（HTTP ${response.status}），请检查网关路由与 Vite 代理配置。`,
      { status: response.status }
    )
  }
}

function statusFallbackMessage(status) {
  if (status === 403) {
    return '当前账号没有权限执行该操作，请使用管理员账号或联系管理员。'
  }
  if (status === 404) {
    return '接口不存在（HTTP 404），请检查网关路由与服务路径前缀是否一致。'
  }
  if (status === 429) {
    return '请求过于频繁，已被限流，请稍后再试。'
  }
  if (status >= 500) {
    return `服务暂时不可用（HTTP ${status}），请查看对应服务日志后重试。`
  }
  return `请求失败（HTTP ${status}），请稍后重试。`
}

/**
 * @param {string} path 以 / 开头、不含 /api 的路径
 * @param {{method?: string, body?: any, query?: object, signal?: AbortSignal}} options
 */
export async function request(path, options = {}) {
  const { method = 'GET', body, query, signal } = options
  const headers = getAuthHeaders({
    Accept: 'application/json',
    ...(body !== undefined ? { 'Content-Type': 'application/json' } : {})
  })

  let response
  try {
    response = await fetch(buildUrl(path, query), {
      method,
      headers,
      body: body !== undefined ? JSON.stringify(body) : undefined,
      signal
    })
  } catch (error) {
    if (error?.name === 'AbortError') {
      throw error
    }
    throw new ApiRequestError(
      '无法连接后端服务，请确认统一网关（http://localhost:8080）已启动，然后重试。',
      { cause: error }
    )
  }

  let payload
  try {
    payload = await parseResponseBody(response)
  } catch (error) {
    // 401 的响应体也可能被代理换成 HTML，这时仍然必须先清登录态，不能因为解析失败而留在页面上。
    if (response.status === 401) {
      handleAuthFailure()
      throw new ApiRequestError('登录已过期，请重新登录。', { status: 401, code: 40100 })
    }
    throw error
  }

  // 网关在鉴权失败时直接返回 HTTP 401，业务服务也可能以 200 返回 40100，两种都要处理。
  if (response.status === 401 || payload?.code === 40100 || payload?.code === 40101) {
    handleAuthFailure()
    throw new ApiRequestError(payload?.message || '登录已过期，请重新登录。', {
      status: response.status,
      code: payload?.code,
      traceId: payload?.traceId
    })
  }

  if (!response.ok) {
    throw new ApiRequestError(
      payload?.message || statusFallbackMessage(response.status),
      { status: response.status, code: payload?.code, traceId: payload?.traceId }
    )
  }

  if (!payload || typeof payload !== 'object' || !Object.prototype.hasOwnProperty.call(payload, 'code')) {
    throw new ApiRequestError('服务响应格式不正确，缺少统一响应体 {code,message,data}。', {
      status: response.status
    })
  }

  if (payload.code !== 0) {
    throw new ApiRequestError(payload.message || '请求处理失败，请稍后重试。', {
      status: response.status,
      code: payload.code,
      traceId: payload.traceId
    })
  }

  return payload.data
}

export const http = {
  get(path, options = {}) {
    return request(path, { ...options, method: 'GET' })
  },
  post(path, body, options = {}) {
    return request(path, { ...options, method: 'POST', body })
  },
  put(path, body, options = {}) {
    return request(path, { ...options, method: 'PUT', body })
  },
  delete(path, options = {}) {
    return request(path, { ...options, method: 'DELETE' })
  }
}

/** 页面提示统一走这里，保证网络异常也能给出可操作的中文说明。 */
export function describeRequestError(error, fallback = '操作失败，请稍后重试。') {
  if (!error) {
    return fallback
  }
  if (error.name === 'AbortError') {
    return '请求已取消。'
  }
  if (error instanceof ApiRequestError) {
    return error.message
  }
  if (error instanceof TypeError) {
    return '网络请求失败，请确认后端服务可访问，并检查浏览器网络面板。'
  }
  return error.message || fallback
}
