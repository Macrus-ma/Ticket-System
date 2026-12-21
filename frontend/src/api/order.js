import { http } from './http'

export const orderApi = {
  createOrder(payload, signal) {
    return http.post('/order/orders', payload, { signal })
  },

  listOrders(params = {}) {
    return http.get('/order/orders', { query: params })
  },

  getOrder(orderNumber, signal) {
    return http.get(`/order/orders/${encodeURIComponent(orderNumber)}`, { signal })
  },

  getStatus(orderNumber, signal) {
    return http.get(`/order/orders/${encodeURIComponent(orderNumber)}/status`, { signal })
  },

  cancelOrder(orderNumber) {
    return http.post(`/order/orders/${encodeURIComponent(orderNumber)}/cancel`)
  },

  /** 创建支付单，返回 { outOrderNo, payUrl, channel, amount }。 */
  payOrder(orderNumber) {
    return http.post(`/order/orders/${encodeURIComponent(orderNumber)}/pay`)
  }
}
