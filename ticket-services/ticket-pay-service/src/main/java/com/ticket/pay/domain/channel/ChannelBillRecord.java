package com.ticket.pay.domain.channel;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 渠道日账单中的一行流水（交易或退款）。金额统一为绝对值，业务类型由 type 区分。
 */
public record ChannelBillRecord(
        Type type,
        String outTradeNo,
        String tradeNo,
        BigDecimal amount,
        String refundRequestNo,
        LocalDateTime tradeTime
) {

    public enum Type {
        PAYMENT, REFUND
    }
}
