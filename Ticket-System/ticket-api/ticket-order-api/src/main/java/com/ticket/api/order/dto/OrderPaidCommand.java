package com.ticket.api.order.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 支付成功通知（支付服务回调订单服务）。tradeNumber 用于对账。
 */
public record OrderPaidCommand(
        String orderNumber,
        String tradeNumber,
        BigDecimal payAmount,
        LocalDateTime payTime
) {
}
