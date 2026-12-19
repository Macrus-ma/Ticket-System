package com.ticket.pay.domain.model;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 退款单领域模型。out_order_no 唯一；refundScene 区分旧的整单退款（1，触发订单回写与整单库存释放）
 * 和票务服务编排的票级退款（2，金额可部分、只回写支付退款单本身，订单台账由票务服务维护）。
 */
@Getter
@Setter
public class RefundBill {

    public static final int STATUS_PROCESSING = 1;
    public static final int STATUS_SUCCESS = 2;
    public static final int STATUS_FAILED = 3;
    public static final int SCENE_LEGACY = 1;
    public static final int SCENE_TICKET = 2;
    public static final String BIZ_TICKET_REFUND = "TICKET_REFUND";
    public static final String BIZ_CHANGE_REFUND = "CHANGE_REFUND";
    public static final String BIZ_LATE_PAYMENT = "LATE_PAYMENT";
    public static final String BIZ_ORDER_REFUND = "ORDER_REFUND";

    private Long id;
    private String outOrderNo;
    private Long payBillId;
    private String orderNumber;
    private String bizType;
    private String bizNo;
    /** 聚合成父请求后，子退款单通过它指向父请求号；普通退款为空。 */
    private String parentRefundRequestNo;
    /** 1 聚合父请求汇总行，不参与渠道处理/重试/可退金额计算。 */
    private Integer aggregateFlag;
    /** 实际处理退款的支付单渠道（聚合父请求为空）。 */
    private String channel;
    private Integer refundScene;
    private BigDecimal amount;
    private Integer status;
    private String reason;
    private String failReason;
    private LocalDateTime refundTime;
    private boolean orderSynchronized;
    private LocalDateTime createTime;
    /** 非持久化汇总值：父请求下已成功子单金额，用于调用方判断部分退款已发生。 */
    private BigDecimal successAmount;

    public boolean isAggregate() {
        return Integer.valueOf(1).equals(aggregateFlag);
    }
}
