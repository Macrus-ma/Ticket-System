package com.ticket.trade.entity.order;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订单退款台账：每成功一张票的退款/改签补款/改签退差记一行，ticketRefundNo 作为业务号唯一，供补偿重试幂等。
 */
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_order_refund_ledger")
public class OrderRefundLedger extends BasePO {

    public static final String TYPE_TICKET_REFUND = "TICKET_REFUND";
    public static final String TYPE_CHANGE_SUPPLEMENT = "CHANGE_SUPPLEMENT";
    public static final String TYPE_CHANGE_REFUND = "CHANGE_REFUND";

    private String orderNumber;
    private String ticketRefundNo;
    @Builder.Default
    private String ledgerType = TYPE_TICKET_REFUND;
    private Long ticketId;
    private String ticketCode;
    private BigDecimal refundAmount;
    @Builder.Default
    private BigDecimal feeAmount = BigDecimal.ZERO;
    private LocalDateTime refundedAt;
}
