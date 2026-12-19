package com.ticket.pay.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Getter
@Setter
@TableName("d_pay_channel_reconcile_finding")
public class ChannelReconcileFindingPO extends BasePO {

    private String batchNo;
    private String bizType;
    private String bizNo;
    private String orderNumber;
    private String channel;
    private String channelTradeNo;
    private String findingType;
    private String severity;
    private String localStatus;
    private String channelStatus;
    private BigDecimal localAmount;
    private BigDecimal channelAmount;
    private String detail;
    private LocalDateTime checkedAt;
}
