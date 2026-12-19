package com.ticket.pay.domain.reconcile;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Getter
@Setter
public class ChannelReconcileFinding {

    private Long id;
    private String batchNo;
    /** PAY / REFUND */
    private String bizType;
    /** 支付单号或退款请求号 */
    private String bizNo;
    private String orderNumber;
    private String channel;
    private String channelTradeNo;
    private ChannelReconcileFindingType findingType;
    private ChannelReconcileSeverity severity;
    private String localStatus;
    private String channelStatus;
    private BigDecimal localAmount;
    private BigDecimal channelAmount;
    private String detail;
    private LocalDateTime checkedAt;
    private LocalDateTime createTime;
}
