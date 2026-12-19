package com.ticket.pay.interfaces.dto;

import java.time.LocalDateTime;

public record ChannelReconcileBatchResponse(
        Long id,
        String batchNo,
        String channel,
        String source,
        LocalDateTime windowStart,
        LocalDateTime windowEnd,
        String status,
        int scannedPaymentCount,
        int scannedRefundCount,
        int channelBillCount,
        int findingCount,
        String triggerType,
        Long operatorId,
        String errorMessage,
        LocalDateTime startedAt,
        LocalDateTime finishedAt
) {
}
