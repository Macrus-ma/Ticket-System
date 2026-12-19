package com.ticket.order.domain.model;

import com.ticket.api.order.enums.OrderStatus;
import com.ticket.order.domain.service.OrderStateMachine;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 订单领域模型。
 * 状态变更只在模型内部完成，外部只能调用 cancel/pay/refund，
 * 这样状态机规则不会因为某个调用方漏写校验而被绕过。
 */
@Getter
@Setter
public class Order {

    private String orderNumber;
    private String clientToken;
    private Long userId;
    private Long programId;
    private String programTitle;
    private String venueName;
    private Long showTimeId;
    private LocalDateTime showTime;
    private LocalDateTime expireAt;
    private BigDecimal totalAmount;
    private OrderStatus status;
    private LocalDateTime payTime;
    private LocalDateTime cancelTime;
    private LocalDateTime createTime;
    private BigDecimal refundedAmount = BigDecimal.ZERO;
    private Integer refundedTicketCount = 0;
    private BigDecimal changeSupplementAmount = BigDecimal.ZERO;
    private BigDecimal changeRefundAmount = BigDecimal.ZERO;
    private List<OrderItem> items = new ArrayList<>();
    private List<OrderTicketUser> tickets = new ArrayList<>();

    /** 异步落单标记：事件已投递、消费方尚未落库时为 true（不持久化，仅用于响应） */
    private boolean pending;
    private Integer failureCode;
    private String failureReason;

    /** 取消（用户主动取消或超时关单）：只允许 待支付 → 已取消 */
    public void cancel(LocalDateTime now) {
        OrderStateMachine.requireTransition(status, OrderStatus.CANCEL);
        this.status = OrderStatus.CANCEL;
        this.cancelTime = now;
    }

    /** 支付成功：只允许 待支付 → 已支付；已取消的订单收到钱必须走退款而不是改状态 */
    public void pay(LocalDateTime now) {
        OrderStateMachine.requireTransition(status, OrderStatus.PAID);
        this.status = OrderStatus.PAID;
        this.payTime = now;
    }

    /** 退款成功：只允许 已支付 → 已退款 */
    public void refund() {
        OrderStateMachine.requireTransition(status, OrderStatus.REFUNDED);
        this.status = OrderStatus.REFUNDED;
    }

    /**
     * 按票退款台账落地：允许从已支付/部分退款继续累计，全部票退完或累计退款达到实付时进入已退款。
     * 退款金额与张数在模型内累加，调用方只需给出本次退款额与是否已全部退完。
     */
    public void applyTicketRefund(BigDecimal amount, int ticketCount, boolean allRefunded) {
        OrderStatus target = allRefunded ? OrderStatus.REFUNDED : OrderStatus.PARTIALLY_REFUNDED;
        OrderStateMachine.requireTransition(status, target);
        this.status = target;
        this.refundedAmount = (refundedAmount == null ? BigDecimal.ZERO : refundedAmount).add(amount);
        this.refundedTicketCount = (refundedTicketCount == null ? 0 : refundedTicketCount) + ticketCount;
    }

    public boolean isPaid() {
        return status == OrderStatus.PAID;
    }

    public boolean isRefunded() {
        return status == OrderStatus.REFUNDED;
    }

    /** 净实付：初始订单实付 + 改签补款成功 - 改签退差成功；退款上限与全退判定都以它为准 */
    public BigDecimal netPaidAmount() {
        BigDecimal base = totalAmount == null ? BigDecimal.ZERO : totalAmount;
        BigDecimal supplement = changeSupplementAmount == null ? BigDecimal.ZERO : changeSupplementAmount;
        BigDecimal changeRefund = changeRefundAmount == null ? BigDecimal.ZERO : changeRefundAmount;
        return base.add(supplement).subtract(changeRefund);
    }
}
