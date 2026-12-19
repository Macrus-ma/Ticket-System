package com.ticket.pay.domain.channel;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 支付渠道主动查单结果。用于回调丢失时的补偿：只有 PAID 才允许确认支付并通知订单，
 * 金额由上层与本地支付单核对后再确认。
 */
public record PaymentQueryResult(Status status, String tradeNumber, BigDecimal amount, LocalDateTime paidTime) {

    public enum Status {
        NOT_FOUND, PENDING, PAID, CLOSED, UNKNOWN
    }

    public static PaymentQueryResult unknown() {
        return new PaymentQueryResult(Status.UNKNOWN, null, null, null);
    }

    public static PaymentQueryResult notFound() {
        return new PaymentQueryResult(Status.NOT_FOUND, null, null, null);
    }
}
