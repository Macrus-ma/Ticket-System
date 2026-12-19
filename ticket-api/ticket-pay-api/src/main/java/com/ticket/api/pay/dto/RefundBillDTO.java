package com.ticket.api.pay.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 退款单。
 * status 与支付服务 RefundBill 的常量保持一致：1 处理中、2 成功、3 失败。
 * 跨多张支付单拆分退款时 outOrderNo 是调用方传入的退款请求号（聚合汇总行），
 * aggregate=true；successAmount 表示该请求已成功退回的金额，供调用方判断部分成功。
 */
public record RefundBillDTO(
        Long id,
        String outOrderNo,
        Long payBillId,
        BigDecimal amount,
        Integer status,
        LocalDateTime refundTime,
        boolean orderSynchronized,
        String bizType,
        String bizNo,
        String parentRefundRequestNo,
        String failReason,
        BigDecimal successAmount,
        boolean aggregate
) {

    public RefundBillDTO(Long id, String outOrderNo, Long payBillId, BigDecimal amount, Integer status,
                         LocalDateTime refundTime) {
        this(id, outOrderNo, payBillId, amount, status, refundTime, false,
                null, null, null, null, BigDecimal.ZERO, false);
    }

    public RefundBillDTO(Long id, String outOrderNo, Long payBillId, BigDecimal amount, Integer status,
                         LocalDateTime refundTime, boolean orderSynchronized) {
        this(id, outOrderNo, payBillId, amount, status, refundTime, orderSynchronized,
                null, null, null, null, BigDecimal.ZERO, false);
    }

    public static final int STATUS_PROCESSING = 1;

    public static final int STATUS_SUCCESS = 2;

    public static final int STATUS_FAILED = 3;
}
