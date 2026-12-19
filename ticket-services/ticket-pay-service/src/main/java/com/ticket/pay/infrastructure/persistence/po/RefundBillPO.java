package com.ticket.pay.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 退款单 PO。
 */
@Getter
@Setter
@TableName("d_refund_bill")
public class RefundBillPO extends BasePO {

    private String outOrderNo;
    private Long payBillId;
    private String orderNumber;
    private String bizType;
    private String bizNo;
    private String parentRefundRequestNo;
    private Integer aggregateFlag;
    private String channel;
    private Integer refundScene;
    private BigDecimal amount;
    private Integer status;
    private String reason;
    private String failReason;
    private LocalDateTime refundTime;
    private LocalDateTime nextAttemptAt;
    private Boolean orderSynchronized;
}
