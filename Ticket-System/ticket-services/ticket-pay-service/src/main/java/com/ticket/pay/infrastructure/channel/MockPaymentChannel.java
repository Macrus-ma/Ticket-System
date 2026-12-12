package com.ticket.pay.infrastructure.channel;

import com.ticket.common.core.api.ResultCode;
import com.ticket.pay.domain.channel.PayCallbackRequest;
import com.ticket.pay.domain.channel.PayCreateResult;
import com.ticket.pay.domain.channel.PaymentChannel;
import com.ticket.pay.domain.channel.RefundResult;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.repository.PayBillRepository;
import com.ticket.pay.infrastructure.persistence.mapper.MockRefundMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * 本地演示用支付渠道。
 * 回调校验时回查支付单金额，保证“回调金额 = 落库金额”，
 * 这样演示环境也能覆盖真实渠道的金额篡改风险。
 */
@Component
@Profile({"local", "test"})
public class MockPaymentChannel implements PaymentChannel {

    public static final String CHANNEL_CODE = "MOCK";

    private final PayBillRepository payBillRepository;

    private final MockRefundMapper refunds;

    public MockPaymentChannel(PayBillRepository payBillRepository, MockRefundMapper refunds) {
        this.payBillRepository = payBillRepository;
        this.refunds = refunds;
    }

    @Override
    public String code() {
        return CHANNEL_CODE;
    }

    @Override
    public PayCreateResult create(PayBill bill) {
        return new PayCreateResult(bill.getOutOrderNo(), "mock://pay/" + bill.getOutOrderNo(), CHANNEL_CODE);
    }

    @Override
    public boolean verifyCallback(PayCallbackRequest request) {
        if (request == null || request.outOrderNo() == null || request.outOrderNo().isBlank()) {
            return false;
        }
        BigDecimal amount = request.amount();
        if (amount == null || amount.signum() <= 0) {
            return false;
        }
        PayBill bill = payBillRepository.findByOutOrderNo(request.outOrderNo());
        return bill != null && bill.getAmount() != null && bill.getAmount().compareTo(amount) == 0;
    }

    @Override
    public RefundResult refund(PayBill bill, String refundNumber, BigDecimal amount) {
        refunds.record(bill.getOrderNumber(), refundNumber, amount);
        BigDecimal refunded = refunds.find(bill.getOrderNumber(), refundNumber);
        return refunded.compareTo(amount) == 0
                ? new RefundResult(true, "MOCK 渠道退款成功")
                : new RefundResult(false, "同一退款号不能更换金额");
    }

    @Override
    public RefundQueryStatus queryRefund(PayBill bill, String refundNumber) {
        return refunds.find(bill.getOrderNumber(), refundNumber) == null
                ? RefundQueryStatus.NOT_FOUND : RefundQueryStatus.SUCCEEDED;
    }
}
