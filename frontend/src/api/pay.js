import { http } from './http'

export const payApi = {
  /**
   * 仅用于本地演示：Mock 渠道没有真实收银台，这里直接触发支付成功回调。
   * 支付服务实际映射：/pay/callback/mock（网关 /api/pay/callback/mock，StripPrefix=1 后命中）。
   */
  mockCallback(payload) {
    return http.post('/pay/callback/mock', payload)
  },

  /** 渠道对账只读查询（ADMIN）；手动补跑仍走 POST /pay/admin/reconcile。 */
  listReconcileBatches(limit = 50) {
    return http.get('/pay/admin/reconcile/batches', { query: { limit } })
  },

  getReconcileReport(batchNo) {
    return http.get(`/pay/admin/reconcile/batches/${encodeURIComponent(batchNo)}`)
  }
}
