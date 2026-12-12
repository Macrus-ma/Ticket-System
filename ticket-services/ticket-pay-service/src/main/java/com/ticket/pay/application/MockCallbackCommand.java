package com.ticket.pay.application;

import java.math.BigDecimal;

/**
 * 支付回调命令（应用层入参）。接口层把 HTTP DTO 转成它，
 * 让应用层不依赖 interfaces 层的类。
 */
public record MockCallbackCommand(
        String outOrderNo,
        String tradeNumber,
        BigDecimal amount
) {
}
