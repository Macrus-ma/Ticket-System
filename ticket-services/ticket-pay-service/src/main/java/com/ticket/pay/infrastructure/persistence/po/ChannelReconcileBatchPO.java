package com.ticket.pay.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@TableName("d_pay_channel_reconcile_batch")
public class ChannelReconcileBatchPO extends BasePO {

    private String batchNo;
    private String channel;
    private String source;
    private LocalDateTime windowStart;
    private LocalDateTime windowEnd;
    private String status;
    private Integer scannedPaymentCount;
    private Integer scannedRefundCount;
    private Integer channelBillCount;
    private Integer findingCount;
    private String triggerType;
    private Long operatorId;
    private String errorMessage;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
}
