package com.ticket.order.interfaces.dto;

import java.math.BigDecimal;

/**
 * 发起支付的返回信息，前端拿 payUrl 跳转收银台、拿 outOrderNo 轮询支付结果。
 */
public record PayInfoResponse(
        String outOrderNo,
        String payUrl,
        String channel,
        BigDecimal amount
) {
}
