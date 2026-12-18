import test from 'node:test'
import assert from 'node:assert/strict'
import { DEVICE_ID_KEY, getDeviceId } from '../src/utils/deviceId.js'

function fakeStorage(initial = {}) {
  const values = new Map(Object.entries(initial))
  return {
    getItem(key) {
      return values.has(key) ? values.get(key) : null
    },
    setItem(key, value) {
      values.set(key, String(value))
    }
  }
}

test('首次调用生成并持久化匿名设备ID，后续调用复用同一个', () => {
  const storage = fakeStorage()
  const first = getDeviceId(storage)
  assert.equal(typeof first, 'string')
  assert.ok(first.length >= 16)
  assert.equal(storage.getItem(DEVICE_ID_KEY), first)
  assert.equal(getDeviceId(storage), first)
})

test('已存在的设备ID不会被覆盖', () => {
  const storage = fakeStorage({ [DEVICE_ID_KEY]: 'existing-device-id' })
  assert.equal(getDeviceId(storage), 'existing-device-id')
})

test('存储抛错时退化为内存ID，不中断请求', () => {
  const storage = {
    getItem() {
      throw new Error('private mode')
    },
    setItem() {
      throw new Error('private mode')
    }
  }
  const first = getDeviceId(storage)
  assert.ok(first.length > 0)
  assert.equal(getDeviceId(storage), first)
})
