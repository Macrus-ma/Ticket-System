package com.ticket.pay.domain.channel;

/**
 * 渠道创建支付的结果。payUrl 只在支付服务内部返回给前端，不落库。
 */
public record PayCreateResult(
        String outOrderNo,
        String payUrl,
        String channel
) {
}
