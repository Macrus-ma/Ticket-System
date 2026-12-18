import { http } from './http'

/**
 * 票务管理端与用户角色管理接口，均要求 ADMIN 角色。
 */
export const ticketAdminApi = {
  getPurchaseRules() {
    return http.get('/ticket/admin/purchase-rules')
  },

  savePurchaseRule(programId, payload) {
    return http.put(`/ticket/admin/purchase-rules/${encodeURIComponent(programId)}`, payload)
  },

  deletePurchaseRule(programId) {
    return http.delete(`/ticket/admin/purchase-rules/${encodeURIComponent(programId)}`)
  },

  listRiskRules() {
    return http.get('/ticket/admin/risk/rules')
  },

  createRiskRule(payload) {
    return http.post('/ticket/admin/risk/rules', payload)
  },

  updateRiskRule(ruleId, payload) {
    return http.put(`/ticket/admin/risk/rules/${encodeURIComponent(ruleId)}`, payload)
  },

  setRiskRuleEnabled(ruleId, enabled) {
    return http.put(`/ticket/admin/risk/rules/${encodeURIComponent(ruleId)}/enabled`, { enabled })
  },

  deleteRiskRule(ruleId) {
    return http.delete(`/ticket/admin/risk/rules/${encodeURIComponent(ruleId)}`)
  },

  listBlacklist() {
    return http.get('/ticket/admin/risk/blacklist')
  },

  addBlacklist(payload) {
    return http.post('/ticket/admin/risk/blacklist', payload)
  },

  removeBlacklist(id) {
    return http.delete(`/ticket/admin/risk/blacklist/${encodeURIComponent(id)}`)
  },

  pageRiskDecisions(params = {}) {
    return http.get('/ticket/admin/risk/decisions', { query: params })
  },

  backfill(payload = {}) {
    return http.post('/ticket/admin/backfill', payload)
  },

  listVerifiers(userId) {
    return http.get('/ticket/admin/verifiers', {
      query: userId ? { userId } : {}
    })
  },

  grantVerifier(payload) {
    return http.post('/ticket/admin/verifiers', payload)
  },

  disableVerifier(id) {
    return http.delete(`/ticket/admin/verifiers/${encodeURIComponent(id)}`)
  },

  searchUsers(params = {}) {
    return http.get('/user/admin/users', { query: params })
  },

  changeUserRole(userId, role) {
    return http.put(`/user/admin/users/${encodeURIComponent(userId)}/role`, { role })
  }
}
