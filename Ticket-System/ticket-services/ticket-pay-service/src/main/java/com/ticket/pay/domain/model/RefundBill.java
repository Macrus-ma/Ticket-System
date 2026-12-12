package com.ticket.pay.domain.model;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 退款单领域模型。order_number 唯一约束保证一个订单最多退款一次，
 * 这是比“先查后插”更可靠的幂等保证。
 */
@Getter
@Setter
public class RefundBill {

    public static final int STATUS_PROCESSING = 1;
    public static final int STATUS_SUCCESS = 2;
    public static final int STATUS_FAILED = 3;

    private Long id;
    private String outOrderNo;
    private Long payBillId;
    private String orderNumber;
    private BigDecimal amount;
    private Integer status;
    private String reason;
    private LocalDateTime refundTime;
    private boolean orderSynchronized;
    private LocalDateTime createTime;
}
