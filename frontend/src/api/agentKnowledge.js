import { http } from './http'

/**
 * 知识库版本管理接口（ADMIN）。路径前缀走网关 /api/agent/admin/knowledge，
 * 与 AgentKnowledgeAdminController 一一对应；路由与导航由主代理统一接入。
 */
export const agentKnowledgeApi = {
  status() {
    return http.get('/agent/admin/knowledge/status')
  },

  listVersions() {
    return http.get('/agent/admin/knowledge/versions')
  },

  createDraft(payload = {}) {
    return http.post('/agent/admin/knowledge/versions', payload)
  },

  publish(versionId) {
    return http.post(`/agent/admin/knowledge/versions/${encodeURIComponent(versionId)}/publish`)
  },

  rollback(versionId) {
    return http.post(`/agent/admin/knowledge/versions/${encodeURIComponent(versionId)}/rollback`)
  },

  reindex(versionId, reembed = false) {
    return http.post(
      `/agent/admin/knowledge/versions/${encodeURIComponent(versionId)}/reindex${reembed ? '?reembed=true' : ''}`
    )
  }
}
