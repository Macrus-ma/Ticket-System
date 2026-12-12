import { http } from './http'

/** 节目管理端与 ES 运维接口，均要求 ADMIN 角色。 */
export const adminApi = {
  createProgram(payload) {
    return http.post('/program/admin/programs', payload)
  },

  updateProgram(programId, payload) {
    return http.put(`/program/admin/programs/${programId}`, payload)
  },

  changeProgramStatus(programId, status) {
    // 状态通过 query 传，不发送 JSON body，避免部分网关/服务对空 body 的 Content-Type 处理差异。
    return http.post(`/program/admin/programs/${programId}/status`, undefined, {
      query: { status }
    })
  },

  reindexElasticsearch() {
    return http.post('/program/admin/es/reindex')
  },

  getElasticsearchStatus() {
    return http.get('/program/admin/es/status')
  }
}
