package com.ticket.ticket.domain.model;

import java.time.LocalDateTime;
import java.math.BigDecimal;

/**
 * 电子票改签申请：同一申请号承载目标库存锁定、票价差结算、换票与退差/迟到支付退款的幂等编排。
 * 状态：1处理中 2成功 3失败/已取消 4待补款。
 */
public record TicketChange(
        Long id,
        String changeNo,
        Long ticketId,
        String ticketCode,
        String orderNumber,
        Long userId,
        Long programId,
        Long fromShowTimeId,
        Long toShowTimeId,
        Long fromCategoryId,
        Long toCategoryId,
        String fromCategoryName,
        String toCategoryName,
        LocalDateTime fromShowTime,
        LocalDateTime toShowTime,
        String fromSeatNo,
        String toSeatNo,
        String fromSeatInfo,
        String toSeatInfo,
        Integer status,
        String failReason,
        Integer retryCount,
        LocalDateTime nextAttemptAt,
        LocalDateTime completedAt,
        LocalDateTime createTime,
        BigDecimal fromPrice,
        BigDecimal toPrice,
        BigDecimal priceDiff,
        String payChannel,
        String payBillNo,
        LocalDateTime payExpireAt,
        LocalDateTime paidTime,
        String refundRequestNo,
        String refundPurpose,
        Integer refundStatus,
        String refundFailReason
) {

    public static final int STATUS_PROCESSING = 1;
    public static final int STATUS_SUCCESS = 2;
    public static final int STATUS_FAILED = 3;
    public static final int STATUS_PENDING_PAY = 4;

    public static final int REFUND_STATUS_NONE = 0;
    public static final int REFUND_STATUS_PROCESSING = 1;
    public static final int REFUND_STATUS_SUCCESS = 2;
    public static final int REFUND_STATUS_FAILED = 3;

    public static final String REFUND_PURPOSE_CHANGE_REFUND = "CHANGE_REFUND";
    public static final String REFUND_PURPOSE_LATE_PAYMENT = "LATE_PAYMENT";
}
