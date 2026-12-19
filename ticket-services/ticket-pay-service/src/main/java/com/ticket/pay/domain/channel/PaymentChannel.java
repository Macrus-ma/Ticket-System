package com.ticket.pay.domain.channel;

import com.ticket.pay.domain.model.PayBill;

import java.math.BigDecimal;

/**
 * 支付渠道抽象。渠道差异（收银台地址、验签方式、退款接口）全部收敛在实现类里，
 * 应用服务只依赖这个接口，后续接支付宝/微信不需要改业务代码。
 */
public interface PaymentChannel {

    /** 渠道编码：MOCK / ALIPAY */
    String code();

    /** 创建支付，返回收银台地址等信息 */
    PayCreateResult create(PayBill bill);

    /** 回调验签 + 金额校验，返回 false 表示回调不可信 */
    boolean verifyCallback(PayCallbackRequest request);

    /** 发起退款 */
    RefundResult refund(PayBill bill, String refundNumber, BigDecimal amount);

    RefundQueryStatus queryRefund(PayBill bill, String refundNumber);

    /**
     * 带金额的退款查询，默认复用 queryRefund 且金额未知；真实渠道可覆盖用于对账。
     */
    default RefundQueryResult queryRefundDetail(PayBill bill, String refundNumber) {
        return new RefundQueryResult(queryRefund(bill, refundNumber), null);
    }

    /**
     * 主动查单（补偿回调丢失）。默认不支持；Alipay 渠道实现真实交易查询。
     */
    default PaymentQueryResult query(PayBill bill) {
        return PaymentQueryResult.unknown();
    }

    enum RefundQueryStatus {
        NOT_FOUND, PENDING, SUCCEEDED
    }
}
