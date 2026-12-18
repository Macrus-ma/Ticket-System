package com.ticket.api.ticket.event;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 订单支付成功事件，Kafka 主题默认 order-paid，由订单发件箱保证至少一次投递，票务消费端按订单号幂等出票。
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
