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
import java.util.Objects;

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
        // 验签失败的统一表现是返回 false；空单号、非正金额都视为不可信回调
        if (request == null || request.outOrderNo() == null || request.outOrderNo().isBlank()
                || request.amount() == null || request.amount().signum() <= 0) {
            return false;
        }
        return payBillRepository.findByOutOrderNo(request.outOrderNo())
                .map(PayBill::getAmount)
                .filter(Objects::nonNull)
                .filter(amount -> amount.compareTo(request.amount()) == 0)
                .isPresent();
    }

    @Override
    public RefundResult refund(PayBill bill, String refundNumber, BigDecimal amount) {
        refunds.record(bill.getOrderNumber(), refundNumber, amount);
        // record 是幂等 upsert：同一退款号已记录过不同金额时取回历史金额，比较失败即拒绝
        BigDecimal refunded = refunds.find(bill.getOrderNumber(), refundNumber)
                .orElseThrow(() -> new IllegalStateException("MOCK 退款记录缺失"));
        return refunded.compareTo(amount) == 0
                ? new RefundResult(true, "MOCK 渠道退款成功")
                : new RefundResult(false, "同一退款号不能更换金额");
    }

    @Override
    public RefundQueryStatus queryRefund(PayBill bill, String refundNumber) {
        return refunds.find(bill.getOrderNumber(), refundNumber)
                .map(ignored -> RefundQueryStatus.SUCCEEDED)
                .orElse(RefundQueryStatus.NOT_FOUND);
    }
}
