import { http } from './http'

export const baseDataApi = {
  /** 城市是节目筛选与新增节目的必备选项，公开接口无需登录。 */
  listCities() {
    return http.get('/base-data/areas/tree')
  }
}
