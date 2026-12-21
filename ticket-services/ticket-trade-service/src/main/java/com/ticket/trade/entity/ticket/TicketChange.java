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
 * 电子票改签申请：同一申请号承载目标库存锁定、票价差结算、换票与退差/迟到支付退款的幂等编排。
 * 状态：1处理中 2成功 3失败/已取消 4待补款。
 */
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_ticket_change")
public class TicketChange {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String changeNo;
    private Long ticketId;
    private String ticketCode;
    private String orderNumber;
    private Long userId;
    private Long programId;
    private Long fromShowTimeId;
    private Long toShowTimeId;
    private Long fromCategoryId;
    private Long toCategoryId;
    @Builder.Default
    private String fromCategoryName = "";
    @Builder.Default
    private String toCategoryName = "";
    private LocalDateTime fromShowTime;
    private LocalDateTime toShowTime;
    private String fromSeatNo;
    private String toSeatNo;
    @Builder.Default
    private String fromSeatInfo = "";
    @Builder.Default
    private String toSeatInfo = "";
    private Integer status;
    @Builder.Default
    private String failReason = "";
    @Builder.Default
    private Integer retryCount = 0;
    @Builder.Default
    private LocalDateTime nextAttemptAt = LocalDateTime.now();
    private LocalDateTime completedAt;
    @Builder.Default
    private LocalDateTime createTime = LocalDateTime.now();
    private BigDecimal fromPrice;
    @Builder.Default
    private BigDecimal toPrice = BigDecimal.ZERO;
    @Builder.Default
    private BigDecimal priceDiff = BigDecimal.ZERO;
    @Builder.Default
    private String payChannel = "";
    private String payBillNo;
    private LocalDateTime payExpireAt;
    private LocalDateTime paidTime;
    private String refundRequestNo;
    @Builder.Default
    private String refundPurpose = "";
    @Builder.Default
    private Integer refundStatus = TicketChange.REFUND_STATUS_NONE;
    @Builder.Default
    private String refundFailReason = "";

    public static final int STATUS_PROCESSING = 1;
    public static final int STATUS_SUCCESS = 2;
    public static final int STATUS_FAILED = 3;
    public static final int STATUS_PENDING_PAY = 4;

    public static final int REFUND_STATUS_NONE = 0;
    public static final int REFUND_STATUS_PROCESSING = 1;
    public static final int REFUND_STATUS_SUCCESS = 2;
    public static final int REFUND_STATUS_FAILED = 3;

    public static final String REFUND_PURPOSE_CHANGE_REFUND = "CHANGE_REFUND";
    public static final String REFUND_PURPOSE_LATE_PAYMENT = "LATE_PAYMENT";
}
