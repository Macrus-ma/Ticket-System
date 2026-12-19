package com.ticket.api.notification.event;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 按票退票成功事件。事件信封里的 orderNumber/userId 已足够定位用户与订单，
 * 这里只放展示票面与退款金额所需的快照，避免通知服务反查交易核心。
 */
public record TicketRefundedPayload(
        String refundNo,
        String ticketCode,
        String programTitle,
        LocalDateTime showTime,
        String categoryName,
        BigDecimal paidAmount,
        BigDecimal feeAmount,
        BigDecimal refundAmount,
        String reason,
        LocalDateTime refundTime
) {
}
