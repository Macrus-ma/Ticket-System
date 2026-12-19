package com.ticket.api.ticket.event;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 订单支付成功事件：交易核心在 markPaid 本地事务内构建并直接交给票务模块按订单号幂等出票，
 * 不再经 Kafka/发件箱（保留事件结构便于票务模块与旧契约字段兼容）。
 */
public record OrderPaidEvent(
        String eventId,
        String orderNumber,
        Long userId,
        Long programId,
        String programTitle,
        String venueName,
        Long showTimeId,
        LocalDateTime showTime,
        Long categoryId,
        String categoryName,
        BigDecimal unitPrice,
        Integer quantity,
        BigDecimal totalAmount,
        LocalDateTime payTime,
        List<OrderPaidTicket> tickets
) {
}
