package com.ticket.trade.entity.ticket;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 电子票退款申请。refund_type 1 为票级退票，2 为出票失败整单自动退款。
 * 状态：1处理中 2成功 3失败；提交后不可撤销，失败时由调用方负责回滚票/提醒。
 */
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_ticket_refund")
public class TicketRefund {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String refundNo;
    private Integer refundType;
    private Long ticketId;
    @Builder.Default
    private String ticketCode = "";
    private String orderNumber;
    private Long userId;
    private BigDecimal paidAmount;
    @Builder.Default
    private BigDecimal feeAmount = BigDecimal.ZERO;
    private BigDecimal refundAmount;
    @Builder.Default
    private BigDecimal feeRate = BigDecimal.ZERO;
    private Integer status;
    @Builder.Default
    private String reason = "";
    @Builder.Default
    private String failReason = "";
    @Builder.Default
    private Integer retryCount = 0;
    @Builder.Default
    private LocalDateTime nextAttemptAt = LocalDateTime.now();
    private LocalDateTime completedAt;
    @Builder.Default
    private LocalDateTime createTime = LocalDateTime.now();

    public static final int TYPE_TICKET = 1;
    public static final int TYPE_ISSUE_FAILURE = 2;
    public static final int STATUS_PROCESSING = 1;
    public static final int STATUS_SUCCESS = 2;
    public static final int STATUS_FAILED = 3;
}
