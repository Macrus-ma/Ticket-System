package com.ticket.pay.domain.reconcile;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
public class ChannelReconcileBatch {

    private Long id;
    private String batchNo;
    private String channel;
    private ChannelReconcileSource source;
    private LocalDateTime windowStart;
    private LocalDateTime windowEnd;
    private ChannelReconcileStatus status;
    private int scannedPaymentCount;
    private int scannedRefundCount;
    private int channelBillCount;
    private int findingCount;
    private String triggerType;
    private Long operatorId;
    private String errorMessage;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private LocalDateTime createTime;
}
