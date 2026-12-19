package com.ticket.pay.interfaces.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record ChannelReconcileFindingResponse(
        Long id,
        String bizType,
        String bizNo,
        String orderNumber,
        String channel,
        String channelTradeNo,
        String findingType,
        String findingLabel,
        String severity,
        String localStatus,
        String channelStatus,
        BigDecimal localAmount,
        BigDecimal channelAmount,
        String detail,
        LocalDateTime checkedAt
) {
}
