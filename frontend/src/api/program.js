import { http } from './http'

export const programApi = {
  listPrograms(params = {}) {
    return http.get('/program/programs', { query: params })
  },

  getProgram(programId) {
    return http.get(`/program/programs/${programId}`)
  },

  listTicketCategories(programId, showTimeId) {
    return http.get(`/program/programs/${programId}/categories`, { query: { showTimeId } })
  },

  getSeatMap(programId, categoryId, showTimeId) {
    return http.get(`/program/programs/${programId}/seat-map`, {
      query: { categoryId, showTimeId }
    })
  },

  /** 新增场次接口：返回结构暂未在契约中细化，页面会做字段归一化。 */
  listShowTimes(programId) {
    return http.get(`/program/programs/${programId}/show-times`)
  },

  /** 节目分组：同系列多场演出，列表页暂不强制依赖该数据。 */
  listGroups() {
    return http.get('/program/groups')
  },

  /** 节目分类是既有接口，用于筛选与后台表单。 */
  listProgramCategories() {
    return http.get('/program/categories')
  }
}
