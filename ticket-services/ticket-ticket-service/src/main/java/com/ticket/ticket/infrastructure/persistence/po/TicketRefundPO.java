package com.ticket.ticket.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Getter
@Setter
@TableName("d_ticket_refund")
public class TicketRefundPO {

    @TableId(type = IdType.INPUT)
    private Long id;

    private String refundNo;
    private Integer refundType;
    private Long ticketId;
    private String ticketCode;
    private String orderNumber;
    private Long userId;
    private BigDecimal paidAmount;
    private BigDecimal feeAmount;
    private BigDecimal refundAmount;
    private BigDecimal feeRate;
    private Integer status;
    private String reason;
    private String failReason;
    private Integer retryCount;
    private LocalDateTime nextAttemptAt;
    private LocalDateTime completedAt;
    private LocalDateTime createTime;
}
