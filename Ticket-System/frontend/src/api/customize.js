import { http } from './http'

/**
 * 限流规则服务的字段契约尚未细化，这里保持最小 CRUD 封装；
 * 字段归一化放在 Admin.vue，避免 API 层猜测后端结构。
 */
export const customizeApi = {
  listRules() {
    return http.get('/customize/admin/rules')
  },

  createRule(payload) {
    return http.post('/customize/admin/rules', payload)
  },

  updateRule(ruleId, payload) {
    return http.put(`/customize/admin/rules/${ruleId}`, payload)
  },

  /** 列表开关只改一个字段，避免完整 PUT 漏传 paths/limit 等必填项。 */
  changeEnabled(ruleId, enabled) {
    return http.put(`/customize/admin/rules/${ruleId}/enabled`, undefined, {
      query: { enabled: Boolean(enabled) }
    })
  },

  deleteRule(ruleId) {
    return http.delete(`/customize/admin/rules/${ruleId}`)
  }
}
