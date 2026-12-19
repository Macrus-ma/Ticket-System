package com.ticket.pay.domain.reconcile;

import java.time.LocalDateTime;

/**
 * 对账命令。from 包含、to 不包含；渠道默认 ALIPAY。
 */
public record ChannelReconcileCommand(
        String channel,
        LocalDateTime from,
        LocalDateTime to,
        String triggerType,
        Long operatorId
) {
}
