package com.ticket.pay.interfaces.dto;

import java.math.BigDecimal;

/**
 * 支付创建响应：前端拿 payUrl 跳转收银台、拿 outOrderNo 轮询支付结果。
 */
public record PayInfoResponse(
        String outOrderNo,
        String payUrl,
        String channel,
        BigDecimal amount
) {
}
