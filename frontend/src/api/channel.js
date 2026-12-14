import { http } from './http'

/**
 * 渠道管理只提交业务字段，密钥类字段一律不放进前端表单，
 * 避免把渠道私钥/签名密钥带到浏览器与页面日志里。
 * 网关只去掉 /api 前缀，后端 ChannelAdminController 保留了 /base-data 映射。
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
