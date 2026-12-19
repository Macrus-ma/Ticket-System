package com.ticket.pay.interfaces.dto;

import java.time.LocalDateTime;

/**
 * 手动对账请求；from/to 为空时默认前一自然日。
 */
public record ChannelReconcileRequest(
        String channel,
        LocalDateTime from,
        LocalDateTime to
) {
}
