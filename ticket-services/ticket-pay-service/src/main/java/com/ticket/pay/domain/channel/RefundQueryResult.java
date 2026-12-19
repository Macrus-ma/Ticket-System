package com.ticket.pay.domain.channel;

import java.math.BigDecimal;

/**
 * 渠道退款查询结果。金额用于渠道对账；退款状态机本身只消费 status。
 */
public record RefundQueryResult(PaymentChannel.RefundQueryStatus status, BigDecimal amount) {
}
