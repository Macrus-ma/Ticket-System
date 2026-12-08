import { http } from './http'

/** 购票人接口和用户服务同域，单独拆出来避免订单页面反向依赖 auth 模块。 */
export const userApi = {
  listTicketUsers() {
    return http.get('/user/ticket-users')
  },

  createTicketUser(payload) {
    return http.post('/user/ticket-users', payload)
  }
}
