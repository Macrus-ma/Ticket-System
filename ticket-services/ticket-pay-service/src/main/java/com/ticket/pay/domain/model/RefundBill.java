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

    private Long id;
    private String outOrderNo;
    private Long payBillId;
    private String orderNumber;
    private Integer refundScene;
    private BigDecimal amount;
    private Integer status;
    private String reason;
    private LocalDateTime refundTime;
    private boolean orderSynchronized;
    private LocalDateTime createTime;
}
