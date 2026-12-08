package com.ticket.pay.domain.channel;

import java.math.BigDecimal;

/**
 * 渠道支付回调的领域对象。渠道实现用它完成验签和金额一致性校验。
 */
public record PayCallbackRequest(
        String outOrderNo,
        String tradeNumber,
        BigDecimal amount,
        String channel
) {
}
