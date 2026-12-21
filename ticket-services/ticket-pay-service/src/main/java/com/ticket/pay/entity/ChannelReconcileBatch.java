package com.ticket.pay.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import com.ticket.pay.enums.ChannelReconcileSource;
import com.ticket.pay.enums.ChannelReconcileStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_pay_channel_reconcile_batch")
public class ChannelReconcileBatch extends BasePO {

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
}
