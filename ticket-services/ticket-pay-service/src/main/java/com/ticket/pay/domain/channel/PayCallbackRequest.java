package com.ticket.pay.domain.channel;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 渠道支付回调的领域对象。渠道实现用它完成验签和金额一致性校验。
 */
public record PayCallbackRequest(
        String outOrderNo,
        String tradeNumber,
        BigDecimal amount,
        String channel,
        /** 渠道原始回调参数（已做表单解码），用于验签；Mock 渠道没有原始签名参数时为空 Map。 */
        Map<String, String> rawParams
) {

    public PayCallbackRequest(String outOrderNo, String tradeNumber, BigDecimal amount, String channel) {
        this(outOrderNo, tradeNumber, amount, channel, Map.of());
    }
}
