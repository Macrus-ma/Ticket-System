const MAX_ATTEMPTS = 5
const RETRY_DELAY = 1200

function waitForRetry(signal) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      signal.removeEventListener('abort', cancel)
      resolve()
    }, RETRY_DELAY)

    function cancel() {
      clearTimeout(timer)
      reject(signal.reason)
    }

    signal.addEventListener('abort', cancel, { once: true })
  })
}

// 首次直接查详情，仅对尚未落库的订单轮询状态。失败结果无需再加载购票人。
export async function loadCreatedOrder(api, orderNumber, signal) {
  let pending = false
  for (let attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
    signal.throwIfAborted()
    try {
      const result = pending
        ? await api.getStatus(orderNumber, signal)
        : await api.getOrder(orderNumber, signal)

      if (!result.pending) {
        if (pending && !result.failureCode && !result.failureReason) {
          return await api.getOrder(orderNumber, signal)
        }
        return result
      }
      pending = true
      if (attempt === MAX_ATTEMPTS) return result
    } catch (error) {
      // 网络中断、服务暂不可用或请求记录尚不可见时才重试。
      const retryable = !error.status || error.status >= 500 || error.code === 40402
      if (signal.aborted || !retryable || attempt === MAX_ATTEMPTS) throw error
    }
    signal.throwIfAborted()
    await waitForRetry(signal)
  }
}
