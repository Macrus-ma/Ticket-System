package com.ticket.ticket.domain.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 电子票退款申请。refund_type 1 为票级退票，2 为出票失败整单自动退款。
 * 状态：1处理中 2成功 3失败；提交后不可撤销，失败时由调用方负责回滚票/提醒。
 */
public record TicketRefund(
        Long id,
        String refundNo,
        Integer refundType,
        Long ticketId,
        String ticketCode,
        String orderNumber,
        Long userId,
        BigDecimal paidAmount,
        BigDecimal feeAmount,
        BigDecimal refundAmount,
        BigDecimal feeRate,
        Integer status,
        String reason,
        String failReason,
        Integer retryCount,
        LocalDateTime nextAttemptAt,
        LocalDateTime completedAt,
        LocalDateTime createTime
) {

    public static final int TYPE_TICKET = 1;
    public static final int TYPE_ISSUE_FAILURE = 2;
    public static final int STATUS_PROCESSING = 1;
    public static final int STATUS_SUCCESS = 2;
    public static final int STATUS_FAILED = 3;
}
