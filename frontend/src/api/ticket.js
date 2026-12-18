import { http } from './http'

export const ticketApi = {
  listTickets(params = {}) {
    return http.get('/ticket/tickets', { query: params })
  },

  getTicket(ticketCode, signal) {
    return http.get(`/ticket/tickets/${encodeURIComponent(ticketCode)}`, { signal })
  },

  getQrCode(ticketCode) {
    return http.get(`/ticket/tickets/${encodeURIComponent(ticketCode)}/qrcode`)
  },

  refundQuote(ticketCode) {
    return http.get(`/ticket/tickets/${encodeURIComponent(ticketCode)}/refund-quote`)
  },

  refundTicket(ticketCode) {
    return http.post(`/ticket/tickets/${encodeURIComponent(ticketCode)}/refund`)
  },

  getRefund(refundNo) {
    return http.get(`/ticket/refunds/${encodeURIComponent(refundNo)}`)
  },

  getChangeOptions(ticketCode) {
    return http.get(`/ticket/tickets/${encodeURIComponent(ticketCode)}/change-options`)
  },

  changeTicket(ticketCode, payload) {
    return http.post(`/ticket/tickets/${encodeURIComponent(ticketCode)}/change`, payload)
  },

  getChange(changeNo) {
    return http.get(`/ticket/changes/${encodeURIComponent(changeNo)}`)
  },

  verifyTicket(payload) {
    return http.post('/ticket/verify', payload)
  },

  revokeVerify(payload) {
    return http.post('/ticket/verify/revoke', payload)
  },

  listVerifyRecords(params = {}) {
    return http.get('/ticket/verify/records', { query: params })
  }
}
