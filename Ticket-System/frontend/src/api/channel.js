import { http } from './http'

/**
 * 渠道管理只提交业务字段，密钥类字段一律不放进前端表单，
 * 避免把渠道私钥/签名密钥带到浏览器与页面日志里。
 * 路径按需求契约走 /base-data/channel/admin/channels；当前后端控制器的 /channel 前缀与网关
 * StripPrefix=1 之后的结果不一致，联调时需要后端确认前缀映射。
 */
export const channelApi = {
  listChannels() {
    return http.get('/base-data/channel/admin/channels')
  },

  createChannel(payload) {
    return http.post('/base-data/channel/admin/channels', payload)
  },

  updateChannel(channelId, payload) {
    return http.put(`/base-data/channel/admin/channels/${channelId}`, payload)
  },

  deleteChannel(channelId) {
    return http.delete(`/base-data/channel/admin/channels/${channelId}`)
  }
}
