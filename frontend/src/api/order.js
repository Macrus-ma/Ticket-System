import { http } from './http'

export const orderApi = {
  createOrder(payload) {
    return http.post('/order/orders', payload)
  },

  listOrders(params = {}) {
    return http.get('/order/orders', { query: params })
  },

  getOrder(orderNumber) {
    return http.get(`/order/orders/${encodeURIComponent(orderNumber)}`)
  },

  cancelOrder(orderNumber) {
    return http.post(`/order/orders/${encodeURIComponent(orderNumber)}/cancel`)
  },

  /** 创建支付单，返回 { outOrderNo, payUrl, channel, amount }。 */
  payOrder(orderNumber) {
    return http.post(`/order/orders/${encodeURIComponent(orderNumber)}/pay`)
  }
}
