package com.ticket.pay.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import com.ticket.pay.enums.ChannelReconcileFindingType;
import com.ticket.pay.enums.ChannelReconcileSeverity;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_pay_channel_reconcile_finding")
public class ChannelReconcileFinding extends BasePO {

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
}
