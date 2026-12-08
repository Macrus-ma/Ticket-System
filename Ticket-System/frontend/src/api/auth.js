import { http } from './http'

export const authApi = {
  getCaptcha() {
    return http.get('/user/auth/captcha')
  },

  /**
   * 手机号或邮箱登录由页面决定传哪个字段；captcha 字段在登录页是可选项。
   */
  login(payload) {
    return http.post('/user/auth/login', payload)
  },

  register(payload) {
    return http.post('/user/auth/register', payload)
  },

  logout() {
    return http.post('/user/auth/logout')
  }
}
