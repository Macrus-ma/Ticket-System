package com.ticket.api.pay.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 退款单。
 * status 与支付服务 RefundBill 的常量保持一致：1 处理中、2 成功、3 失败。
 */
public record RefundBillDTO(
        Long id,
        String outOrderNo,
        Long payBillId,
        BigDecimal amount,
        Integer status,
        LocalDateTime refundTime,
        boolean orderSynchronized
) {

    public RefundBillDTO(Long id, String outOrderNo, Long payBillId, BigDecimal amount, Integer status,
                         LocalDateTime refundTime) {
        this(id, outOrderNo, payBillId, amount, status, refundTime, false);
    }

    public static final int STATUS_PROCESSING = 1;

    public static final int STATUS_SUCCESS = 2;

    public static final int STATUS_FAILED = 3;
}
