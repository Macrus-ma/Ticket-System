package com.ticket.pay.interfaces.assembler;

import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.pay.dto.RefundBillDTO;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.model.RefundBill;

import java.math.BigDecimal;

/**
 * 领域模型 → 跨服务/对外 DTO 的转换。
 */
public final class PayAssembler {

    private PayAssembler() {
    }

    public static PayBillDTO toPayBillDTO(PayBill payBill) {
        return toPayBillDTO(payBill, resolvePayUrl(payBill));
    }

    /** 内部创建支付单时传入渠道现取的支付地址（支付宝 page.pay 需要每次签名生成）。 */
    public static PayBillDTO toPayBillDTO(PayBill payBill, String payUrl) {
        return new PayBillDTO(
                payBill.getId(),
                payBill.getOutOrderNo(),
                payBill.getOrderNumber(),
                payBill.getUserId(),
                payBill.getAmount(),
                payBill.getChannel(),
                payBill.getStatus() == null ? null : payBill.getStatus().getCode(),
                payBill.getTradeNumber(),
                payBill.getPayTime(),
                payBill.getCreateTime(),
                payUrl == null ? "" : payUrl);
    }

    /**
     * 收银台地址由渠道生成；Mock 渠道给本地演示地址，真实渠道接入后在此改为渠道返回的跳转地址。
     */
    private static String resolvePayUrl(PayBill payBill) {
        if (payBill.getOutOrderNo() == null) {
            return "";
        }
        if ("MOCK".equalsIgnoreCase(payBill.getChannel())) {
            return "mock://pay/" + payBill.getOutOrderNo();
        }
        return "";
    }

    public static RefundBillDTO toRefundBillDTO(RefundBill refundBill) {
        return new RefundBillDTO(
                refundBill.getId(),
                refundBill.getOutOrderNo(),
                refundBill.getPayBillId(),
                refundBill.getAmount(),
                refundBill.getStatus(),
                refundBill.getRefundTime(),
                refundBill.isOrderSynchronized(),
                refundBill.getBizType(),
                refundBill.getBizNo(),
                refundBill.getParentRefundRequestNo(),
                refundBill.getFailReason(),
                refundBill.getSuccessAmount() == null ? BigDecimal.ZERO : refundBill.getSuccessAmount(),
                refundBill.isAggregate());
    }
}
