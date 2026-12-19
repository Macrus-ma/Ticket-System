package com.ticket.order.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Getter
@Setter
@TableName("d_order_refund_ledger")
public class OrderRefundLedgerPO extends BasePO {

    private String orderNumber;
    private String ticketRefundNo;
    private String ledgerType;
    private Long ticketId;
    private String ticketCode;
    private BigDecimal refundAmount;
    private BigDecimal feeAmount;
    private LocalDateTime refundedAt;
}
