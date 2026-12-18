export const DEVICE_ID_KEY = 'ticket_device_id'

let memoryId = ''

function randomId() {
  if (typeof globalThis.crypto !== 'undefined') {
    if (typeof globalThis.crypto.randomUUID === 'function') {
      return globalThis.crypto.randomUUID()
    }
    if (typeof globalThis.crypto.getRandomValues === 'function') {
      const bytes = new Uint8Array(16)
      globalThis.crypto.getRandomValues(bytes)
      return Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('')
    }
  }
  return `device-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 12)}`
}

function safeLocalStorage() {
  try {
    return globalThis.localStorage
  } catch {
    return null
  }
}

/**
 * 匿名设备标识：只用于风控的频率与关联账号识别，不包含任何个人信息。
 * 正常情况持久化到 localStorage；隐私模式/存储不可用时退化为当前页面内存中的临时 ID。
 */
export function getDeviceId(storage = safeLocalStorage()) {
  try {
    const existing = storage?.getItem?.(DEVICE_ID_KEY)
    if (existing) {
      return existing
    }
    const created = randomId()
    storage?.setItem?.(DEVICE_ID_KEY, created)
    return created
  } catch {
    if (!memoryId) {
      memoryId = randomId()
    }
    return memoryId
  }
}
