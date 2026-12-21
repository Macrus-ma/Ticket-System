package com.ticket.pay.channel;

/**
 * 渠道退款结果。message 用于失败时给出可排查的中文原因。
 */
public record RefundResult(
        boolean success,
        String message
) {
}
