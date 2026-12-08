package com.ticket.api.pay.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 支付单。outOrderNo 全局唯一，是支付幂等与对账的业务主键。
 * payUrl 由支付渠道生成（Mock 渠道为 mock://pay/{outOrderNo}），前端据此跳转收银台。
 */
public record PayBillDTO(
        Long id,
        String outOrderNo,
        String orderNumber,
        Long userId,
        BigDecimal amount,
        String channel,
        Integer status,
        String tradeNumber,
        LocalDateTime payTime,
        LocalDateTime createTime,
        String payUrl
) {
}
